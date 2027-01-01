"""Focused watcher proof tests using local command stubs; no Docker or keys."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SECURITY = ROOT / "infra/payment-security"


class ProxyReloadProofTests(unittest.TestCase):
    def test_config_probes_are_verified_and_scope_preserving(self):
        cholonet = (SECURITY / "cholonet.conf").read_text()
        self.assertEqual(cholonet.count("proxy_pass https://costa/__payment_security_client_serial;"), 1)
        self.assertEqual(cholonet.count("proxy_pass https://sierra/__payment_security_client_serial;"), 1)
        self.assertEqual(cholonet.count("proxy_pass https://oriente/__payment_security_client_serial;"), 1)
        self.assertEqual(cholonet.count("proxy_ssl_verify on;"), 6)
        self.assertEqual(sum(line.strip() == "ssl_crl /trust/retired.crl.pem;" for line in cholonet.splitlines()), 1)
        self.assertEqual(cholonet.count("proxy_ssl_crl /trust/retired.crl.pem;"), 6)
        self.assertIn("listen 127.0.0.1:18080;", cholonet)
        for ident in ("bank-costa", "bank-sierra", "bank-oriente"):
            conf = (SECURITY / f"{ident}.conf").read_text()
            self.assertIn('location = /__payment_security_client_serial {', conf)
            self.assertIn('if ($ssl_client_verify != SUCCESS) { return 403; }', conf)
            self.assertIn("listen 127.0.0.1:18080;", conf)
            self.assertIn("proxy_ssl_verify on;", conf)
            self.assertEqual(sum(line.strip() == "ssl_crl /trust/retired.crl.pem;" for line in conf.splitlines()), 1)
            self.assertEqual(conf.count("proxy_ssl_crl /trust/retired.crl.pem;"), 2)
            self.assertIn("/run/payment-security/certificate.pem", conf)
            self.assertIn("/run/payment-security/private-key.pem", conf)

    def _run_case(self, served_serial, client_serial, want_ack, handshake_exit=0, change_crl=False):
        with tempfile.TemporaryDirectory(prefix="payment-proxy-proof-") as td:
            root = Path(td)
            trust = root / "trust"
            trust.mkdir()
            crl = trust / "retired.crl.pem"
            crl.write_text("CRL-A\n")
            identity = root / "identity"
            generation = identity / "generation-7"
            generation.mkdir(parents=True)
            (identity / "current").write_text("7\n")
            (generation / "cholonet.crt").write_text("SERIAL=AB12\n")
            (generation / "cholonet.key").write_text("stub-only\n")
            bins = root / "bin"
            bins.mkdir()
            nginx = bins / "nginx"
            nginx.write_text("#!/bin/sh\n[ \"${1:-}\" != -g ] || { trap 'exit 0' TERM INT; while :; do :; done; }\n"
                             "[ \"${1:-}\" != -s ] || touch \"$RELOAD_MARKER\"\nexit 0\n")
            openssl = bins / "openssl"
            openssl.write_text("""#!/bin/sh
if [ "$1" = x509 ]; then
  input=
  while [ "$#" -gt 0 ]; do
    if [ "$1" = -in ]; then input=$2; shift 2; else shift; fi
  done
  if [ -n "$input" ]; then value=$(awk -F= '/SERIAL=/{print $2}' "$input"); else value=$(awk -F= '/SERIAL=/{print $2; exit}'); fi
  printf 'serial=%s\\n' "$value"
elif [ "$1" = s_client ]; then
  printf '%s\\n' '-----BEGIN CERTIFICATE-----' "SERIAL=$PROOF_SERVER_SERIAL" '-----END CERTIFICATE-----'
  exit "$PROOF_HANDSHAKE_EXIT"
fi
""")
            curl = bins / "curl"
            curl.write_text("""#!/bin/sh
if [ "$CHANGE_CRL" = 1 ]; then
  if [ ! -f "$RELOAD_MARKER.changed" ]; then
    printf '%s\\n' CRL-B > "$PAYMENT_RETIRED_CRL"
    touch "$RELOAD_MARKER.changed"
    exit 22
  fi
  [ -f "$RELOAD_MARKER" ] || exit 22
fi
[ -n "${PROOF_CLIENT_SERIAL:-}" ] || exit 22
printf '%s\\n' "$PROOF_CLIENT_SERIAL"
""")
            for executable in (nginx, openssl, curl):
                executable.chmod(0o755)
            runtime_dir = root / "runtime"
            runtime_dir.mkdir()
            (runtime_dir / "certificate.new").symlink_to("stale-certificate")
            (runtime_dir / "private-key.new").symlink_to("stale-private-key")
            ack_dir = root / "ack"
            env = os.environ.copy()
            env.update({
                "PAYMENT_PROXY_ID": "cholonet", "PAYMENT_IDENTITY_DIR": str(identity),
                "PAYMENT_ACK_DIR": str(ack_dir), "PAYMENT_RUNTIME_DIR": str(runtime_dir),
                "PAYMENT_RETIRED_CRL": str(crl),
                "NGINX_BIN": str(nginx), "OPENSSL_BIN": str(openssl), "CURL_BIN": str(curl),
                "PAYMENT_POLL_SECONDS": "0", "PAYMENT_MAX_ATTEMPTS": "2" if change_crl else "1",
                "PAYMENT_ONCE": "1", "CHANGE_CRL": str(int(change_crl)),
                "RELOAD_MARKER": str(root / "reloaded"),
                "PROOF_SERVER_SERIAL": served_serial, "PROOF_CLIENT_SERIAL": client_serial,
                "PROOF_HANDSHAKE_EXIT": str(handshake_exit),
            })
            result = subprocess.run(["sh", str(SECURITY / "proxy-reload.sh")], env=env,
                                    capture_output=True, text=True, timeout=3)
            ack = ack_dir / "generation-7"
            self.assertEqual(ack.exists(), want_ack, result.stderr)
            if want_ack:
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(ack.read_text(), "generation=7\nserver_serial=AB12\nclient_serial=AB12\n")
            else:
                self.assertNotEqual(result.returncode, 0)

    def test_watcher_reloads_changed_crl_without_new_generation(self):
        self._run_case("AB12", "AB12", True, change_crl=True)

    def test_watcher_ack_requires_both_exact_serial_proofs(self):
        self._run_case("FFFF", "AB12", False)
        self._run_case("AB12", "", False)
        self._run_case("AB12", "AB12", False, handshake_exit=1)
        self._run_case("AB12", "AB12", True)


if __name__ == "__main__":
    unittest.main()
