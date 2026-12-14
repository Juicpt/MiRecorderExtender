#!/usr/bin/env bash
# 在签名后和发布前分别按原始事件及当前完整检出重算，拒绝信任上一步传来的版本。
set -euo pipefail
[[ $# == 4 ]] || { echo "用法 bash scripts/check-release.sh <channel> <commit> <apk> <expected-cert-sha256>" >&2; exit 2; }
here=$(dirname -- "$(realpath -- "$0")")
metadata=$(bash "$here/release-channel.sh" "${GITHUB_EVENT_PATH:?}" "$2")
[[ ( $1 == test || $1 == stable ) && ${metadata%%$'\n'*} == "channel=$1" ]] || {
    echo "发布渠道与事件不符" >&2
    exit 1
}
EXPECTED_VERSION_CODE=$(sed -n 's/^code=//p' <<<"$metadata")
EXPECTED_VERSION_NAME=$(sed -n 's/^version=//p' <<<"$metadata")
export EXPECTED_VERSION_CODE EXPECTED_VERSION_NAME
REQUIRE_RELEASE=1 RELEASE_CERT_SHA256=$4 bash "$here/check-apk.sh" "$3"
