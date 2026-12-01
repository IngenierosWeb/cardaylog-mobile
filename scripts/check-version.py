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
if os.getenv("GITHUB_REF_TYPE") == "tag" and os.getenv("GITHUB_REF_NAME") != f"v{version}":
    raise SystemExit("La etiqueta debe coincidir con la versión de Android e iOS")
print(f"CarDayLog {version} ({build})")
