from pathlib import Path
import os
import re

root = Path(__file__).resolve().parents[1]
android = (root / "android/app/build.gradle.kts").read_text()
ios = (root / "ios/project.yml").read_text()
version = re.search(r'versionName\s*=\s*"([^"]+)"', android).group(1)
build = re.search(r'versionCode\s*=\s*(\d+)', android).group(1)
assert re.fullmatch(r"\d+\.\d+\.\d+", version)
assert f'MARKETING_VERSION: "{version}"' in ios and f'CURRENT_PROJECT_VERSION: "{build}"' in ios
if os.getenv("GITHUB_REF_TYPE") == "tag":
    tag = os.environ["GITHUB_REF_NAME"]
    beta = re.fullmatch(rf"v{re.escape(version)}-ios\.([1-9][0-9]*)", tag)
    if tag != f"v{version}" and not (beta and int(beta[1]) > int(build)):
        raise SystemExit("Usa v<versión> o v<versión>-ios.<compilación superior> para TestFlight")
print(f"CarDayLog {version} ({build})")
