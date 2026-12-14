#!/usr/bin/env bash
# 完全隔离 Git 和 gh。先用自建历史核对分类，再用本地未签名包演练发布。
set -euo pipefail
umask 077
unset ANDROID_KEYSTORE_BASE64 ANDROID_STORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD RELEASE_CERT_SHA256
unset GH_TOKEN GITHUB_TOKEN GH_REPO GITHUB_SHA GITHUB_REF GIT_DIR GIT_WORK_TREE
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=fixture GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=$GIT_AUTHOR_NAME GIT_COMMITTER_EMAIL=$GIT_AUTHOR_EMAIL
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export GITHUB_EVENT_NAME=push GITHUB_EVENT_PATH=$work/event.json GITHUB_REPOSITORY=fixture/repo
zero=$(printf '%040d' 0)

# actionlint 1.7.12 尚不能检查 queue。按工作流实际配置检查排队及权限隔离。
/usr/bin/python3 - "$root/.github/workflows/android.yml" <<'PY'
import pathlib, sys, yaml
flow = yaml.load(pathlib.Path(sys.argv[1]).read_text(), Loader=yaml.BaseLoader)
queue = flow["concurrency"]
assert queue["queue"] == "max" and "cancel-in-progress" not in queue
assert "pull_request_target" not in flow["on"]
for name, job in flow["jobs"].items():
    assert "concurrency" not in job
    assert job.get("permissions", flow["permissions"]) == {"contents": "write" if name == "publish" else "read"}
    assert job.get("environment") == ("release" if name == "sign" else None)
    for step in job["steps"]:
        if "secrets." in str(step):
            assert name == "sign" and step["run"].startswith("bash scripts/sign-apk.sh ")
PY

reject() {
    local reason=$1
    shift
    if "$@" >"$work/log" 2>&1 || ! grep -Fq -- "$reason" "$work/log"; then
        cat "$work/log" >&2
        echo "未按预期拒绝 $reason" >&2
        exit 1
    fi
    echo "已拒绝 $reason"
}

history() {
    git init -q -b master "$work/$1"
    cd "$work/$1"
    printf 'VERSION_NAME=%s\n' "$2" > gradle.properties
    git add gradle.properties
    for ((i=0; i<$3; i++)); do
        # 最早一版的基础版本更高，用于检验新提交也不得回退。
        if ((i == 0)); then echo VERSION_NAME=999.0.0 > gradle.properties; fi
        if ((i == 1)); then printf 'VERSION_NAME=%s\n' "$2" > gradle.properties; fi
        git commit -qa --allow-empty -m fixture
    done
}

push_event() {
    export GITHUB_REF=$1
    GITHUB_SHA=$(git rev-parse HEAD)
    export GITHUB_SHA
    git update-ref refs/remotes/origin/master refs/heads/master
    jq -n --arg ref "$1" --arg after "$GITHUB_SHA" --arg before "${2:-$(git rev-parse HEAD^)}" \
        --arg zero "$zero" '{ref:$ref, after:$after, before:$before, created:($before==$zero),
        deleted:false, forced:false, repository:{full_name:"fixture/repo"}}' > "$GITHUB_EVENT_PATH"
}

classify() { bash "$root/scripts/release-channel.sh" "$GITHUB_EVENT_PATH" "$GITHUB_SHA"; }
expect_channel() {
    local actual
    actual=$(classify)
    if [[ $actual != "$1" ]]; then
        echo "渠道或版本错误，预期 $1，收到 $actual" >&2
        exit 1
    fi
}
expect_test() {
    push_event refs/heads/master "${2:-}"
    expect_channel "channel=test
code=$1
version=1.2.3-test.$1
tag=test-$1-${GITHUB_SHA:0:12}"
    echo "已验证 $3 测试版 $1"
}

history events 1.2.3 100
expect_test 200 '' 直接推送
expect_test 200 '' 同次推送重跑
git tag -a v1.2.3 -m fixture
push_event refs/tags/v1.2.3 "$zero"
expect_channel 'channel=stable
code=201
version=1.2.3
tag=v1.2.3'
for tag in v1.2 v1.2.3-rc.1 v1.02.3 v1.2.4; do
    push_event "refs/tags/$tag" "$zero"
    reject 正式标签 classify
