#!/usr/bin/env bash
# 仅输出可直接写入 GITHUB_OUTPUT 的白名单值。推送以外的事件不采信载荷中的 ref。
set -euo pipefail
python3 - "$@" <<'PY'
import json
import os
import re
import subprocess
import sys
from pathlib import Path


def require(condition, message):
    if not condition:
        sys.exit(message)


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def ci():
    print("channel=ci")
    sys.exit(0)


require(len(sys.argv) == 3, "用法 bash scripts/release-channel.sh <event-json> <commit>")
if os.environ["GITHUB_EVENT_NAME"] != "push":
    ci()
event = json.loads(Path(sys.argv[1]).read_text())
ref = event["ref"]
if event["deleted"] is True or (ref != "refs/heads/master" and not ref.startswith("refs/tags/v")):
    ci()
require(event["deleted"] is False and ref == os.environ["GITHUB_REF"], "推送引用不符")
require(event["repository"]["full_name"] == os.environ["GITHUB_REPOSITORY"], "推送仓库不符")
commit = sys.argv[2]
require(re.fullmatch("[0-9a-f]{40}", commit) and commit != "0"*40 and
        event["after"] == commit == os.environ["GITHUB_SHA"] == git("rev-parse", "HEAD"),
        "after 与检出提交不一致")
require(git("rev-parse", "--is-shallow-repository") == "false", "必须检出完整历史")
chain = git("rev-list", "--first-parent", "refs/remotes/origin/master").splitlines()
require(commit in chain, "目标提交必须在 master 第一父链")
values = re.findall(r"^VERSION_NAME=(.*)$", git("show", f"{commit}:gradle.properties"), re.M)
part = r"(?:0|[1-9][0-9]*)"
require(len(values) == 1 and re.fullmatch(rf"{part}\.{part}\.{part}", values[0]), "VERSION_NAME 无效")
base = values[0]
stable = ref != "refs/heads/master"
code = 2 * int(git("rev-list", "--first-parent", "--count", commit)) + int(stable)
require(1 <= code <= 2100000000, "versionCode 越界")
if stable:
    require(event["created"] is True and event["forced"] is False and event["before"] == "0"*40,
            "正式发布只允许新建标签")
    require(ref == "refs/tags/v" + base and git("rev-parse", "--verify", ref + "^{commit}") == commit,
            "正式标签与版本或提交不符")
    channel, version, tag = "stable", base, "v" + base
else:
    channel, version, tag = "test", f"{base}-test.{code}", f"test-{code}-{commit[:12]}"
print(f"channel={channel}\ncode={code}\nversion={version}\ntag={tag}")
PY
