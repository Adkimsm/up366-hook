#!/usr/bin/env bash
set -euo pipefail

config=config/up366.json
field() { jq -er ".${1}" "$config"; }
emit_diag() {
  local level=$1
  shift
  echo "::${level}::$*" >&2
}
check() {
  local level=$1 key=$2 actual=$3 expected
  expected=$(field "$key")
  if [[ $actual != "$expected" ]]; then
    emit_diag "$level" "Client $key mismatch: expected $expected, got $actual"
    return 1
  fi
}

# A local file can be supplied for offline verification. Only remove our own download.
usage() {
  echo "Usage: $0 [--output FILE | --cache FILE] [APK]" >&2
  exit 2
}

mode=
apk=
tmp=
created=0
keep=0
cleanup() {
  if [[ -n ${tmp:-} && -e $tmp ]]; then
    rm -f "$tmp"
  fi
  if [[ $created == 1 && $keep == 0 && -n $apk ]]; then
    rm -f "$apk"
  fi
}
trap cleanup EXIT

case $# in
  0)
    mode=temp
    apk=$(mktemp --suffix=.apk)
    created=1
    ;;
  1)
    if [[ $1 == --output || $1 == --cache ]]; then usage; fi
    mode=local
    apk=$1
    ;;
  2)
    case $1 in
      --output)
        mode=output
        apk=$2
        if [[ -e $apk ]]; then
          echo "::error::Refusing to overwrite $apk" >&2
          exit 1
        fi
        created=1
        ;;
      --cache)
        mode=cache
        apk=$2
        ;;
      *)
        usage
        ;;
    esac
    ;;
  *)
    usage
    ;;
esac

VERIFIED_DIGEST=
VERIFIED_SIGNER=

verify_apk() {
  local target=$1 level=$2
  local size digest tools certs signer badging package key value

  if [[ ! -f $target ]]; then
    emit_diag "$level" "Client APK not found: $target"
    return 1
  fi

  size=$(stat -c %s "$target") || return 1
  check "$level" size "$size" || return 1

  digest=$(sha256sum "$target") || return 1
  check "$level" sha256 "${digest%% *}" || return 1

  tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
  if [[ -z $tools ]]; then
    emit_diag "$level" "No Android build-tools directory found under ANDROID_HOME"
    return 1
  fi

  if ! certs=$("$tools/apksigner" verify --print-certs "$target"); then
    emit_diag "$level" "apksigner verification failed for $target"
    return 1
  fi
  # Build Tools may report one line per signature scheme instead of per signer.
  signer=$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$certs" | sort -u)
  if [[ -z $signer ]]; then
    emit_diag "$level" "apksigner did not report a certificate SHA-256 digest"
    return 1
  fi
  check "$level" signerSha256 "$signer" || return 1

  if ! badging=$("$tools/aapt2" dump badging "$target"); then
    emit_diag "$level" "aapt2 dump badging failed for $target"
    return 1
  fi
  package=$(grep -m1 '^package: ' <<< "$badging" || true)
  if [[ -z $package ]]; then
    emit_diag "$level" "aapt2 did not report package metadata"
    return 1
  fi
  for key in name versionName versionCode; do
    value=$(sed -n "s/.* $key='\([^']*\)'.*/\1/p" <<< "$package")
    check "$level" "${key/#name/package}" "$value" || return 1
  done

  VERIFIED_DIGEST="${digest%% *}"
  VERIFIED_SIGNER="$signer"
}

source_label=
need_download=0

case $mode in
  local)
    verify_apk "$apk" error || exit 1
    source_label="本地文件"
    ;;
  temp|output)
    need_download=1
    ;;
  cache)
    if [[ -f $apk ]]; then
      if verify_apk "$apk" warning; then
        source_label="GitHub Actions 缓存命中"
      else
        echo "::warning::Cached official client APK failed verification; removing and re-downloading" >&2
        rm -f "$apk"
        need_download=1
      fi
    else
      need_download=1
    fi
    ;;
esac

if [[ $need_download == 1 ]]; then
  url=$(field url)
  if [[ $mode == cache ]]; then
    mkdir -p "$(dirname "$apk")"
    tmp=$(mktemp "$(dirname "$apk")/.up366-client.XXXXXXXX.apk")
    curl --fail --silent --show-error --proto '=https' --connect-timeout 20 \
      --retry 2 --max-time 480 --output "$tmp" "$url"
    verify_apk "$tmp" error || exit 1
    mv -f "$tmp" "$apk"
    tmp=
  else
    mkdir -p "$(dirname "$apk")"
    curl --fail --silent --show-error --proto '=https' --connect-timeout 20 \
      --retry 2 --max-time 480 --output "$apk" "$url"
    verify_apk "$apk" error || exit 1
  fi
  source_label="官方 CDN 下载"
fi

keep=1

{
  echo "### 官方客户端校验通过：$(field release)"
  echo
  echo "- $(field package) · $(field versionName) ($(field versionCode))"
  echo "- 来源：$source_label"
  echo "- APK SHA-256: \`$VERIFIED_DIGEST\`"
  echo "- 签名证书 SHA-256: \`$VERIFIED_SIGNER\`"
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