done
push_event refs/tags/v1.2.3
reject 新建 classify
for ref in refs/heads/master refs/tags/v1.2.3; do
    push_event "$ref"
    jq --arg zero "$zero" '.deleted=true | .after=$zero' "$GITHUB_EVENT_PATH" > "$work/delete"
    mv "$work/delete" "$GITHUB_EVENT_PATH"
    expect_channel channel=ci
done
for ref in refs/heads/feature refs/heads/Master refs/tags/test-200-123456789abc; do
    push_event "$ref"
    expect_channel channel=ci
done
push_event refs/heads/master
GITHUB_EVENT_NAME=workflow_dispatch expect_channel channel=ci
GITHUB_EVENT_NAME=pull_request expect_channel channel=ci
printf '%s\n' '{"pull_request":{"head":{"repo":{"fork":true}}}}' > "$GITHUB_EVENT_PATH"
GITHUB_EVENT_NAME=pull_request expect_channel channel=ci
push_event refs/heads/master
for sha in "$zero" "$(git rev-parse HEAD^)" 'not-a-sha'; do
    jq --arg sha "$sha" '.after=$sha' "$GITHUB_EVENT_PATH" > "$work/mismatch"
    reject after bash "$root/scripts/release-channel.sh" "$work/mismatch" "$GITHUB_SHA"
done
GITHUB_REF=refs/heads/feature reject 引用 classify
GITHUB_REPOSITORY=fixture/other reject 仓库 classify
git clone -q --depth 1 "file://$PWD" "$work/shallow"
(cd "$work/shallow"; reject 完整 classify)
git commit -q --allow-empty -m next
expect_test 202 '' 后续推送
before=$GITHUB_SHA
git commit -q --allow-empty -m middle
git commit -q --allow-empty -m last
expect_test 206 "$before" 一次推送多个提交
before=$GITHUB_SHA
git checkout -q -b topic
git commit -q --allow-empty -m topic
side=$(git rev-parse HEAD)
git checkout -q master
git merge -q --no-ff topic -m merge
expect_test 208 "$before" 普通合并
git checkout -q --detach "$side"
git tag -f v1.2.3 > /dev/null
push_event refs/tags/v1.2.3 "$zero"
reject 第一父链 classify
git checkout -q master
git checkout -q -b squash
touch added
git add added
git commit -qm added
git checkout -q master
git merge -q --squash squash > /dev/null
git commit -qm squash
expect_test 210 '' Squash
git checkout -q -b rebase
git commit -q --allow-empty -m rebase
git checkout -q master
git commit -q --allow-empty -m base
git rebase -q master rebase
git checkout -q master
git merge -q --ff-only rebase
expect_test 214 "$(git rev-parse HEAD~2)" Rebase

# 用与本地 APK 匹配的提交数量建立独立仓库。正式签名材料始终留在测试进程之外。
channel=${1:-test}
base=$(sed -n 's/^VERSION_NAME=//p' "$root/gradle.properties")
n=$(git -C "$root" rev-list --first-parent --count HEAD)
history delivery "$base" "$n"
mkdir scripts
cp "$root/scripts/"{release-channel,sign-apk,check-apk}.sh scripts/
unsigned="$root/app/build/outputs/apk/release/app-release-unsigned.apk"
debug="$root/app/build/outputs/apk/debug/app-debug.apk"
case $channel in
    test)
        push_event refs/heads/master
        code=$((n * 2))
        version=$base-test.$code
        tag=test-$code-${GITHUB_SHA:0:12}
        asset=MiRecorderExtender-$version.apk
        ;;
    stable)
        git tag -a "v$base" -m fixture
        push_event "refs/tags/v$base" "$zero"
        code=$((n * 2 + 1))
        version=$base
        tag=v$base
        asset=MiRecorderExtender-v$base.apk
        ;;
    *) exit 2 ;;
esac
export ANDROID_KEY_ALIAS=fixture ANDROID_STORE_PASSWORD=fixture ANDROID_KEY_PASSWORD=fixture
keytool -genkeypair -alias fixture -keyalg RSA -keystore "$work/key.p12" -dname 'CN=Fixture' \
    -storepass:env ANDROID_STORE_PASSWORD -validity 1 >/dev/null 2>&1
cert=$(keytool -exportcert -alias fixture -keystore "$work/key.p12" \
    -storepass:env ANDROID_STORE_PASSWORD | sha256sum | cut -d' ' -f1)
