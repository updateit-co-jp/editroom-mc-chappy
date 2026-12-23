#!/usr/bin/env python3
"""Generate the Java DTO projection used by Codex for Eclipse.

The checked-in projection schema defines the Java-facing subset and stable field
names used by the plug-in. When ``--upstream-schema`` is supplied, the generator
first validates that every non-synthetic projected field still exists in the
JSON Schema emitted by the selected Codex CLI version:

    codex app-server generate-json-schema --out protocol/schema/upstream

This separates two concerns deliberately:

* the upstream schema is the compatibility source of truth;
* the projection schema defines the small, dependency-free Java API consumed by
  the Eclipse plug-in.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any, Iterable

TYPE_NAMES = [
    "AccountInfo",
    "AccountReadResult",
    "RateLimitWindow",
    "RateLimitSnapshot",
    "RateLimitsReadResult",
    "LoginStartResult",
    "ModelInfo",
    "ModelListResult",
    "ThreadSummary",
    "ThreadListResult",
    "ThreadSnapshot",
]

# Upstream names have changed across App Server revisions. Candidates are tried
# in order and properties are collected through refs and union branches.
UPSTREAM_TYPE_ALIASES: dict[str, tuple[str, ...]] = {
    "AccountInfo": ("Account", "ChatgptAccount", "ChatGptAccount"),
    "AccountReadResult": ("GetAccountResponse", "AccountReadResponse"),
    "RateLimitWindow": ("RateLimitWindow",),
    "RateLimitSnapshot": ("RateLimitSnapshot",),
    "RateLimitsReadResult": ("GetAccountRateLimitsResponse",),
    "LoginStartResult": ("LoginAccountResponse", "LoginStartResponse"),
    "ModelInfo": ("Model", "ModelInfo"),
    "ModelListResult": ("ModelListResponse",),
    "ThreadSummary": ("Thread", "ThreadSummary"),
    "ThreadListResult": ("ThreadListResponse",),
    "ThreadSnapshot": ("Thread", "ThreadSnapshot"),
}

# Local names are intentionally stable even if the protocol uses another name.
UPSTREAM_PROPERTY_ALIASES: dict[tuple[str, str], tuple[str, ...]] = {
    ("ModelInfo", "id"): ("id", "model", "slug"),
}

SYNTHETIC_PROPERTIES = {"raw"}


def json_files(path: Path) -> list[Path]:
    return [path] if path.is_file() else sorted(path.rglob("*.json"))


def read_json(path: Path) -> dict[str, Any] | None:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return None
    return value if isinstance(value, dict) else None


def load_definitions(path: Path) -> dict[str, Any]:
    definitions: dict[str, Any] = {}
    for file in json_files(path):
        value = read_json(file)
        if value is None:
            continue
        for container_name in ("definitions", "$defs"):
            container = value.get(container_name, {})
            if isinstance(container, dict):
                for name, schema in container.items():
                    if isinstance(schema, dict):
                        definitions[name.split("/")[-1]] = schema
        title = value.get("title")
        if isinstance(title, str):
            definitions.setdefault(title, value)
        definitions.setdefault(file.stem, value)
    return definitions


def ref_name(schema: dict[str, Any]) -> str | None:
    ref = schema.get("$ref")
    return str(ref).split("/")[-1] if ref else None


def non_null_schema(schema: dict[str, Any]) -> dict[str, Any]:
    for key in ("anyOf", "oneOf"):
        options = schema.get(key)
        if isinstance(options, list):
            for option in options:
                if isinstance(option, dict) and option.get("type") != "null":
                    return option
    types = schema.get("type")
    if isinstance(types, list):
        selected = [item for item in types if item != "null"]
        return {**schema, "type": selected[0] if selected else "object"}
    return schema


def java_type(schema: dict[str, Any]) -> str:
    schema = non_null_schema(schema)
    ref = ref_name(schema)
    if ref:
        return ref
    kind = schema.get("type")
    if kind == "string":
        return "String"
    if kind == "integer":
        return "long"
    if kind == "number":
        return "double"
    if kind == "boolean":
        return "boolean"
    if kind == "array":
        item = schema.get("items", {})
        if not item:
            return "List<Object>"
        if isinstance(item, dict) and item.get("type") == "object" and not ref_name(item):
            return "List<Map<String, Object>>"
        return f"List<{boxed(java_type(item if isinstance(item, dict) else {}))}>"
    return "Map<String, Object>"


def boxed(value: str) -> str:
    return {"long": "Long", "double": "Double", "boolean": "Boolean"}.get(value, value)


def default_value(jtype: str) -> str:
    if jtype == "long":
        return "0L"
    if jtype == "double":
        return "0.0d"
    if jtype == "boolean":
        return "false"
    if jtype.startswith("List<"):
        return "List.of()"
    if jtype.startswith("Map<"):
        return "Map.of()"
    return "null"


def conversion(name: str, schema: dict[str, Any]) -> str:
    schema = non_null_schema(schema)
    source_names = schema.get("x-source-names")
    if schema.get("x-source-object"):
        source = "map"
    elif isinstance(source_names, list) and source_names:
        quoted = ", ".join(f'"{value}"' for value in source_names)
        source = f"JsonValues.first(map, {quoted})"
    else:
        source = f'map.get("{name}")'
    ref = ref_name(schema)
    if schema.get("x-source-object"):
        return "JsonValues.immutableObject(map)"
    if ref:
        return f"{ref}.fromMap(JsonValues.object({source}))"
    kind = schema.get("type")
    if kind == "string":
        return f"JsonValues.string({source})"
    if kind == "integer":
        return f"JsonValues.longValueOrDefault({source}, 0L)"
    if kind == "number":
        return f"JsonValues.doubleValueOrDefault({source}, 0.0d)"
    if kind == "boolean":
        return f"JsonValues.booleanValue({source})"
    if kind == "array":
        item = schema.get("items", {})
        item_ref = ref_name(item) if isinstance(item, dict) else None
        if item_ref:
            return f"JsonValues.array({source}).stream().map(JsonValues::object).map({item_ref}::fromMap).toList()"
        if isinstance(item, dict) and item.get("type") == "object":
            return f"JsonValues.array({source}).stream().map(JsonValues::object).toList()"
        return f"JsonValues.immutableArray({source})"
    return f"JsonValues.immutableObject({source})"


def collect_properties(
    schema: dict[str, Any],
    definitions: dict[str, Any],
    visiting: frozenset[int] = frozenset(),
) -> set[str]:
    identity = id(schema)
    if identity in visiting:
        return set()
    visiting = visiting | {identity}
    result: set[str] = set()

    ref = ref_name(schema)
    if ref and ref in definitions:
        result.update(collect_properties(definitions[ref], definitions, visiting))

    properties = schema.get("properties")
    if isinstance(properties, dict):
        result.update(str(name) for name in properties)

    for keyword in ("allOf", "anyOf", "oneOf"):
        branches = schema.get(keyword)
        if isinstance(branches, list):
            for branch in branches:
                if isinstance(branch, dict):
                    result.update(collect_properties(branch, definitions, visiting))

    # Some generated response schemas wrap the real payload under result/data.
    for wrapper in ("result", "response"):
        wrapped = properties.get(wrapper) if isinstance(properties, dict) else None
        if isinstance(wrapped, dict):
            result.update(collect_properties(wrapped, definitions, visiting))
    return result


def choose_upstream_schema(local_name: str, upstream: dict[str, Any]) -> tuple[str, dict[str, Any]]:
    candidates = UPSTREAM_TYPE_ALIASES.get(local_name, (local_name,))
    for candidate in candidates:
        schema = upstream.get(candidate)
        if isinstance(schema, dict):
            return candidate, schema
    raise SystemExit(
        f"Upstream schema does not contain a compatible type for {local_name}; "
        f"tried: {', '.join(candidates)}"
    )


def aliases_for_property(local_type: str, property_name: str) -> Iterable[str]:
    return UPSTREAM_PROPERTY_ALIASES.get((local_type, property_name), (property_name,))


def validate_projection(local: dict[str, Any], upstream: dict[str, Any]) -> None:
    failures: list[str] = []
    for local_name in TYPE_NAMES:
        local_schema = local.get(local_name)
        if not isinstance(local_schema, dict):
            failures.append(f"projection type missing: {local_name}")
            continue
        upstream_name, upstream_schema = choose_upstream_schema(local_name, upstream)
        upstream_properties = collect_properties(upstream_schema, upstream)
        local_properties = local_schema.get("properties", {})
        if not isinstance(local_properties, dict):
            continue
        for property_name in local_properties:
            if property_name in SYNTHETIC_PROPERTIES:
                continue
            candidates = tuple(aliases_for_property(local_name, property_name))
            if not any(candidate in upstream_properties for candidate in candidates):
                failures.append(
                    f"{local_name}.{property_name} is absent from upstream {upstream_name} "
                    f"(accepted names: {', '.join(candidates)})"
                )
    if failures:
        joined = "\n  - ".join(failures)
        raise SystemExit("Projection is incompatible with upstream Codex JSON Schema:\n  - " + joined)
    print("Validated DTO projection against upstream Codex JSON Schema")


def emit(definitions: dict[str, Any]) -> str:
    missing = [name for name in TYPE_NAMES if name not in definitions]
    if missing:
        raise SystemExit("Missing schema definitions: " + ", ".join(missing))
    out = [
        "// SPDX-License-Identifier: Apache-2.0",
        "// Generated from the adapted Codex App Server projection; see NOTICE.",
        "package jp.updateit.editroom.mcchappy.core.dto.generated;",
        "",
        "import java.util.List;",
        "import java.util.Map;",
        "",
        "import javax.annotation.processing.Generated;",
        "",
        "import jp.updateit.editroom.mcchappy.core.JsonValues;",
        "",
        "/** Generated by tools/generate-protocol-dtos.py. Do not edit manually. */",
        '@Generated("tools/generate-protocol-dtos.py")',
        "public final class ProtocolDtos {",
        "    private ProtocolDtos() {",
        "    }",
        "",
    ]
    for type_name in TYPE_NAMES:
        schema = definitions[type_name]
        properties: dict[str, Any] = schema.get("properties", {})
        fields = [(name, java_type(prop)) for name, prop in properties.items()]
        signature = ", ".join(f"{jtype} {name}" for name, jtype in fields)
        out.append(f"    public record {type_name}({signature}) {{")
        out.append(f"        public static {type_name} fromMap(Map<String, Object> map) {{")
        if not fields:
            out.append(f"            return new {type_name}();")
        else:
            args = [conversion(name, properties[name]) for name, _ in fields]
            out.append(f"            return new {type_name}(")
            for index, arg in enumerate(args):
                comma = "," if index + 1 < len(args) else ""
                out.append(f"                    {arg}{comma}")
            out.append("            );")
        out.append("        }")
        out.append("")
        out.append("        public static " + type_name + " empty() {")
        defaults = ", ".join(default_value(jtype) for _, jtype in fields)
        out.append(f"            return new {type_name}({defaults});")
        out.append("        }")
        out.append("    }")
        out.append("")
    out.append("}")
    return "\n".join(out) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--schema",
        type=Path,
        default=Path("protocol/schema/codex-eclipse-selected.schema.json"),
        help="Checked-in Java DTO projection schema",
    )
    parser.add_argument(
        "--upstream-schema",
        type=Path,
        help="Directory/file generated by `codex app-server generate-json-schema`",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=Path(
            "plugins/jp.updateit.editroom.mcchappy.core/src/"
            "jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"
        ),
    )
    args = parser.parse_args()
    definitions = load_definitions(args.schema)
    if args.upstream_schema is not None:
        upstream = load_definitions(args.upstream_schema)
        validate_projection(definitions, upstream)
    text = emit(definitions)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(text, encoding="utf-8")
    print(f"Generated {args.output}")


if __name__ == "__main__":
    main()
