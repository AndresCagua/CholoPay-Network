from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
INFRA_ROOT = ROOT / "infra" if (ROOT / "infra" / "compose.yaml").exists() else ROOT


def main() -> None:
    base = yaml.safe_load((INFRA_ROOT / "compose.yaml").read_text(encoding="utf-8"))
    wallet = yaml.safe_load((INFRA_ROOT / "compose.wallet.yaml").read_text(encoding="utf-8"))
    assert base["services"]["bank-core"]["ports"] == [
        "127.0.0.1:8081:8080"
    ], "base Compose must publish the wallet bank only on loopback"
    assert set(wallet["services"]) == {"bank-core"}, "wallet overlay may expose only Costa bank-core"
    assert wallet["services"]["bank-core"]["ports"] == [
        "127.0.0.1:${COSTA_BANK_CORE_PORT:-8081}:8080"
    ], "wallet overlay must publish the Costa API only on host loopback"
    print("Optional wallet overlay configuration passed")


if __name__ == "__main__":
    main()
