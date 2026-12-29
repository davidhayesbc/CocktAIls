#!/usr/bin/env bash
# Only the disposable release CI emulator: never a connected personal device.
set -euo pipefail
adb="$ANDROID_HOME/platform-tools/adb"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
app=com.davidhayesbc.cocktails
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
base=preview-v0.1.0-42-8b315833fdd444440dc57eb30bf94c02a8d2b157
old="$RUNNER_TEMP/upgrade-old"
new="$RUNNER_TEMP/preview-release/CocktAIls-preview.apk"
mkdir -p "$old"
gh release download "$base" --repo "$GITHUB_REPOSITORY" --pattern CocktAIls-preview.apk --dir "$old"
old="$old/CocktAIls-preview.apk"
cert() { "$signer" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -1; }
[[ "$(cert "$old")" == "$(cert "$new")" && "$(cert "$new")" == "$(cert "$RUNNER_TEMP/upgrade-test.apk")" ]]
"$aapt" dump badging "$old" | grep -F "package: name='$app' versionCode='42' "
[[ "$GITHUB_RUN_NUMBER" -gt 42 ]]
# Refuse to run on an already provisioned emulator.
if "$adb" -s emulator-5554 shell pm path "$app" | grep -q '^package:'; then
  echo 'Expected a fresh disposable emulator.'; exit 1
fi
"$adb" -s emulator-5554 install "$old"
"$adb" -s emulator-5554 install "$RUNNER_TEMP/upgrade-test.apk"
run_phase() {
  local phase="$1" klass="$2" log="$RUNNER_TEMP/upgrade-$1.log"
  timeout 180 "$adb" -s emulator-5554 shell am instrument -w -e upgradeRehearsal "$phase" \
    -e class "com.davidhayesbc.cocktails.android.catalogue.$klass" "$runner" | tee "$log"
  grep -q 'OK (1 test)' "$log"
  ! grep -Eiq 'FAILURES|INSTRUMENTATION_FAILED|shortMsg=|Process crashed' "$log"
}
run_phase seed SignedUpgradeSeedTest
# Check disk persistence with the original version in a separate process.
"$adb" -s emulator-5554 shell am force-stop "$app"
run_phase seed-check SignedUpgradeSeedPersistenceTest
"$adb" -s emulator-5554 shell am force-stop "$app"
"$adb" -s emulator-5554 install -r "$new"
run_phase verify SignedUpgradeVerifyTest
rm -f "$RUNNER_TEMP/upgrade-test.apk"
