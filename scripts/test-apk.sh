#!/usr/bin/env bash
# 使用本机刚构建的 APK 和临时证书，绝不接收发布密钥。
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
unset ANDROID_KEYSTORE_BASE64 ANDROID_STORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD RELEASE_CERT_SHA256
unset REQUIRE_RELEASE EXPECTED_VERSION_CODE EXPECTED_VERSION_NAME
tools=${ANDROID_HOME:?}/build-tools/36.0.0
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
debug=app/build/outputs/apk/debug/app-debug.apk
release=app/build/outputs/apk/release/app-release-unsigned.apk

reject() {
    local expected=$1
    shift
    if "$@" >"$work/result" 2>&1 || ! grep -Fq "$expected" "$work/result"; then
        cat "$work/result" >&2
        echo "未按预期拒绝 $expected" >&2
        exit 1
    fi
    echo "已拒绝 $expected"
}

# 只替换等长字符串，保留二进制清单及真实的多 DEX 结构。
python3 - "$debug" "$work" <<'PY'
import pathlib, struct, sys, warnings, zipfile
work = pathlib.Path(sys.argv[2])
with zipfile.ZipFile(sys.argv[1]) as apk:
    scope = "META-INF/xposed/scope.list"
    def fixture(name, changes):
        with zipfile.ZipFile(work / name, "w") as out:
            for entry in apk.namelist():
                if entry in changes and changes[entry] is None:
                    continue
                out.writestr(entry, changes[entry] if entry in changes else apk.read(entry))
    manifest = apk.read("AndroidManifest.xml")
    for name, old, new in [
        ("id", "im.ixz.mirecorderextender", "im.ixz.mirecorderextendeX"),
        ("permission", "QUERY_ALL_PACKAGES", "QUERY_ALL_PACKAGEZ"),
    ]:
        bad = manifest.replace(old.encode("utf-16-le"), new.encode("utf-16-le"))
        assert bad != manifest
        fixture(name, {"AndroidManifest.xml": bad})
    fixture("missing", {scope: None})
    fixture("scope", {scope: apk.read(scope) + b"com.other.app\n"})
    # 本测试清单中唯一的十六进制整数 2 是 signature 保护级别。
    protection = struct.pack("<HBBI", 8, 0, 0x11, 2)
    assert manifest.count(protection) == 1
    fixture("protection", {"AndroidManifest.xml": manifest.replace(protection, struct.pack("<HBBI", 8, 0, 0x11, 0))})
    prop = "META-INF/xposed/module.prop"
    fixture("api", {prop: apk.read(prop).replace(b"102", b"101")})
    fixture("dex", {e: None for e in apk.namelist() if e.endswith(".dex") and b"/hook/ModuleEntry;" in apk.read(e)})
    with zipfile.ZipFile(work / "duplicate", "w") as out:
        warnings.filterwarnings("ignore", message="Duplicate name:")
        for _ in range(2):
            out.writestr(scope, apk.read(scope))
PY
reject scope.list bash scripts/check-apk.sh "$work/missing"
reject applicationId bash scripts/check-apk.sh "$work/id"
reject permission bash scripts/check-apk.sh "$work/permission"
reject signature bash scripts/check-apk.sh "$work/protection"
reject module.prop bash scripts/check-apk.sh "$work/api"
reject scope.list bash scripts/check-apk.sh "$work/scope"
reject '重复' bash scripts/check-apk.sh "$work/duplicate"
reject ModuleEntry bash scripts/check-apk.sh "$work/dex"
bash scripts/check-apk.sh "$debug"
reject debuggable env REQUIRE_RELEASE=1 bash scripts/check-apk.sh "$debug"

base=$(sed -n 's/^VERSION_NAME=//p' gradle.properties)
n=$(git rev-list --first-parent --count HEAD)
case ${1:-test} in
    test) export EXPECTED_VERSION_CODE=$((2*n)) EXPECTED_VERSION_NAME="$base-test.$((2*n))" ;;
    stable) export EXPECTED_VERSION_CODE=$((2*n+1)) EXPECTED_VERSION_NAME="$base" ;;
    *) exit 2 ;;
