"""Export the Spanish garage shown by the iPhone UI test for App Store Connect."""

import json
from pathlib import Path
import subprocess
import sys


def attachments(node):
    if isinstance(node, dict):
        if "exportedFileName" in node:
            yield node
        else:
            for value in node.values():
                yield from attachments(value)
    if isinstance(node, list):
        for value in node:
            yield from attachments(value)


directory = Path(sys.argv[1]).resolve()
manifest = json.loads((directory / "manifest.json").read_text())
matches = [
    directory / item["exportedFileName"]
    for item in attachments(manifest)
    if any("01-garaje" in str(item.get(key, ""))
           for key in ("suggestedHumanReadableName", "name", "exportedFileName"))
]
if len(matches) != 1 or matches[0].resolve().parent != directory:
    raise SystemExit("Falta la captura de Garaje de la prueba de interfaz.")
subprocess.run(["sips", "-s", "format", "jpeg", "-s", "formatOptions", "95",
                str(matches[0]), "--out", sys.argv[2]], check=True)
