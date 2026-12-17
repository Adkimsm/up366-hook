#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
  echo "Usage: $0 CLIENT_APK MODULE_APK OUTPUT_APK" >&2
  exit 2
fi

client=$1
module=$2
output=$3
config=config/npatch.json
field() { jq -er ".${1}" "$config"; }

for file in "$client" "$module"; do
  if [[ ! -f $file ]]; then
    echo "::error::Input APK not found: $file" >&2
    exit 1
  fi
done
if [[ -e $output ]]; then
  echo "::error::Refusing to overwrite $output" >&2
  exit 1
fi

work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/up366-npatch.XXXXXXXX")
trap 'rm -rf "$work"' EXIT

jar="$work/npatch-cli.jar"
url=$(field url)
expected=$(field sha256)
curl --fail --location --silent --show-error --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --retry 2 --max-time 180 --output "$jar" "$url"
digest=$(sha256sum "$jar")
if [[ ${digest%% *} != "$expected" ]]; then
  echo "::error::NPatch CLI SHA-256 mismatch: expected $expected, got ${digest%% *}" >&2
  exit 1
fi

level=$(field signatureBypassLevel)
build=$(field build)
java -Xmx4g -jar "$jar" \
  -m "$module" \
  -l "$level" \
  -npa \
  -o "$work" \
  "$client"

name=$(basename "$client" .apk)
patched="$work/$name-$build-npatched.apk"
if [[ ! -f $patched ]]; then
  echo "::error::NPatch did not create the expected output: $patched" >&2
  find "$work" -maxdepth 1 -type f -printf '  %f\n' >&2
  exit 1
fi

mkdir -p "$(dirname "$output")"
mv "$patched" "$output"
(cd "$(dirname "$output")" && sha256sum "$(basename "$output")" > "$(basename "$output").sha256")
