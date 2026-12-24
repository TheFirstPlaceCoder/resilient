"""Query OSV for the resolved third-party runtime coordinates in a Maven JSON tree."""

import argparse
import json
from pathlib import Path
from urllib.request import Request, urlopen


def dependencies(node):
    if node["groupId"] != "com.example.resilient":
        yield f'{node["groupId"]}:{node["artifactId"]}', node["version"]
    for child in node.get("children", []):
        yield from dependencies(child)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tree", type=Path, help="Maven dependency:tree JSON file")
    args = parser.parse_args()
    root = json.loads(args.tree.read_text(encoding="utf-8-sig"))
    packages = sorted(set(dependencies(root)))
    if not packages:
        raise ValueError("The tree contains no third-party runtime dependencies")
    queries = [
        {"package": {"ecosystem": "Maven", "name": name}, "version": version}
        for name, version in packages
    ]
    request = Request(
        "https://api.osv.dev/v1/querybatch",
        data=json.dumps({"queries": queries}).encode("utf-8"),
        headers={"Content-Type": "application/json"},
    )
    with urlopen(request, timeout=30) as response:
        results = json.load(response)["results"]
    report = [
        {"artifact": name, "version": version, "advisories": [vuln["id"] for vuln in result.get("vulns", [])]}
        for (name, version), result in zip(packages, results, strict=True)
    ]
    print(json.dumps(report, indent=2))
    return int(any(entry["advisories"] for entry in report))


if __name__ == "__main__":
    raise SystemExit(main())
