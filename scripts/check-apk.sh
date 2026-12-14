#!/usr/bin/env bash
# 默认检查已签名 APK。--unsigned 仅为签名前预检，不能用于验收。
set -euo pipefail
unset ANDROID_KEYSTORE_BASE64 ANDROID_STORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD
export LC_ALL=C
script_dir=$(dirname -- "$(realpath -- "$0")")
python3 - "$script_dir/release-cert.sha256" "$@" <<'PY'
import hashlib
import os
import pathlib
import re
import subprocess
import sys
import zipfile


def require(condition, message):
    if not condition:
        sys.exit(f"APK 检查失败，{message}")


pinned = pathlib.Path(sys.argv[1]).read_text(encoding="ascii").rstrip("\n")
require(re.fullmatch("[0-9a-f]{64}", pinned), "仓库证书指纹格式不符")
if "RELEASE_CERT_SHA256" in os.environ:
    require(os.environ["RELEASE_CERT_SHA256"].lower() == pinned, "发布环境与仓库证书指纹不符")
args = sys.argv[2:]
unsigned = args[:1] == ["--unsigned"]
if unsigned:
    args.pop(0)
require(len(args) == 1, "用法 bash scripts/check-apk.sh [--unsigned] <apk>")
apk = pathlib.Path(args[0]).resolve()
tools = pathlib.Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
app = "im.ixz.mirecorderextender"
entry = app + ".hook.ModuleEntry"
provider = "io.github.libxposed.service.XposedProvider"
permission = app + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
require(zipfile.is_zipfile(apk), "输入不是 APK/ZIP")


def dump(*args):
    return subprocess.check_output([tools / "aapt", "dump", *args, apk], text=True)


with zipfile.ZipFile(apk) as archive:
    names = archive.namelist()
    require(len(names) == len(set(names)), "ZIP 存在重复条目")
    expected = {
        "java_init.list": [entry],
        "module.prop": ["minApiVersion=102", "targetApiVersion=102", "staticScope=true"],
        "scope.list": ["system", "com.miui.audiomonitor"],
    }
    prefix = "META-INF/xposed/"
    for key, lines in expected.items():
        path = prefix + key
        require(path in names and sorted(archive.read(path).decode().splitlines()) == sorted(lines), path)
    require({n for n in names if n.startswith(prefix)} == {prefix + k for k in expected},
            "存在额外的 Xposed 元数据")