printf '%s\n' "$cert" > scripts/release-cert.sha256
signed=$work/signed.apk
ANDROID_KEYSTORE_BASE64=$(base64 -w0 "$work/key.p12") EXPECTED_VERSION_CODE=$code EXPECTED_VERSION_NAME=$version \
    RELEASE_CERT_SHA256=$cert bash scripts/sign-apk.sh "$unsigned" "$signed"
unset ANDROID_KEY_ALIAS ANDROID_STORE_PASSWORD ANDROID_KEY_PASSWORD
cp "$root/scripts/check-release.sh" scripts/
check() { bash scripts/check-release.sh "$channel" "$GITHUB_SHA" "$@"; }
check "$signed" "$cert"
reject 证书 check "$signed" "$(cat "$root/scripts/release-cert.sha256")"
reject debuggable check "$debug" "$cert"
reject 渠道 bash scripts/check-release.sh ci "$GITHUB_SHA" "$signed" "$cert"

# 仅替换外部服务。记录实际请求造成的标签、草稿、附件和发布状态，禁止覆盖与删除。
mkdir "$work/bin"
export PATH="$work/bin:$PATH" GH_CONFIG_DIR="$work/gh" STATE="$work/state"
cat > "$work/bin/gh" <<'PY'
#!/usr/bin/env python3
import hashlib, json, os, pathlib, sys
path = pathlib.Path(os.environ["STATE"])
data = json.loads(path.read_text())
args = sys.argv[1:]
repo = "repos/fixture/repo/"
def option(flag):
    return args[args.index(flag) + 1]
def emit(value):
    print(json.dumps(value))
    sys.exit()
if args[0] == "api":
    endpoint = args[1].removeprefix(repo)
    if endpoint == "releases?per_page=100":
        assert "--paginate" in args and "--slurp" in args
        if os.getenv("FAIL_READ"):
            sys.exit("读取失败")
        emit([[], data["releases"]])
    if endpoint.startswith("git/matching-refs/tags/"):
        ref = "refs/tags/" + endpoint.split("/")[-1]
        emit([{"ref":ref,"object":data["refs"][ref]}] if ref in data["refs"] else [])
    assert endpoint == "git/refs" and option("--method") == "POST"
    fields = dict(a.split("=", 1) for a in args if "=" in a)
    assert fields["ref"] not in data["refs"]
    data["refs"][fields["ref"]] = dict(type="commit", sha=fields["sha"])
else:
    assert args[0] == "release" and option("--repo") == "fixture/repo"
    tag = args[2]
    test = "--prerelease" in args
    assert test == tag.startswith("test-") and ("--latest=false" in args) == test
    assert "refs/tags/" + tag in data["refs"]
    if args[1] == "create":
        assert {"--verify-tag","--generate-notes","--draft"}.issubset(args)
        assert not any(r["tag_name"] == tag for r in data["releases"])
        apk, checksum = map(pathlib.Path, args[3:5])
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        assert checksum.read_text() == f"{digest}  {apk.name}\n"
        assets = [dict(name=p.name, digest="sha256:"+hashlib.sha256(p.read_bytes()).hexdigest(),
                       state="uploaded") for p in (apk, checksum)]
        if os.getenv("CORRUPT"):
            assets[1]["digest"] = "sha256:"+"0"*64
        data["releases"].append(dict(tag_name=tag, target_commitish=option("--target"), draft=True,
                                     prerelease=test, body=option("--notes"), assets=assets))
        if os.getenv("RACE"):
            data["releases"].append(json.loads(os.environ["RACE"]))
    else:
        assert args[1] == "edit" and "--draft=false" in args
        release, = [r for r in data["releases"] if r["tag_name"] == tag]
        assert release["draft"] and release["prerelease"] == test
        release["draft"] = False
data["writes"] += 1
path.write_text(json.dumps(data))
PY
chmod +x "$work/bin/gh"
[[ $(command -v gh) == "$work/bin/gh" ]]
cp "$root/scripts/publish-release.sh" scripts/
preflight() { bash scripts/publish-release.sh --preflight "$channel" "$tag" "$GITHUB_SHA"; }
publish() { bash scripts/publish-release.sh "$channel" "$tag" "$GITHUB_SHA" "$signed"; }

echo '{"refs":{},"releases":[],"writes":0}' > "$STATE"
if [[ $channel == stable ]]; then
    reject 远端标签 preflight
    jq --arg tag "$tag" --arg sha "$(git rev-parse "refs/tags/$tag")" \
        '.refs["refs/tags/"+$tag]={type:"tag",sha:$sha}' "$STATE" > "$work/tagged"
    mv "$work/tagged" "$STATE"
