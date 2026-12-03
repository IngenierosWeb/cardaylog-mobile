from pathlib import Path
import os
import re

root = Path(__file__).resolve().parents[1]
android = (root / "android/app/build.gradle.kts").read_text()
ios = (root / "ios/project.yml").read_text()
version = re.search(r'versionName\s*=\s*"([^"]+)"', android).group(1)
build = re.search(r'versionCode\s*=\s*(\d+)', android).group(1)
assert re.fullmatch(r"\d+\.\d+\.\d+", version)
ios_version = re.search(r'MARKETING_VERSION: "(\d+\.\d+\.\d+)"', ios).group(1)
ios_build = re.search(r'CURRENT_PROJECT_VERSION: "(\d+)"', ios).group(1)
if os.getenv("GITHUB_REF_TYPE") == "tag":
    tag = os.environ["GITHUB_REF_NAME"]
    beta = re.fullmatch(rf"v{re.escape(ios_version)}-ios\.([1-9][0-9]*)", tag)
    joint = tag == f"v{version}" and version == ios_version and build == ios_build
    if not joint and not (beta and int(beta[1]) > int(ios_build)):
        raise SystemExit("Usa v<versión> o v<versión>-ios.<compilación superior> para TestFlight")
print(f"Android {version} ({build}), iOS {ios_version} ({ios_build})")
