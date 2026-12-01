"""Check public client sources and an optional Android APK without logging payloads."""

import argparse
from collections import Counter
from pathlib import Path, PurePosixPath
import re
import struct
import subprocess
from zipfile import BadZipFile, ZipFile


ROOT = Path(__file__).resolve().parents[1]
MAP_ASSETS = {
    "maps/" + name for name in
    ("index.html", "leaflet.css", "leaflet.js", "LICENSE", "map.css", "map.js", "sources.json")
}
ANDROID_ASSETS = {"assets/" + name for name in MAP_ASSETS}
BUILD_ASSETS = {"assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"}
PUBLIC_METADATA = {
    "android/app/src/main/assets/maps/sources.json",
    "ios/App/Assets.xcassets/Contents.json",
    "ios/App/Assets.xcassets/AppIcon.appiconset/Contents.json",
    "ios/project.yml",
}
DATA_FORMATS = {
    ".aab", ".apk", ".aar", ".bin", ".cbor", ".csv", ".dat", ".db", ".dbc", ".dex",
    ".gz", ".hex", ".jar", ".json", ".jsonl", ".ods", ".pb", ".pdf", ".sqlite", ".sqlite3",
    ".sql", ".tsv", ".xlsx", ".yaml", ".yml", ".zip",
}
TEXT_FORMATS = {".java", ".kt", ".kts", ".swift", ".js", ".json", ".xml", ".md", ".txt",
                ".csv", ".properties", ".plist", ".html", ".yml", ".yaml"}
