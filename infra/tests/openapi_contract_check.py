#!/usr/bin/env python3
"""Validate the current OpenAPI contracts and report failures per file."""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import yaml
from openapi_spec_validator import validate

ROOT = Path(__file__).resolve().parents[2]
CONTRACT_FILES = (
    "api/bank.openapi.yaml",
    "api/bank-public-ledger.openapi.yaml",
    "api/network.openapi.yaml",
    "api/network-directory.openapi.yaml",
    "api/gateway.openapi.yaml",
    "api/commerce.openapi.yaml",
    "api/disputes.openapi.yaml",
    "api/reconciliation.openapi.yaml",
    "api/transit.openapi.yaml",
)
HTTP_METHODS = frozenset({"get", "put", "post", "delete", "options", "head", "patch", "trace"})


class ContractValidationError(ValueError):
    pass


@dataclass(frozen=True)
class ContractReport:
    path: str
    valid: bool
    operation_count: int
    schema_count: int
    error: str = ""


def parse_contract_yaml(text: str, source: str) -> dict[str, Any]:
    try:
        document = yaml.safe_load(text)
    except yaml.YAMLError as error:
        detail = next((line.strip() for line in str(error).splitlines() if line.strip()), type(error).__name__)
        raise ContractValidationError(f"invalid YAML: {detail}") from error
    if not isinstance(document, dict):
        raise ContractValidationError(f"{source}: YAML root must be a mapping")
    return document


def operation_inventory(document: dict[str, Any]) -> tuple[str, ...]:
    paths = document.get("paths", {})
    if not isinstance(paths, dict):
        return ()
    return tuple(
        sorted(
            f"{method.upper()} {path}"
            for path, path_item in paths.items()
            if isinstance(path_item, dict)
            for method in path_item
            if method in HTTP_METHODS
        )
    )


def _short_error(error: Exception) -> str:
    return next((line.strip() for line in str(error).splitlines() if line.strip()), type(error).__name__)


def validate_contract_document(document: dict[str, Any], source: str) -> None:
    if not isinstance(document, dict):
        raise ContractValidationError(f"{source}: OpenAPI document root must be a mapping")
    if document.get("openapi") != "3.1.2":
        raise ContractValidationError(f"{source}: openapi must equal 3.1.2")
    if not isinstance(document.get("info"), dict):
        raise ContractValidationError(f"{source}: info must be a mapping")
    if not isinstance(document.get("paths"), dict):
        raise ContractValidationError(f"{source}: paths must be a mapping")

    operations = operation_inventory(document)
    if not operations:
        raise ContractValidationError(f"{source}: paths must document at least one HTTP operation")

    for path, path_item in document["paths"].items():
        if not isinstance(path, str) or not path.startswith("/"):
            raise ContractValidationError(f"{source}: path keys must start with '/': {path!r}")
        if not isinstance(path_item, dict):
            raise ContractValidationError(f"{source}: path item {path!r} must be a mapping")
        for method in HTTP_METHODS.intersection(path_item):
            operation = path_item[method]
            if not isinstance(operation, dict):
                raise ContractValidationError(f"{source}: {method.upper()} {path} must be a mapping")
            if not isinstance(operation.get("responses"), dict) or not operation["responses"]:
                raise ContractValidationError(f"{source}: {method.upper()} {path} must define responses")

    components = document.get("components", {})
    if not isinstance(components, dict):
        raise ContractValidationError(f"{source}: components must be a mapping")
    schemas = components.get("schemas", {})
    if not isinstance(schemas, dict):
        raise ContractValidationError(f"{source}: components.schemas must be a mapping")

    try:
        validate(document)
    except Exception as error:
        raise ContractValidationError(f"OpenAPI schema validation failed: {_short_error(error)}") from error


def validate_contracts(root: Path = ROOT) -> tuple[ContractReport, ...]:
    reports = []
    for relative_path in CONTRACT_FILES:
        path = root / relative_path
        operation_count = 0
        schema_count = 0
        if not path.is_file():
            reports.append(ContractReport(relative_path, False, 0, 0, "missing contract file"))
            continue

        try:
            document = parse_contract_yaml(path.read_text(encoding="utf-8"), relative_path)
            operations = operation_inventory(document)
            operation_count = len(operations)
            components = document.get("components", {})
            schemas = components.get("schemas", {}) if isinstance(components, dict) else {}
            schema_count = len(schemas) if isinstance(schemas, dict) else 0
            validate_contract_document(document, relative_path)
            reports.append(ContractReport(relative_path, True, operation_count, schema_count))
        except Exception as error:
            reports.append(
                ContractReport(
                    relative_path,
                    False,
                    operation_count,
                    schema_count,
                    _short_error(error),
                )
            )
    return tuple(reports)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT, help="repository root (defaults to this checkout)")
    args = parser.parse_args()

    reports = validate_contracts(args.root)
    for report in reports:
        if report.valid:
            print(
                f"PASS {report.path}: OpenAPI 3.1.2, {report.operation_count} operations, "
                f"{report.schema_count} schemas"
            )
        else:
            print(f"FAIL {report.path}: {report.error}")

    failures = sum(not report.valid for report in reports)
    if failures:
        print(f"OPENAPI CONTRACT FAIL: {len(reports)} contracts processed; {failures} invalid or missing")
        return 1
    print(
        f"OPENAPI CONTRACT PASS: {len(reports)} contracts, "
        f"{sum(report.operation_count for report in reports)} operations validated"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())