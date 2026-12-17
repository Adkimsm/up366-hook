#!/usr/bin/env bash
set -euo pipefail

config=config/up366.json
field() { jq -er ".${1}" "$config"; }
check() {
  local expected
  expected=$(field "$1")
  if [[ $2 != "$expected" ]]; then
    echo "::error::Client $1 mismatch: expected $expected, got $2" >&2
    exit 1
  fi
}

# A local file can be supplied for offline verification. Only remove our own download.
if [[ $# == 1 ]]; then
  apk=$1
else
  apk=$(mktemp --suffix=.apk)
  trap 'rm -f "$apk"' EXIT
  url=$(field url)
  curl --fail --silent --show-error --proto '=https' --connect-timeout 20 \
    --retry 2 --max-time 480 --output "$apk" "$url"
fi

check size "$(stat -c %s "$apk")"
digest=$(sha256sum "$apk")
check sha256 "${digest%% *}"

tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
certs=$("$tools/apksigner" verify --print-certs "$apk")
# Build Tools may report one line per signature scheme instead of per signer.
signer=$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$certs" | sort -u)
if [[ -z $signer ]]; then
  echo '::error::apksigner did not report a certificate SHA-256 digest' >&2
  exit 1
fi
check signerSha256 "$signer"
badging=$("$tools/aapt2" dump badging "$apk")
package=$(grep '^package: ' <<< "$badging")
for key in name versionName versionCode; do
  value=$(sed -n "s/.* $key='\([^']*\)'.*/\1/p" <<< "$package")
  check "${key/#name/package}" "$value"
done

{
  echo "### 官方客户端校验通过：$(field release)"
  echo
  echo "- $(field package) · $(field versionName) ($(field versionCode))"
  echo "- APK SHA-256: \`${digest%% *}\`"
  echo "- 签名证书 SHA-256: \`$signer\`"
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
