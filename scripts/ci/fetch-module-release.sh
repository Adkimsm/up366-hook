#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 --repo OWNER/REPO [--tag TAG] [--asset NAME] --output FILE" >&2
  exit 2
}

fail() {
  echo "::error::$*" >&2
  exit 1
}

pkg_field() {
  sed -n "s/.* $2='\([^']*\)'.*/\1/p" <<< "$1"
}

repo=
tag=
asset_name="module-release.apk"
output=
expected_package="io.github.adkimsm.up366.hook"

while [[ $# -gt 0 ]]; do
  case $1 in
    --repo)
      [[ $# -ge 2 ]] || usage
      repo=$2
      shift 2
      ;;
    --tag)
      [[ $# -ge 2 ]] || usage
      tag=$2
      shift 2
      ;;
    --asset)
      [[ $# -ge 2 ]] || usage
      asset_name=$2
      shift 2
      ;;
    --output)
      [[ $# -ge 2 ]] || usage
      output=$2
      shift 2
      ;;
    *)
      usage
      ;;
  esac
done

[[ -n $repo && -n $output ]] || usage
[[ $repo =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]] || fail "Invalid repository format: $repo"
if [[ -n $tag && ! $tag =~ ^[A-Za-z0-9._+-]+$ ]]; then
  fail "Invalid release tag format: $tag"
fi
[[ $asset_name =~ ^[A-Za-z0-9._-]+$ ]] || fail "Invalid release asset name: $asset_name"
if [[ -e $output ]]; then
  fail "Refusing to overwrite $output"
fi

use_auth=0
current_repo=${GITHUB_REPOSITORY:-}
if [[ -n ${GH_TOKEN:-} && ${current_repo,,} == "${repo,,}" ]]; then
  use_auth=1
fi

api_get() {
  local url=$1
  local -a headers=(
    -H "Accept: application/vnd.github+json"
    -H "X-GitHub-Api-Version: 2022-11-28"
    -H "User-Agent: up366-hook-ci"
  )
  if [[ $use_auth == 1 ]]; then
    headers+=(-H "Authorization: Bearer $GH_TOKEN")
  fi
  curl --fail --silent --show-error --proto '=https' \
    --connect-timeout 20 --retry 2 --max-time 60 \
    "${headers[@]}" "$url"
}

resolve_commit_via_git() {
  local target_tag=$1
  local refs deref direct
  refs=$(git ls-remote "https://github.com/$repo.git" "refs/tags/$target_tag^{}" "refs/tags/$target_tag" 2>/dev/null || true)
  deref=$(awk -v ref="refs/tags/$target_tag^{}" '$2 == ref { print $1; exit }' <<< "$refs")
  if [[ -n $deref ]]; then
    printf '%s\n' "$deref"
    return 0
  fi
  direct=$(awk -v ref="refs/tags/$target_tag" '$2 == ref { print $1; exit }' <<< "$refs")
  if [[ -n $direct ]]; then
    printf '%s\n' "$direct"
    return 0
  fi
  return 1
}

if [[ -n $tag ]]; then
  api_url="https://api.github.com/repos/$repo/releases/tags/$tag"
else
  api_url="https://api.github.com/repos/$repo/releases/latest"
fi

resolved_tag=
release_url=
download_url=
expected_digest=
commit_sha=

if release_json=$(api_get "$api_url" 2>/dev/null); then
  resolved_tag=$(jq -er '.tag_name' <<< "$release_json") ||
    fail "GitHub release metadata did not include tag_name"
  release_url=$(jq -r '.html_url // empty' <<< "$release_json")
  download_url=$(jq -er --arg name "$asset_name" '
    (.assets // []) | map(select(.name == $name)) | first | .browser_download_url
  ' <<< "$release_json") ||
    fail "Release $resolved_tag in $repo does not contain asset $asset_name"
  expected_digest=$(jq -r --arg name "$asset_name" '
    (.assets // []) | map(select(.name == $name)) | first | .digest // empty
  ' <<< "$release_json")
  if commit_json=$(api_get "https://api.github.com/repos/$repo/commits/$resolved_tag" 2>/dev/null); then
    commit_sha=$(jq -r '.sha // empty' <<< "$commit_json")
  fi
else
  echo "::warning::GitHub Releases API lookup failed for $repo; falling back to direct release URL" >&2
  if [[ -n $tag ]]; then
    resolved_tag=$tag
  else
    effective_url=$(curl --fail --location --silent --show-error --head \
      --proto '=https' --proto-redir '=https' \
      --connect-timeout 20 --retry 2 --max-time 60 \
      -o /dev/null -w '%{url_effective}' \
      "https://github.com/$repo/releases/latest") ||
      fail "Failed to resolve latest release tag for $repo"
    if [[ $effective_url =~ ^https://github\.com/[^/]+/[^/]+/releases/tag/([A-Za-z0-9._+-]+)$ ]]; then
      resolved_tag=${BASH_REMATCH[1]}
    else
      fail "Unexpected latest release redirect URL: $effective_url"
    fi
  fi
  release_url="https://github.com/$repo/releases/tag/$resolved_tag"
  download_url="https://github.com/$repo/releases/download/$resolved_tag/$asset_name"
fi

if [[ -z $release_url ]]; then
  release_url="https://github.com/$repo/releases/tag/$resolved_tag"
fi
if [[ -z $commit_sha ]]; then
  commit_sha=$(resolve_commit_via_git "$resolved_tag" || true)
fi

mkdir -p "$(dirname "$output")"
tmp=$(mktemp "$(dirname "$output")/.module-release.XXXXXXXX.apk")
cleanup() {
  if [[ -n ${tmp:-} && -e $tmp ]]; then
    rm -f "$tmp"
  fi
}
trap cleanup EXIT

curl --fail --location --silent --show-error --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --retry 2 --max-time 180 \
  --output "$tmp" "$download_url"

digest=$(sha256sum "$tmp")
apk_sha256=${digest%% *}
if [[ $expected_digest == sha256:* ]]; then
  expected_sha256=${expected_digest#sha256:}
  if [[ ${apk_sha256,,} != "${expected_sha256,,}" ]]; then
    fail "Module release APK SHA-256 mismatch: expected $expected_sha256, got $apk_sha256"
  fi
fi

tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
[[ -n $tools ]] || fail "No Android build-tools directory found under ANDROID_HOME"

certs=$("$tools/apksigner" verify --print-certs "$tmp")
signer=$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$certs" | sort -u)
[[ -n $signer ]] || fail "apksigner did not report a certificate SHA-256 digest for module APK"

badging=$("$tools/aapt2" dump badging "$tmp")
if grep -q '^application-debuggable' <<< "$badging"; then
  fail "Release module APK is debuggable"
fi
package_line=$(grep -m1 '^package: ' <<< "$badging" || true)
[[ -n $package_line ]] || fail "aapt2 did not report package metadata for module APK"

package_name=$(pkg_field "$package_line" name)
version_name=$(pkg_field "$package_line" versionName)
version_code=$(pkg_field "$package_line" versionCode)
[[ $package_name == "$expected_package" ]] ||
  fail "Module APK package mismatch: expected $expected_package, got $package_name"
[[ -n $version_name ]] || fail "Module APK versionName is empty"
[[ $version_code =~ ^[0-9]+$ ]] || fail "Module APK versionCode is invalid: $version_code"

mv -f "$tmp" "$output"
tmp=

{
  echo "### 模块（Release）：$version_name ($version_code)"
  echo
  echo "- 来源：\`$repo\` · \`$resolved_tag\`"
  if [[ -n $commit_sha ]]; then
    echo "- Commit: \`$commit_sha\`"
  fi
  echo "- APK SHA-256: \`$apk_sha256\`"
  echo "- 签名证书 SHA-256: \`$signer\`"
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"

if [[ -n ${GITHUB_OUTPUT:-} ]]; then
  {
    echo "name=$version_name"
    echo "code=$version_code"
    echo "asset=$output"
    echo "sha256=$apk_sha256"
    echo "signer_sha256=$signer"
    echo "release_repo=$repo"
    echo "release_tag=$resolved_tag"
    echo "release_url=$release_url"
    echo "commit=$commit_sha"
  } >> "$GITHUB_OUTPUT"
fi
