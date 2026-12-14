#!/usr/bin/env bash
# --preflight 只查询，供签名前使用。发布作业必须从同一提交独立复核。
set -euo pipefail
umask 077
python3 - "$0" "$@" <<'PY'
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


def require(condition, message):
    if not condition:
        sys.exit(message)


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def api(endpoint, *args):
    return json.loads(output("gh", "api", f"repos/{repo}/{endpoint}", *args))


def version_tuple(name):
    number = r"(?:0|[1-9][0-9]*)"
    require(re.fullmatch(rf"{number}\.{number}\.{number}", name), "历史基础版本无效")
    return tuple(map(int, name.split(".")))


require(len(sys.argv) == 6, "用法 bash scripts/publish-release.sh <channel> <tag> <commit> <apk>")
here = Path(sys.argv[1]).resolve().parent
preflight = sys.argv[2] == "--preflight"
channel, tag, commit = sys.argv[3:] if preflight else sys.argv[2:5]
repo = os.environ["GITHUB_REPOSITORY"]
metadata = output("bash", here / "release-channel.sh", os.environ["GITHUB_EVENT_PATH"], commit)
event = dict(line.split("=", 1) for line in metadata.splitlines())
require(channel in ("stable", "test") and channel == event["channel"] and tag == event["tag"], "发布渠道或标签不符")
code = int(event["code"])
version = event["version"]
base = version_tuple(version.split("-")[0])
test = channel == "test"
ref = "refs/tags/" + tag
chain = output("git", "rev-list", "--reverse", "--first-parent", "refs/remotes/origin/master").splitlines()
counts = {sha: n for n, sha in enumerate(chain, 1)}
link = f"https://github.com/{repo}/blob/{commit}/docs/compatibility.md"


def has_tag():
    matches = api("git/matching-refs/tags/" + tag)
    require(isinstance(matches, list), "远端标签查询错误")
    exact = [item["object"] for item in matches if item["ref"] == ref]
    if not exact and test:
        return False
    require(len(exact) == 1, "远端标签缺失或不唯一")
    obj = exact[0]
    if obj["type"] == "tag" and not test:
        # 分类步骤已核对本地附注标签剥离后的提交。此处再核对远端标签对象本身。
        require(obj["sha"] == output("git", "rev-parse", ref), "远端标签已变化")
    else:
        require(obj["type"] == "commit" and obj["sha"] == commit, "远端标签目标不符")
    return True


def history():
    # 正式标签不含版本码。两类历史都以完整检出的标签指向和对应版本文件为准。
    pages = api("releases?per_page=100", "--paginate", "--slurp")
    require(isinstance(pages, list) and pages and all(isinstance(p, list) for p in pages), "历史查询错误")
    current = None
    highest = latest_stable = 0
    largest_base = largest_stable = ()
    for page in pages:
        for item in page:
            name, draft, preview = item["tag_name"], item["draft"], item["prerelease"]
            require(isinstance(draft, bool) and isinstance(preview, bool), "历史渠道不明确")
            if name == tag:
                require(current is None and preview == test, "同标签重复或渠道冲突")
                require(item["target_commitish"] == commit, "目标提交冲突")
                current = item
                continue
            if draft:
                continue
            require(re.fullmatch(r"test-[0-9]+-[0-9a-f]{12}" if preview else r"v[0-9.]+", name),
                    "历史标签或渠道无效")
            sha = output("git", "rev-parse", "--verify", f"refs/tags/{name}^{{commit}}")
            require(sha in counts, "历史提交不在 master 第一父链")
            old_code = 2 * counts[sha] + int(not preview)
            require(1 <= old_code <= 2100000000 and old_code != code, "历史版本码冲突或越界")
            versions = re.findall(r"^VERSION_NAME=(.*)$", output("git", "show", f"{sha}:gradle.properties"), re.M)
            require(len(versions) == 1, "历史版本文件无效")
            old_base = version_tuple(versions[0])
            expected = f"test-{old_code}-{sha[:12]}" if preview else "v" + versions[0]
            require(name == expected and item["target_commitish"] == sha, "历史标签、版本码或目标提交冲突")
            highest = max(highest, old_code)
            largest_base = max(largest_base, old_base)
            if not preview:
                latest_stable = max(latest_stable, old_code)
                largest_stable = max(largest_stable, old_base)

    if test and latest_stable > code:
        print("已有更高版本码的正式版，跳过过期测试版", file=sys.stderr)
        print("publish=false")
        sys.exit(0)
    require(code > highest, "版本码倒退，停止发布")
    require(test or base > largest_stable, "正式版本必须严格递增")
    require(base >= largest_base, "基础版本倒退，停止发布")
    exists = has_tag()
    require(current is None or exists, "已存在发布记录但缺少远端标签")
    return current, exists


def verify_assets(release):
    assets = release["assets"]
    require(len(assets) == 2 and {a["name"] for a in assets} == set(digests), "发布附件缺失或冲突")
    for asset in assets:
        require(asset["state"] == "uploaded" and asset["digest"] == digests[asset["name"]], "发布附件摘要不符")
    require(link in release["body"], "缺少对应提交的兼容性记录")


if preflight:
    history()
    print("publish=true")
    sys.exit(0)

with tempfile.TemporaryDirectory() as directory:
    apk = Path(directory) / f"MiRecorderExtender-{version if test else tag}.apk"
    shutil.copyfile(sys.argv[5], apk)
    cert = (here / "release-cert.sha256").read_text().strip()
    subprocess.run(["bash", here / "check-release.sh", channel, commit, apk, cert], check=True)
    checksum = apk.with_suffix(".apk.sha256")
    checksum.write_text(f"{hashlib.sha256(apk.read_bytes()).hexdigest()}  {apk.name}\n")
    digests = {p.name: "sha256:" + hashlib.sha256(p.read_bytes()).hexdigest() for p in (apk, checksum)}

    previous, exists = history()
    if previous is not None:
        verify_assets(previous)
        require(not previous["draft"], "发现已有草稿，请人工核对后恢复")
        print("已发布相同提交和附件，跳过")
        sys.exit(0)
    if not exists:
        subprocess.run(["gh", "api", f"repos/{repo}/git/refs", "--method", "POST",
                        "-f", "ref=" + ref, "-f", "sha=" + commit], check=True, stdout=subprocess.DEVNULL)
        require(has_tag(), "新建远端标签未生效")

    flags = ["--prerelease", "--latest=false"] if test else []
    notes = f"{version} · versionCode={code} · [兼容性记录]({link})"
    subprocess.run(["gh", "release", "create", tag, apk, checksum, "--repo", repo, "--verify-tag",
                    "--target", commit, "--draft", "--generate-notes", "--notes", notes, *flags], check=True)
    draft, _ = history()
    require(draft and draft["draft"], "未找到本次草稿")
    verify_assets(draft)
    subprocess.run(["gh", "release", "edit", tag, "--repo", repo, "--draft=false", *flags], check=True)
    published, _ = history()
    require(published and not published["draft"], "发布状态未确认")
    verify_assets(published)
    print(f"发布完成 {tag} · {commit}")
PY