VIN = re.compile(r"(?<![A-Za-z0-9])[A-HJ-NPR-Z0-9]{13}[0-9]{4}(?![A-Za-z0-9])")
LITERAL = re.compile(r'''"([^"\r\n]*)"|'([^'\r\n]*)'|>([^<>\r\n]{1,120})<''')
VIN_PREFIX = re.compile(r'\bvin\s*\??\.\s*(?:startsWith|hasPrefix)\(\s*"([A-Za-z0-9]{3,})"', re.I)
CALL = re.compile(r'\b(?:request|send|query|exchange|command|transact)\s*\(\s*"([^"\r\n]+)"')
HEX = re.compile(r"(?:[0-9A-F]{2})+")
STANDARD_OBD = re.compile(r"(?:01[0-9A-F]{2}|09[0-9A-F]{2}|03|07|0A|22F4[0-9A-F]{2})")
# Generic read-only VIN, ECU identification and DTC requests used by this client.
STANDARD_DIAGNOSTICS = {
    "1A90", "22F187", "22F189", "22F190", "22F191", "22F197",
    "1901FF", "1902FF", "1942FFFFFF",
}
STANDARD_HEADERS = {"ATSH7DF", "ATSH18DB33F1", "ATSH686AF1", "ATSHC133F1"}
# Kotlin emits the fixed parts of interpolated OBDonUDS, ISO-TP and KWP
# requests as standalone DEX strings. These lack a PID or target address.
REQUEST_PREFIXES = {"22F4", "ATSH18DA", "ATSH81"}
ADDRESS_COMMAND = re.compile(r"AT(?:SH|CRA|IIA|WM|FCSH|FCSD)[0-9A-F]+")
# Recognize diagnostic service shapes, independently of any private catalog. Four
# decimal digits starting with 18 or 19 can be years and are checked at call sites.
SERVICE_REQUEST = re.compile(r"(?:18|19|1A|21|22)(?:[0-9A-F]{2}){1,6}")
DEX_NAME = re.compile(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex")


def compact(value):
    return "".join(value.upper().split())


def restricted_literal(value):
    value = compact(value)
    if value in REQUEST_PREFIXES:
        return False
    if ADDRESS_COMMAND.fullmatch(value):
        return value not in STANDARD_HEADERS
    if value == "18DAF1":  # ISO-TP physical response prefix, completed with the sender address.
        return False
    if not SERVICE_REQUEST.fullmatch(value) or re.fullmatch(r"(?:18|19)[0-9]{2}", value):
        return False
    return not standard_query(value)


def standard_query(value):
    return value in STANDARD_DIAGNOSTICS or bool(STANDARD_OBD.fullmatch(value))


def has_vehicle_id(text, fixture=False):
    return any(any(char.isalpha() for char in vin) and
               not (fixture and vin.startswith("TEST")) for vin in VIN.findall(text))


def scan_text(text, fixture=False):
    counts = Counter()
    if has_vehicle_id(text, fixture):
        counts["vehicle-id"] += 1
    counts["vin-prefix-rule"] += len(VIN_PREFIX.findall(text))
    for match in LITERAL.finditer(text):
        if restricted_literal(match[match.lastindex]):
            counts["diagnostic-literal"] += 1
    for match in CALL.finditer(text):
        value = compact(match[1])
        if value in REQUEST_PREFIXES or (HEX.fullmatch(value) and not standard_query(value)):
            counts["diagnostic-call"] += 1
    return +counts


def check_source(path):
    name = path.as_posix()
    parts = path.parts
    counts = Counter()
    if "assets" in parts:
        asset = "/".join(parts[parts.index("assets") + 1:])
        if asset not in MAP_ASSETS:
            counts["unreviewed-asset"] += 1
    if any(part == "raw" or part.startswith("raw-") for part in parts) and "res" in parts:
        counts["raw-resource"] += 1
    workflow = parts[:2] == (".github", "workflows") and path.suffix in {".yml", ".yaml"}
    if (path.suffix.lower() in DATA_FORMATS and name not in PUBLIC_METADATA and not workflow and
            name != "android/gradle/wrapper/gradle-wrapper.jar"):
        counts["embedded-data"] += 1
    if path.suffix.lower() in TEXT_FORMATS:
        fixture = bool({"test", "androidTest", "Tests", "UITests"}.intersection(parts))
        counts.update(scan_text((ROOT / path).read_text(encoding="utf-8-sig"), fixture))
    return counts


def dex_strings(data):
    if len(data) < 112 or not re.fullmatch(rb"dex\n[0-9]{3}\x00", data[:8]):
        raise ValueError("dex")
    count, table = struct.unpack_from("<II", data, 56)
    if not count or table < 112 or table + count * 4 > len(data):
        raise ValueError("string table")
    for (offset,) in struct.iter_unpack("<I", data[table:table + count * 4]):
        # Skip the ULEB128 length before each null-terminated MUTF-8 string.
        for _ in range(5):
            byte = data[offset]
            offset += 1
            if byte < 128:
                break
        else:
            raise ValueError("uleb128")
        end = data.index(b"\x00", offset)
        yield data[offset:end].decode("ascii", errors="replace")


def resource_strings(data):
    # The first child of a compiled resource table or XML tree is its string pool.
    kind, pool, total = struct.unpack_from("<HHI", data)
    if kind not in {2, 3} or total != len(data):
        raise ValueError("resource container")
    kind, header, size, count, _, flags, start, _ = struct.unpack_from("<HHIIIIII", data, pool)
    if (kind != 1 or header < 28 or header + count * 4 > start or
            start > size or pool + size > len(data)):
        raise ValueError("string pool")
    offsets = pool + header
    for (offset,) in struct.iter_unpack("<I", data[offsets:offsets + count * 4]):
        pos = pool + start + offset
        if flags & 0x100:
            # UTF-8 stores both a UTF-16 code unit count and a byte count.
            pos += 2 if data[pos] & 0x80 else 1
            length = data[pos]
            pos += 1
            if length & 0x80:
                length = ((length & 0x7f) << 8) | data[pos]
                pos += 1
            encoding = "utf-8"
        else:
            length, = struct.unpack_from("<H", data, pos)
            pos += 2
            if length & 0x8000:
                length = ((length & 0x7fff) << 16) | struct.unpack_from("<H", data, pos)[0]
                pos += 2
            length *= 2
            encoding = "utf-16le"
        if pos + length > pool + size:
            raise ValueError("resource string")
        yield data[pos:pos + length].decode(encoding, errors="replace")


def check_strings(values):
    counts = Counter()
    for value in values:
        if restricted_literal(value):
            counts["diagnostic-literal"] += 1
        if has_vehicle_id(value):
            counts["vehicle-id"] += 1
    return counts


def check_apk(path):
    with ZipFile(path) as apk:
        if not {"classes.dex", "resources.arsc", "AndroidManifest.xml"}.issubset(apk.namelist()):
            raise ValueError("incomplete APK")
        for entry in apk.infolist():
            name = entry.filename
            if entry.is_dir():
                continue
            counts = Counter()
            if name.startswith("assets/") and name not in ANDROID_ASSETS | BUILD_ASSETS:
                counts["unreviewed-asset"] += 1
            if re.match(r"res/raw(?:-[^/]+)?/", name):
                counts["raw-resource"] += 1
            if name in ANDROID_ASSETS:
                counts.update(scan_text(apk.read(entry).decode("utf-8-sig")))
            elif DEX_NAME.fullmatch(name):
                counts.update(check_strings(dex_strings(apk.read(entry))))
            elif (name in {"resources.arsc", "AndroidManifest.xml"} or
                  (name.startswith("res/") and name.endswith(".xml") and not name.startswith("res/raw"))):
                counts.update(check_strings(resource_strings(apk.read(entry))))
            elif (not name.startswith("assets/") and PurePosixPath(name).suffix.lower() in DATA_FORMATS
                  and name not in {"DebugProbesKt.bin", "kotlin-tooling-metadata.json"}):
                counts["embedded-data"] += 1
            if counts:
                yield f"{path.name}!{name}", counts


def self_test():
    synthetic = "22" + "AB" * 2
    assert scan_text(f'request("{synthetic}")')["diagnostic-call"]
    assert scan_text(f'val plan = listOf("{synthetic}")')["diagnostic-literal"]
    assert not scan_text('request("01 0D")')
    assert not restricted_literal("AT SH 7DF")
    assert restricted_literal("AT SH " + "123")
    for prefix in REQUEST_PREFIXES:
        assert not restricted_literal(prefix)
        assert scan_text(f'request("{prefix}")')["diagnostic-call"]
    assert restricted_literal("ATSH18DA" + "1234")
    assert restricted_literal("ATSH81" + "1234")
    assert has_vehicle_id("TEST" + "0" * 13)
    assert not has_vehicle_id("TEST" + "0" * 13, fixture=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args()
    self_test()
    files = subprocess.check_output(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], cwd=ROOT,
    ).decode("utf-8").split("\x00")
    findings = {}
    scanned = 0
    for name in sorted(set(filter(None, files))):
        path = PurePosixPath(name)
        if (ROOT / path).is_file():
            scanned += 1
            try:
                counts = check_source(path)
            except (OSError, UnicodeError):
                counts = Counter({"unreadable": 1})
            if counts:
                findings[name] = counts
    if args.apk:
        try:
            findings.update(check_apk(args.apk))
        except (OSError, BadZipFile, IndexError, UnicodeError, ValueError, struct.error):
            findings[args.apk.name] = Counter({"unreadable-apk": 1})
    for name, counts in sorted(findings.items()):
        print(name, " ".join(f"{key}={value}" for key, value in sorted(counts.items())))
    print(f"sources={scanned} apks={int(args.apk is not None)} findings={sum(sum(c.values()) for c in findings.values())}")
    return bool(findings)


if __name__ == "__main__":
    raise SystemExit(main())