badging = dump("badging")
package = re.match(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
require(package and package[1] == app, "applicationId 不符")
code, name = package[2], package[3]
debug = "application-debuggable" in badging.splitlines()
release = unsigned or os.environ.get("REQUIRE_RELEASE") == "1"
require(not (release and debug), "发布包禁止 debuggable")
require(0 < int(code) <= 2100000000, "versionCode 越界")
base = r"(?:0|[1-9]\d*)"
suffix = "" if int(code) % 2 else rf"-test\.{code}"
require(re.fullmatch(rf"{base}\.{base}\.{base}{suffix}", name), "versionName 与 versionCode 不匹配")
for var, actual, field in [("EXPECTED_VERSION_CODE", code, "versionCode"),
                           ("EXPECTED_VERSION_NAME", name, "versionName")]:
    if release or var in os.environ:
        require(os.environ.get(var) == actual, f"{field} 不符，实际为 {actual}")

# 检查完整权限列表，含 AndroidX 的自定义签名权限声明和使用，而非匹配几个危险权限。
permissions = [f"package: {app}", f"permission: {permission}",
               "uses-permission: name='android.permission.QUERY_ALL_PACKAGES'",
               f"uses-permission: name='{permission}'"]
require(sorted(dump("permissions").splitlines()) == sorted(permissions), "permission 清单不符")
tree = subprocess.check_output([tools / "aapt", "dump", "xmltree", apk, "AndroidManifest.xml"], text=True)
require(len(re.findall(r" E: uses-permission\S* ", tree)) == 2, "额外 uses-permission")
require(re.findall(r" A: android:protectionLevel\(.*?\)=\(type .*?\)(\S+)", tree) == ["0x2"],
        "AndroidX permission 必须为 signature")
require("android:versionCodeMajor(" not in tree, "禁止 versionCodeMajor")
require(f'="{provider}"' in tree and f'="{app}.XposedService"' in tree, "缺少 XposedProvider")
require(f"launchable-activity: name='{app}.ui.MainActivity'" in badging, "管理页入口不符")

# dexdump 遍历全部 DEX。仅保留目标类的定义，避免把常量池中的类名当作真实入口。
descriptors = [f"L{cls.replace('.', '/')};" for cls in
               (entry, provider, app + ".compat.framework.hyperos4.ClientGetters")]
with subprocess.Popen([tools / "dexdump", "-d", apk], stdout=subprocess.PIPE) as process:
    selected = subprocess.check_output(
        ["awk", "-v", "targets=" + "|".join(re.escape(d) for d in descriptors),
         '/^  Class descriptor / { keep = ($0 ~ targets) } keep'], stdin=process.stdout,
        text=True, errors="replace")
    require(process.wait() == 0, "无法读取 DEX")
classes = re.split(r"  Class descriptor\s+: '([^']+)'", selected)
require(sorted(classes[1::2]) == sorted(descriptors), "DEX 中 ModuleEntry、XposedProvider 或 ClientGetters 缺失或重复")
definitions = dict(zip(classes[1::2], classes[2::2]))
module = definitions[descriptors[0]]
require(re.search(r"Access flags\s+: .*\(PUBLIC", module) and
        re.search(r"Superclass\s+: 'Lio/github/libxposed/api/XposedModule;'", module), "ModuleEntry 继承关系错误")
for method in ["<init>", "onModuleLoaded", "onPackageReady", "onSystemServerStarting"]:
    arg = "" if method == "<init>" else "Lio/github/libxposed/api/XposedModuleInterface$" + method[2:] + "Param;"
    signature = re.escape(f"({arg})V")
    require(re.search(rf"name\s+: '{method}'\s+type\s+: '{signature}'\s+access\s+: \w+ \(PUBLIC(?: FINAL| CONSTRUCTOR)?\)", module),
            f"ModuleEntry 缺少公开方法 {method}")
for result in ("Ljava/lang/String;", "I"):
    require(re.search(r"invoke-polymorphic.*\.invokeExact:.*?, \(Ljava/lang/Object;\)" + result + " ",
                      definitions[descriptors[2]]), f"ClientGetters 的 invokeExact 返回 {result} 异常")

subprocess.run([tools / "zipalign", "-c", "-P", "16", "4", apk], check=True)
print(f"applicationId={app} versionName={name} versionCode={code} debuggable={str(debug).lower()}")
verify = subprocess.run([tools / "apksigner", "verify", "--print-certs", apk],
                        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
if unsigned:
    require(verify.returncode != 0, "输入文件已有签名")
    # Build Tools 36.0.0 对本项目未签名构建的明确诊断。拒绝坏签名和工具本身失败。
    require(verify.stderr.splitlines() == ["DOES NOT VERIFY", "ERROR: Missing META-INF/MANIFEST.MF"],
            "无法确认是未签名构建，请检查签名和工具版本")
    print("待签名 APK 预检通过")
else:
    require(verify.returncode == 0, "签名验证失败")
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", verify.stdout, re.M)
    require(len(fingerprints) == 1, "签名证书数量不符")
    if not debug or "RELEASE_CERT_SHA256" in os.environ:
        require(fingerprints[0] == pinned, "证书 SHA-256 不符")
    print(f"证书 SHA-256 {fingerprints[0]}")
    print(f"APK SHA-256 {hashlib.sha256(apk.read_bytes()).hexdigest()}")
PY
