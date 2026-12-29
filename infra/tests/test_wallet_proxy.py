import os
import runpy
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]


def main() -> None:
    environment = os.environ.copy()
    environment.pop("WALLET_PROXY_HOST", None)
    environment.pop("WALLET_PROXY_PORT", None)
    environment.pop("WALLET_BANK_CORE_URL", None)
    with patch.dict(os.environ, environment, clear=True):
        proxy = runpy.run_path(str(ROOT / "wallet-proxy.py"), run_name="wallet_proxy_test")

    assert proxy.get("WALLET_PROXY_HOST") == "127.0.0.1", "wallet proxy must bind to loopback by default"
    assert proxy.get("WALLET_PROXY_PORT") == 3000, "wallet proxy default port must remain 3000"
    assert proxy.get("BANK_CORE_URL") == "http://127.0.0.1:8081", "wallet proxy default upstream must be local"
    print("Wallet proxy loopback defaults passed")


if __name__ == "__main__":
    main()
