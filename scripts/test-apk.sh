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

# 等长替换字符串或属性值，保留二进制清单及真实的多 DEX 结构。
python3 - "$debug" "$work" "$tools" <<'PY'
import pathlib, re, struct, subprocess, sys, warnings, zipfile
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
    # 用 aapt2 解析节点名和组件名，再按资源映射定位本节点的属性。
    pool = subprocess.check_output(
        [pathlib.Path(sys.argv[3]) / "aapt2", "dump", "xmlstrings", "--file", "AndroidManifest.xml", sys.argv[1]],
        text=True)
    strings = {int(i): value for i, value in re.findall(r"^String #(\d+) : (.*)$", pool, re.M)}
    nodes = []
    pos = 8
    while pos < len(manifest):
        kind, header, size = struct.unpack_from("<HHI", manifest, pos)
        assert size >= header > 0
        if kind == 0x180:  # RES_XML_RESOURCE_MAP_TYPE
            ids = struct.unpack_from(f"<{(size-header)//4}I", manifest, pos + header)
        elif kind == 0x102:  # RES_XML_START_ELEMENT_TYPE
            start, stride, count = struct.unpack_from("<HHH", manifest, pos + header + 8)
            attrs = {}
            for i in range(count):
                attr = pos + header + start + i * stride
                index, = struct.unpack_from("<I", manifest, attr + 4)
                if index < len(ids):
                    attrs[ids[index]] = attr
            tag, = struct.unpack_from("<I", manifest, pos + header + 4)
            nodes.append((strings[tag], attrs))
        pos += size
    label, description = 0x01010001, 0x01010020
    exported, authority, grant = 0x01010010, 0x01010018, 0x0101001b
    application, = [node for tag, node in nodes if tag == "application"]
    assert description in application, "缺少模块简介"
    bad = bytearray(manifest)
    src, dst = application[label], application[description]
    bad[dst+16:dst+20] = manifest[src+16:src+20]
    assert bad != manifest
    fixture("description", {"AndroidManifest.xml": bad})
    resources = apk.read("resources.arsc")
    text = "为小米录音机的 AI 录音纪要添加更多可选应用。".encode()
    assert resources.count(text) == 1
    fixture("text", {"resources.arsc": resources.replace(text, text.replace(b"AI", b"XX"))})
    providers = [node for tag, node in nodes if tag == "provider"]
    def provider_name(node):
        index, = struct.unpack_from("<I", manifest, node[0x01010003] + 16)  # android:name
        return strings[index]
    status, = [node for node in providers if provider_name(node) == "im.ixz.mirecorderextender.status.StatusProvider"]
    # 与另一个 provider 对调 authority，确保全局搜索仍能找到两个原值。
    a = status[authority]
    b = next(node[authority] for node in providers if authority in node and node != status)
    bad = bytearray(manifest)
    bad[a+8:a+20], bad[b+8:b+20] = manifest[b+8:b+20], manifest[a+8:a+20]
    fixture("authority", {"AndroidManifest.xml": bad})
    for name, key in [("exported", exported), ("grant", grant)]:
        bad = bytearray(manifest)
        assert struct.unpack_from("<HBBI", manifest, status[key]+12) == (8, 0, 0x12, 0)
        struct.pack_into("<I", bad, status[key]+16, 0xffffffff)
        fixture(name, {"AndroidManifest.xml": bad})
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
    fixture("status-dex", {e: None for e in apk.namelist() if e.endswith(".dex") and b"/status/StatusProvider;" in apk.read(e)})
    with zipfile.ZipFile(work / "duplicate", "w") as out:
        warnings.filterwarnings("ignore", message="Duplicate name:")
        for _ in range(2):
            out.writestr(scope, apk.read(scope))
PY
reject '模块简介' bash scripts/check-apk.sh "$work/description"
reject '模块简介' bash scripts/check-apk.sh "$work/text"
reject '状态组件' bash scripts/check-apk.sh "$work/authority"
reject '状态组件' bash scripts/check-apk.sh "$work/exported"
reject '状态组件' bash scripts/check-apk.sh "$work/grant"
reject '状态组件' bash scripts/check-apk.sh "$work/status-dex"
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
