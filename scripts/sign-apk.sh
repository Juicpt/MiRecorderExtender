#!/usr/bin/env bash
# 签名材料仅从签名步骤的受控环境读取。输出在完整验签后才可见。
set +x
set -euo pipefail
umask 077
[[ $# == 2 ]] || { echo "用法 bash scripts/sign-apk.sh <unsigned-apk> <output-apk>" >&2; exit 2; }
: "${ANDROID_KEYSTORE_BASE64:?}" "${ANDROID_STORE_PASSWORD:?}" "${ANDROID_KEY_ALIAS:?}" "${ANDROID_KEY_PASSWORD:?}"
: "${RELEASE_CERT_SHA256:?}" "${EXPECTED_VERSION_CODE:?}" "${EXPECTED_VERSION_NAME:?}"
export -n ANDROID_KEYSTORE_BASE64 ANDROID_STORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD
export REQUIRE_RELEASE=1
tools=${ANDROID_HOME:?}/build-tools/36.0.0
script_dir=$(dirname -- "$(realpath -- "$0")")
check=$script_dir/check-apk.sh
pinned=$(<"$script_dir/release-cert.sha256")
[[ $pinned =~ ^[0-9a-f]{64}$ && $pinned == "${RELEASE_CERT_SHA256,,}" ]] || {
    echo "发布环境与仓库证书指纹不符" >&2
    exit 1
}
[[ ! -e $2 && ! -L $2 ]] || { echo "输出已存在" >&2; exit 1; }

temp=$(mktemp -d)
signed=
trap 'rm -rf -- "$temp"; if [[ -n $signed ]]; then rm -f -- "$signed"; fi' EXIT
trap 'exit 1' HUP INT TERM
cp -- "$1" "$temp/input.apk"
bash "$check" --unsigned "$temp/input.apk"
printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 --decode >"$temp/keys"
unset ANDROID_KEYSTORE_BASE64
fingerprint=$(
    ANDROID_STORE_PASSWORD="$ANDROID_STORE_PASSWORD" keytool -exportcert -keystore "$temp/keys" \
        -storepass:env ANDROID_STORE_PASSWORD -alias "$ANDROID_KEY_ALIAS" | sha256sum | cut -d' ' -f1
)
[[ $fingerprint == "$pinned" ]] || { echo "签名证书 SHA-256 不符" >&2; exit 1; }

ANDROID_STORE_PASSWORD="$ANDROID_STORE_PASSWORD" ANDROID_KEY_PASSWORD="$ANDROID_KEY_PASSWORD" \
    "$tools/apksigner" sign --ks "$temp/keys" --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_STORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
    --v4-signing-enabled false --out "$temp/signed.apk" "$temp/input.apk"
unset ANDROID_STORE_PASSWORD ANDROID_KEY_PASSWORD ANDROID_KEY_ALIAS
bash "$check" "$temp/signed.apk"

# 和目标处于同一文件系统，原子创建，避免重跑覆盖已签名的文件。
signed=$(mktemp -- "$(dirname -- "$2")/.signed.XXXXXXXX")
cp -- "$temp/signed.apk" "$signed"
ln -T -- "$signed" "$2"
