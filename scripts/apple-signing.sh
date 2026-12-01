#!/usr/bin/env bash
set -euo pipefail
umask 077
keychain="$RUNNER_TEMP/cardaylog.keychain-db"
password="$(openssl rand -hex 32)"
printf '%s' "$APPLE_DISTRIBUTION_P12_BASE64" | base64 -D > "$RUNNER_TEMP/distribution.p12"
printf '%s' "$APPLE_PROFILE_BASE64" | base64 -D > "$RUNNER_TEMP/app.mobileprovision"
security create-keychain -p "$password" "$keychain"
security set-keychain-settings -lut 21600 "$keychain"
security unlock-keychain -p "$password" "$keychain"
security import "$RUNNER_TEMP/distribution.p12" -k "$keychain" -P "$APPLE_P12_PASSWORD" -T /usr/bin/codesign -T /usr/bin/security
security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$password" "$keychain" >/dev/null
security list-keychains -d user -s "$keychain" "$HOME/Library/Keychains/login.keychain-db"
security cms -D -i "$RUNNER_TEMP/app.mobileprovision" > "$RUNNER_TEMP/profile.plist"
uuid="$(/usr/libexec/PlistBuddy -c 'Print UUID' "$RUNNER_TEMP/profile.plist")"
bundle="$(/usr/libexec/PlistBuddy -c 'Print Entitlements:application-identifier' "$RUNNER_TEMP/profile.plist")"
[[ "$bundle" == "$APPLE_TEAM_ID.com.ingenierosweb.cardaylog" ]]
mkdir -p "$HOME/Library/MobileDevice/Provisioning Profiles" "$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
for parent in "$HOME/Library/MobileDevice" "$HOME/Library/Developer/Xcode/UserData"; do
  cp "$RUNNER_TEMP/app.mobileprovision" "$parent/Provisioning Profiles/$uuid.mobileprovision"
done
printf 'PROFILE_UUID=%s\n' "$uuid" >> "$GITHUB_ENV"