esac
"$tools/aapt" dump badging "$release" >"$work/badging"
grep -F "versionCode='$EXPECTED_VERSION_CODE' versionName='$EXPECTED_VERSION_NAME'" "$work/badging"
export REQUIRE_RELEASE=1
reject ANDROID_KEYSTORE_BASE64 bash scripts/sign-apk.sh "$release" "$work/rejected.apk"
export ANDROID_KEY_ALIAS=fixture ANDROID_STORE_PASSWORD=fixture ANDROID_KEY_PASSWORD=fixture
keytool -genkeypair -alias fixture -keyalg RSA -keystore "$work/key.p12" -dname 'CN=Fixture' \
    -storepass:env ANDROID_STORE_PASSWORD -validity 1 >/dev/null 2>&1
ANDROID_KEYSTORE_BASE64=$(base64 -w0 "$work/key.p12")
RELEASE_CERT_SHA256=$(keytool -exportcert -alias fixture -keystore "$work/key.p12" \
    -storepass:env ANDROID_STORE_PASSWORD | sha256sum | cut -d' ' -f1)
export ANDROID_KEYSTORE_BASE64 RELEASE_CERT_SHA256
# 只给临时脚本副本配置一次性证书，仓库脚本必须拒绝配套误填的密钥和指纹。
cp scripts/sign-apk.sh scripts/check-apk.sh "$work/"
printf '%s\n' "$RELEASE_CERT_SHA256" >"$work/release-cert.sha256"
bash "$work/sign-apk.sh" "$release" "$work/out.apk"
failures=0
(reject '证书' bash scripts/sign-apk.sh "$release" "$work/rejected.apk") || failures=1
(reject '证书' bash scripts/check-apk.sh "$work/out.apk") || failures=1
test "$failures" = 0
reject '证书' env -u RELEASE_CERT_SHA256 bash scripts/check-apk.sh "$work/out.apk"
reject '证书' env RELEASE_CERT_SHA256="$(cat scripts/release-cert.sha256)" bash scripts/sign-apk.sh "$release" "$work/rejected.apk"
reject versionCode env EXPECTED_VERSION_CODE=1 bash "$work/sign-apk.sh" "$release" "$work/rejected.apk"
reject versionName env EXPECTED_VERSION_NAME=invalid bash "$work/sign-apk.sh" "$release" "$work/rejected.apk"
reject debuggable bash "$work/sign-apk.sh" "$debug" "$work/rejected.apk"
reject '证书' env RELEASE_CERT_SHA256="$(printf '%064d' 0)" bash "$work/sign-apk.sh" "$release" "$work/rejected.apk"
reject '证书' env RELEASE_CERT_SHA256="$(printf '%064d' 0)" bash "$work/check-apk.sh" "$work/out.apk"
test ! -e "$work/rejected.apk"
env -u RELEASE_CERT_SHA256 bash "$work/check-apk.sh" "$work/out.apk" >"$work/verified"
grep -F "$RELEASE_CERT_SHA256" "$work/verified"
grep -F "$(sha256sum "$work/out.apk" | cut -d' ' -f1)" "$work/verified"
reject '已存在' bash "$work/sign-apk.sh" "$release" "$work/out.apk"
reject '已有签名' bash "$work/sign-apk.sh" "$work/out.apk" "$work/rejected.apk"
# 篡改 ZIP 注释后 v3 签名失效，不能把损坏的签名包当作新构建的未签名包。
python3 - "$work/out.apk" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a") as apk:
    apk.comment = b"tampered"
PY
reject '签名' bash "$work/check-apk.sh" "$work/out.apk"
reject '签名' bash "$work/sign-apk.sh" "$work/out.apk" "$work/rejected.apk"
test ! -e "$work/rejected.apk"
echo "APK 隔离测试通过"
