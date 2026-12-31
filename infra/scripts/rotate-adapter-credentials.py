#!/usr/bin/env python3
"""Local synthetic adapter HMAC credential rotation; never prints key material."""
import argparse
import fcntl
import json
import os
import re
import secrets
import sys
import tempfile
from pathlib import Path

SCOPE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")


class UnsafeState(Exception):
    pass


def atomic_json(path, value, reader_gid=None):
    fd, temp_name = tempfile.mkstemp(prefix="." + path.name + ".", dir=path.parent)
    try:
        if reader_gid is not None:
            os.fchown(fd, -1, reader_gid)
        os.fchmod(fd, 0o600 if reader_gid is None else 0o640)
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(value, stream, sort_keys=True)
            stream.write("\n")
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp_name, path)
        dir_fd = os.open(path.parent, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
        try:
            os.fsync(dir_fd)
        finally:
            os.close(dir_fd)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)


def load_json(path, reader_gid=None):
    try:
        mode = path.stat().st_mode & 0o777
        allowed_modes = (0o600,) if reader_gid is None else (0o600, 0o640)
        if path.is_symlink() or not path.is_file() or mode not in allowed_modes:
            raise UnsafeState(f"unsafe managed file: {path.name}")
        if mode == 0o640 and path.stat().st_gid != reader_gid:
            raise UnsafeState(f"unsafe managed file group: {path.name}")
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        raise UnsafeState(f"invalid managed file: {path.name}") from exc


def grant_reader_access(path, reader_gid):
    if path.is_symlink() or not path.is_file():
        raise UnsafeState(f"unsafe credential file: {path.name}")
    os.chown(path, -1, reader_gid, follow_symlinks=False)
    os.chmod(path, 0o640, follow_symlinks=False)


def validate_credential(data):
    if (not isinstance(data, dict) or set(data) != {"active", "previous"}
            or any(not isinstance(data[k], str) or not re.fullmatch(r"[0-9a-f]{64}", data[k]) for k in data)):
        raise UnsafeState("malformed credential file")


def validate_schedule(data):
    if (not isinstance(data, dict) or set(data) not in ({"next"}, {"next", "pending"})
            or type(data["next"]) is not int or data["next"] < 0):
        raise UnsafeState("malformed schedule state")
    if "pending" in data:
        validate_credential(data["pending"])