fi
cp "$STATE" "$work/empty"
FAIL_READ=1 reject 读取失败 preflight
reject 渠道 bash scripts/publish-release.sh --preflight "$channel" "$tag-bad" "$GITHUB_SHA"
GITHUB_EVENT_NAME=workflow_dispatch reject 渠道 preflight
[[ $(preflight) == publish=true ]]
cmp "$STATE" "$work/empty"
CORRUPT=1 reject 摘要 publish
jq -e '.releases[0].draft' "$STATE" >/dev/null
cp "$work/empty" "$STATE"
publish
jq -e --arg tag "$tag" --arg commit "$GITHUB_SHA" --arg name "$asset" --arg channel "$channel" '
    .releases[0] | .tag_name==$tag and .target_commitish==$commit and .draft==false and
    .prerelease==($channel=="test") and (.body|contains($commit+"/docs/compatibility.md")) and
    ([.assets[].name]==[$name, $name+".sha256"])' "$STATE" >/dev/null
if [[ $channel == test ]]; then
    jq -e --arg tag "$tag" --arg commit "$GITHUB_SHA" '.refs["refs/tags/"+$tag].sha==$commit' "$STATE" >/dev/null
fi
cp "$STATE" "$work/published"
publish
cmp "$STATE" "$work/published"
jq '.releases[0].assets[0].digest="sha256:"+("0"*64)' "$work/published" > "$STATE"
reject 摘要 publish
jq '.releases[0].draft=true | .releases[0].assets=[]' "$work/published" > "$STATE"
cp "$STATE" "$work/incomplete"
reject 附件 publish
cmp "$STATE" "$work/incomplete"
jq --arg tag "$tag" '.refs["refs/tags/"+$tag].sha="f"*40' "$work/published" > "$STATE"
reject 远端标签 preflight
jq '.releases[0].target_commitish="f"*40' "$work/published" > "$STATE"
reject 目标提交 preflight

# 引用第二页的旧正式版、新测试版、新正式版，独立考验两个渠道的顺序。
other_release() {
    git tag "$1" "$2"
    jq --arg tag "$1" --arg sha "$2" --argjson pre "$3" '
        .releases=[{tag_name:$tag,target_commitish:$sha,prerelease:$pre,draft:false}]' "$work/empty" > "$STATE"
}
first=$(git rev-list --max-parents=0 HEAD)
other_release "test-2-${first:0:12}" "$first" true
reject 基础版本 preflight
other_release v999.0.0 "$first" false
if [[ $channel == stable ]]; then
    reject 正式版本 preflight
    other_release "test-$((2*n))-${GITHUB_SHA:0:12}" "$GITHUB_SHA" true
    [[ $(preflight) == publish=true ]]
else
    reject 基础版本 preflight
    other_release "v$base" "$GITHUB_SHA" false
    [[ $(preflight) == publish=false ]]
    cp "$STATE" "$work/newer-stable"
    publish
    cmp "$STATE" "$work/newer-stable"
    # 改用上一提交的同基础版本正式记录，下一次测试发布应可继续。
    prior=$(git rev-parse HEAD^)
    git tag -f "v$base" "$prior" >/dev/null
    jq --arg sha "$prior" '.releases[0].target_commitish=$sha' "$work/newer-stable" > "$STATE"
    [[ $(preflight) == publish=true ]]
fi
prior=$(git rev-parse HEAD^)
other_release "test-$((2*n-2))-${prior:0:12}" "$prior" true
[[ $(preflight) == publish=true ]]
other_release "test-$((2*n))-${prior:0:12}" "$prior" true
reject 版本码 preflight
git commit -q --allow-empty -m newer
newer=$(git rev-parse HEAD)
git update-ref refs/remotes/origin/master "$newer"
git checkout -q --detach "$GITHUB_SHA"
other_release "test-$((2*n+2))-${newer:0:12}" "$newer" true
reject 倒退 preflight
cp "$STATE" "$work/newer-test"
reject 倒退 publish
cmp "$STATE" "$work/newer-test"
jq -s '.[0].releases += .[1].releases | .[0]' "$work/published" "$work/newer-test" > "$STATE"
reject 倒退 publish
cp "$work/empty" "$STATE"
RACE=$(jq -c '.releases[0]' "$work/newer-test") reject 倒退 publish
jq -e '.releases[0].draft' "$STATE" >/dev/null
echo "发布隔离测试通过 $channel"
