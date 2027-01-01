#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
  echo "Usage: $0 CLIENT_APK MODULE_APK INTEGRATED_APK" >&2
  exit 2
fi

client=$1
module=$2
integrated=$3
client_config=config/up366.json
npatch_config=config/npatch.json

fail() {
  echo "::error::$*" >&2
  exit 1
}
field() { jq -er ".${2}" "$1"; }
pkg_field() { sed -n "s/.* $2='\([^']*\)'.*/\1/p" <<< "$1"; }

for file in "$client" "$module" "$integrated"; do
  [[ -f $file ]] || fail "Missing APK: $file"
done

tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
aapt2="$tools/aapt2"
apksigner="$tools/apksigner"

certs=$("$apksigner" verify --print-certs "$integrated")
signer=$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$certs" | sort -u)
expected_signer=$(field "$npatch_config" signerSha256)
[[ -n $signer ]] || fail 'apksigner did not report a certificate SHA-256 digest'
[[ $signer == "$expected_signer" ]] || fail "Integrated APK signer mismatch: expected $expected_signer, got $signer"

client_badging=$("$aapt2" dump badging "$client")
integrated_badging=$("$aapt2" dump badging "$integrated")
client_package=$(grep -m1 '^package: ' <<< "$client_badging" || true)
integrated_package=$(grep -m1 '^package: ' <<< "$integrated_badging" || true)
[[ -n $client_package && -n $integrated_package ]] || fail 'aapt2 did not report package metadata'

expected_package=$(field "$client_config" package)
expected_version_name=$(field "$client_config" versionName)
expected_version_code=$(field "$client_config" versionCode)
[[ $(pkg_field "$integrated_package" name) == "$expected_package" ]] ||
  fail "Integrated APK package changed: $(pkg_field "$integrated_package" name)"
[[ $(pkg_field "$integrated_package" versionName) == "$expected_version_name" ]] ||
  fail 'Integrated APK versionName changed'
[[ $(pkg_field "$integrated_package" versionCode) == "$expected_version_code" ]] ||
  fail 'Integrated APK versionCode changed'
for key in name versionName versionCode; do
  [[ $(pkg_field "$integrated_package" "$key") == "$(pkg_field "$client_package" "$key")" ]] ||
    fail "Integrated APK $key differs from the verified client"
done

client_label=$(grep -m1 '^application-label:' <<< "$client_badging" || true)
integrated_label=$(grep -m1 '^application-label:' <<< "$integrated_badging" || true)
[[ -n $client_label && $integrated_label == "$client_label" ]] ||
  fail 'Integrated APK launcher label changed'
client_target=$(grep -m1 '^targetSdkVersion:' <<< "$client_badging" || true)
integrated_target=$(grep -m1 '^targetSdkVersion:' <<< "$integrated_badging" || true)
[[ -n $client_target && $integrated_target == "$client_target" ]] ||
  fail 'Integrated APK targetSdk changed'
expected_min_sdk=$(field "$npatch_config" minSdk)
integrated_min=$(grep -m1 '^minSdkVersion:' <<< "$integrated_badging" || true)
[[ $integrated_min == "minSdkVersion:'$expected_min_sdk'" ]] ||
  fail "Integrated APK minSdk is not the expected NPatch baseline ($expected_min_sdk)"
if grep -q '^application-debuggable' <<< "$integrated_badging"; then
  fail 'Integrated APK is debuggable'
fi

config_json=$(unzip -p "$integrated" assets/npatch/config.json)
level=$(field "$npatch_config" signatureBypassLevel)
npatch_version=$(field "$npatch_config" version)
npatch_build=$(field "$npatch_config" build)
jq -e \
  --arg package "$expected_package" \
  --arg version "$npatch_version" \
  --argjson build "$npatch_build" \
  --argjson level "$level" '
    .useManager == false and
    .debuggable == false and
    .overrideVersionCode == false and
    .injectProvider == false and
    .outputLog == true and
    .sigBypassLevel == $level and
    .newPackage == $package and
    .useMicroG == false and
    .hideLibs == false and
    .usesCleartextTraffic == false and
    .overrideTargetSdk == false and
    .lspConfig.VERSION_NAME == $version and
    .lspConfig.VERSION_CODE == $build
  ' >/dev/null <<< "$config_json" || fail 'NPatch configuration does not match the expected integrated settings'

metadata=$("$aapt2" dump xmltree "$integrated" --file AndroidManifest.xml | awk '
  /:name\([^)]*\)="npatch"/ { found=1; next }
  found && /:value\([^)]*\)=/ {
    line=$0
    sub(/^.*:value\([^)]*\)="/, "", line)
    sub(/".*$/, "", line)
    print line
    exit
  }
')
[[ -n $metadata ]] || fail 'NPatch metadata is missing from AndroidManifest.xml'
manifest_config=$(base64 -d <<< "$metadata")
[[ $(jq -S -c . <<< "$manifest_config") == $(jq -S -c . <<< "$config_json") ]] ||
  fail 'Manifest NPatch metadata differs from assets/npatch/config.json'

module_badging=$("$aapt2" dump badging "$module")
module_package_line=$(grep -m1 '^package: ' <<< "$module_badging" || true)
module_package=$(pkg_field "$module_package_line" name)
[[ -n $module_package ]] || fail 'Could not read module package name'
module_expected=$(sha256sum "$module")
module_embedded=$(unzip -p "$integrated" "assets/npatch/modules/$module_package.apk" | sha256sum)
[[ ${module_embedded%% *} == "${module_expected%% *}" ]] ||
  fail 'Embedded module APK does not match the built module'

client_expected=$(sha256sum "$client")
client_embedded=$(unzip -p "$integrated" assets/npatch/origin.apk | sha256sum)
[[ ${client_embedded%% *} == "${client_expected%% *}" ]] ||
  fail 'Embedded origin APK does not match the verified client'

integrated_digest=$(sha256sum "$integrated")
module_version_name=$(pkg_field "$module_package_line" versionName)
module_version_code=$(pkg_field "$module_package_line" versionCode)

case "$level" in
  0) level_label='None' ;;
  1) level_label='Basic' ;;
  2) level_label='High' ;;
  3) level_label='Extreme' ;;
  4) level_label='Seccomp' ;;
  5) level_label='Stealth' ;;
  *) level_label="Lv$level" ;;
esac

{
  echo "### 集成客户端校验通过"
  echo
  echo "- 客户端：$(field "$client_config" release) · $expected_version_name ($expected_version_code)"
  echo "- 模块：$module_version_name ($module_version_code) · $module_package"
  echo "- NPatch：$npatch_version ($npatch_build) · 集成模式 · $level_label"
  echo "- APK SHA-256: \`${integrated_digest%% *}\`"
  echo "- 签名证书 SHA-256: \`$signer\`"
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
