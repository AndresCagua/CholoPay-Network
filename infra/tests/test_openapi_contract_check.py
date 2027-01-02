from hashlib import sha256
from pathlib import Path
import tempfile
import unittest

from openapi_contract_check import (
    CONTRACT_FILES,
    ContractValidationError,
    operation_inventory,
    parse_contract_yaml,
    validate_contract_document,
    validate_contracts,
)

ROOT = Path(__file__).resolve().parents[2]

EXPECTED_ROUTE_FINGERPRINTS = {
    "api/bank.openapi.yaml": "a7d3418cad6c6f468de453db845e66aad8b0791049fc9e12dbd3bd4fcb01c0e9",
    "api/bank-public-ledger.openapi.yaml": "8ab2e827d59ac26d058f53e9b55a01d73d40b34fa2568ac8ef989c183dd97a5d",
    "api/network.openapi.yaml": "eefbc004dadad6a915d34c3b1b0ffaa82a3618bedae43e8ef53fd865f1b8d514",
    "api/network-directory.openapi.yaml": "9faa73ffabed2b1e1814f9a466f0df800c52d58c57d38ed2978291b00cbd4b5e",
    "api/gateway.openapi.yaml": "9a348d036a7eb44f36139fa89ce48c25b3c9e41282057d97e91459658006dccb",
    "api/commerce.openapi.yaml": "a2eff11022b80b74092021c7a9c83244e1c9b71f36c6931c0c719556742d402f",
    "api/disputes.openapi.yaml": "a72960bbb5fd4900b403123bcebcb4878e3a52f5a7898102e02776f95ca75f98",
    "api/reconciliation.openapi.yaml": "49b087cd8b272aed4ccfaac2d33dd4306c21c828221e9a43a3645fc835c11cb5",
    "api/transit.openapi.yaml": "932c6552fa36b5c8ba8ad4422881402d995c311eba4cb8a3001c694aa5a014d9",
}


class OpenApiContractCheckTests(unittest.TestCase):
    def test_all_nine_files_and_current_route_method_inventory_are_checked(self):
        reports = validate_contracts(ROOT)
        self.assertEqual(tuple(report.path for report in reports), CONTRACT_FILES)
        self.assertEqual(sum(report.operation_count for report in reports), 109)

        for path, fingerprint in EXPECTED_ROUTE_FINGERPRINTS.items():
            document = parse_contract_yaml((ROOT / path).read_text(encoding="utf-8"), path)
            inventory = "\n".join(operation_inventory(document))
            self.assertEqual(sha256(inventory.encode("utf-8")).hexdigest(), fingerprint, path)

    def test_rejects_invalid_yaml(self):
        with self.assertRaisesRegex(ContractValidationError, "invalid YAML"):
            parse_contract_yaml("openapi: [", "synthetic-invalid.yaml")

    def test_rejects_non_312_openapi_version(self):
        document = {"openapi": "3.1.0", "info": {"title": "Synthetic", "version": "1"}, "paths": {}}
        with self.assertRaisesRegex(ContractValidationError, "3.1.2"):
            validate_contract_document(document, "synthetic-version.yaml")

    def test_rejects_invalid_structure(self):
        document = {"openapi": "3.1.2", "info": {"title": "Synthetic", "version": "1"}, "paths": []}
        with self.assertRaisesRegex(ContractValidationError, "paths"):
            validate_contract_document(document, "synthetic-structure.yaml")

    def test_reports_missing_contracts_in_catalog_order(self):
        with tempfile.TemporaryDirectory() as temporary_directory:
            reports = validate_contracts(Path(temporary_directory))

        self.assertEqual(tuple(report.path for report in reports), CONTRACT_FILES)
        self.assertTrue(all(not report.valid for report in reports))
        self.assertTrue(all("missing" in report.error.lower() for report in reports))


if __name__ == "__main__":
    unittest.main()