def run(args):
    root = Path(args.directory).expanduser().absolute()
    if args.grace <= 0 or args.grace > 31_536_000:
        raise UnsafeState("grace must be between 1 and 31536000 seconds")
    if args.now < 0:
        raise UnsafeState("time must not be negative")
    if args.reader_gid is not None and args.reader_gid < 0:
        raise UnsafeState("reader group must not be negative")
    root.mkdir(mode=0o700 if args.reader_gid is None else 0o750, parents=True, exist_ok=True)
    if root.is_symlink() or not root.is_dir():
        raise UnsafeState("unsafe credential directory")
    if args.reader_gid is None:
        os.chmod(root, 0o700)
    else:
        os.chown(root, -1, args.reader_gid, follow_symlinks=False)
        os.chmod(root, 0o750, follow_symlinks=False)
    lock_path = root / ".rotation.lock"
    fd = os.open(lock_path, os.O_CREAT | os.O_RDWR | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        os.fchmod(fd, 0o600)
        fcntl.flock(fd, fcntl.LOCK_EX)
        if args.command == "init":
            scopes = args.scopes.split(",")
            if not scopes or any(not SCOPE.fullmatch(s) for s in scopes) or len(set(scopes)) != len(scopes):
                raise UnsafeState("scopes must be unique safe names")
            metadata = root / ".rotation-state.json"
            if metadata.is_symlink() or metadata.exists():
                raise UnsafeState("unsupported rotation metadata")

            plan = []
            for scope in scopes:
                credential_path = root / f"{scope}.json"
                schedule_path = root / f".{scope}.schedule.json"
                if credential_path.is_symlink() or schedule_path.is_symlink():
                    raise UnsafeState(f"unsafe managed scope: {scope}")
                credential_exists = credential_path.exists()
                schedule_exists = schedule_path.exists()
                credential = load_json(credential_path, args.reader_gid) if credential_exists else None
                schedule = load_json(schedule_path) if schedule_exists else None
                if credential is not None:
                    validate_credential(credential)
                if schedule is not None:
                    validate_schedule(schedule)

                if not credential_exists and not schedule_exists:
                    plan.append((scope, "new", None, None))
                elif credential_exists and not schedule_exists:
                    plan.append((scope, "repair-schedule", credential, None))
                elif not credential_exists and schedule_exists:
                    if "pending" not in schedule:
                        raise UnsafeState(f"schedule has no recoverable credential: {scope}")
                    plan.append((scope, "recover-pending", None, schedule))
                else:
                    plan.append((scope, "existing", credential, schedule))

            if args.reader_gid is not None:
                for scope, state, credential, _ in plan:
                    if credential is not None:
                        grant_reader_access(root / f"{scope}.json", args.reader_gid)

            for scope, state, _, schedule in plan:
                credential_path = root / f"{scope}.json"
                schedule_path = root / f".{scope}.schedule.json"
                if state == "new":
                    key = secrets.token_hex(32)
                    atomic_json(credential_path, {"active": key, "previous": key}, args.reader_gid)
                    atomic_json(schedule_path, {"next": args.now + args.grace})
                elif state == "repair-schedule":
                    atomic_json(schedule_path, {"next": args.now + args.grace})
                elif state == "recover-pending":
                    atomic_json(credential_path, schedule["pending"], args.reader_gid)
                    atomic_json(schedule_path, {"next": schedule["next"]})
            return

        metadata_paths = sorted(root.glob(".*.schedule.json"))
        if not metadata_paths:
            raise UnsafeState("no initialized credential scopes")
        for schedule_path in metadata_paths:
            scope = schedule_path.name[1:-len(".schedule.json")]
            if not SCOPE.fullmatch(scope):
                raise UnsafeState("unsafe schedule name")
            credential_path = root / f"{scope}.json"
            schedule = load_json(schedule_path)
            validate_schedule(schedule)
            if "pending" in schedule:
                if credential_path.is_symlink():
                    raise UnsafeState(f"unsafe credential file: {credential_path.name}")
                atomic_json(credential_path, schedule["pending"], args.reader_gid)
                atomic_json(schedule_path, {"next": schedule["next"]})
                continue
            credential = load_json(credential_path, args.reader_gid)
            validate_credential(credential)
            if args.reader_gid is not None:
                grant_reader_access(credential_path, args.reader_gid)
            if args.now >= schedule["next"]:
                key = secrets.token_hex(32)
                rotated = {"active": key, "previous": credential["active"]}
                due = args.now + args.grace
                atomic_json(schedule_path, {"next": due, "pending": rotated})
                atomic_json(credential_path, rotated, args.reader_gid)
                atomic_json(schedule_path, {"next": due})
    finally:
        os.close(fd)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("init", "tick"):
        command = sub.add_parser(name)
        command.add_argument("--directory", required=True)
        command.add_argument("--grace", type=int, required=True, help="bounded overlap in seconds (1..31536000)")
        command.add_argument("--now", type=int, default=lambda: None, help=argparse.SUPPRESS)
        command.add_argument(
            "--reader-gid", type=int, default=None,
            help="optional numeric group that may read credential files (metadata stays owner-only)",
        )
        command.set_defaults(now=None)
        if name == "init":
            command.add_argument("--scopes", required=True, help="comma-separated independent safe scope names")
    args = parser.parse_args()
    if args.now is None:
        import time
        args.now = int(time.time())
    try:
        run(args)
    except (UnsafeState, OSError) as exc:
        print(f"rotation refused: {exc}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
