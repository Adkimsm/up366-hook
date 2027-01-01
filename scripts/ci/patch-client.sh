#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 [--jar CACHE_JAR] CLIENT_APK MODULE_APK OUTPUT_APK" >&2
  exit 2
}

cached_jar=
if [[ ${1:-} == --jar ]]; then
  if [[ $# -lt 2 ]]; then usage; fi
  cached_jar=$2
  shift 2
fi

if [[ $# != 3 ]]; then
  usage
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
tmp_cache=
cleanup() {
  if [[ -n ${tmp_cache:-} && -e $tmp_cache ]]; then
    rm -f "$tmp_cache"
  fi
  rm -rf "$work"
}
trap cleanup EXIT

expected=$(field sha256)
jar=
if [[ -n $cached_jar && -f $cached_jar ]]; then
  digest=$(sha256sum "$cached_jar")
  if [[ ${digest%% *} == "$expected" ]]; then
    jar=$cached_jar
    echo "Reusing verified cached NPatch CLI: $jar" >&2
  else
    echo "::warning::Cached NPatch CLI SHA-256 mismatch; removing and re-downloading" >&2
    rm -f "$cached_jar"
  fi
fi

if [[ -z $jar ]]; then
  downloaded="$work/npatch-cli.jar"
  url=$(field url)
  curl --fail --location --silent --show-error --proto '=https' --proto-redir '=https' \
    --connect-timeout 20 --retry 2 --max-time 180 --output "$downloaded" "$url"
  digest=$(sha256sum "$downloaded")
  if [[ ${digest%% *} != "$expected" ]]; then
    echo "::error::NPatch CLI SHA-256 mismatch: expected $expected, got ${digest%% *}" >&2
    exit 1
  fi
  if [[ -n $cached_jar ]]; then
    mkdir -p "$(dirname "$cached_jar")"
    tmp_cache=$(mktemp "$(dirname "$cached_jar")/.npatch-cli.XXXXXXXX.jar")
    cp "$downloaded" "$tmp_cache"
    mv -f "$tmp_cache" "$cached_jar"
    tmp_cache=
    jar=$cached_jar
  else
    jar=$downloaded
  fi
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
