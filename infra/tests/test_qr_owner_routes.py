import json
import shlex
from pathlib import Path
from urllib.parse import urlsplit

import yaml

ROOT = Path(__file__).resolve().parents[2]
PARTICIPANT_ROUTES = {
    "00000000-0000-4000-8000-000000000101": ("bank-core", "COSTA_QR_OWNER_CLAIM_TOKEN"),
    "00000000-0000-4000-8000-000000000102": ("bank-core-sierra", "SIERRA_QR_OWNER_CLAIM_TOKEN"),
    "00000000-0000-4000-8000-000000000103": ("bank-core-oriente", "ORIENTE_QR_OWNER_CLAIM_TOKEN"),
}


def assignments(path: Path) -> dict[str, str]:
    result = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.lstrip().startswith("#") or "=" not in line:
            continue
        key, raw_value = line.split("=", 1)
        parts = shlex.split(raw_value, comments=False, posix=True)
        if parts:
            result[key] = parts[0]
    return result


def main() -> None:
    template = assignments(ROOT / "infra" / "config.env.template")
    routes = json.loads(template["QR_OWNER_ROUTES"])
    compose = yaml.safe_load((ROOT / "infra" / "compose.yaml").read_text(encoding="utf-8"))
    services = compose["services"]

    for service_name in ("bank-core", "bank-core-sierra", "bank-core-oriente", "network"):
        assert "ports" not in services[service_name], f"{service_name} must not publish host ports by default"
    assert set(routes) == set(PARTICIPANT_ROUTES), "owner routes must cover each synthetic bank participant"
    for participant_id, (service_name, token_name) in PARTICIPANT_ROUTES.items():
        route = routes[participant_id]
        service = services[service_name]
        server_port = int(service["environment"]["SERVER_PORT"])
        target = urlsplit(route["url"])
        assert target.scheme == "http", f"{service_name} owner route must use internal HTTP"
        assert target.hostname == service_name, f"{participant_id} must route to {service_name}"
        assert target.port == server_port, f"{participant_id} route port must match {service_name} SERVER_PORT"
        assert route["token"] == template[token_name], f"{participant_id} route must use its owner-bank token"
        assert service["environment"]["QR_OWNER_CLAIM_TOKEN"] == f"${{{token_name}:-}}"

    print("QR owner route configuration passed")


if __name__ == "__main__":
    main()
