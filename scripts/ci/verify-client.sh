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
usage() {
  echo "Usage: $0 [--output FILE] [APK]" >&2
  exit 2
}

apk=
created=0
keep=0
cleanup() {
  if [[ $created == 1 && $keep == 0 && -n $apk ]]; then
    rm -f "$apk"
  fi
}
trap cleanup EXIT

case $# in
  0)
    apk=$(mktemp --suffix=.apk)
    created=1
    ;;
  1)
    if [[ $1 == --output ]]; then usage; fi
    apk=$1
    ;;
  2)
    if [[ $1 != --output ]]; then usage; fi
    apk=$2
    if [[ -e $apk ]]; then
      echo "::error::Refusing to overwrite $apk" >&2
      exit 1
    fi
    created=1
    ;;
  *)
    usage
    ;;
esac

if [[ $created == 1 ]]; then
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

keep=1

{
  echo "### 官方客户端校验通过：$(field release)"
  echo
  echo "- $(field package) · $(field versionName) ($(field versionCode))"
  echo "- APK SHA-256: \`${digest%% *}\`"
  echo "- 签名证书 SHA-256: \`$signer\`"
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
