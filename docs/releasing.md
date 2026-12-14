# 发布与恢复

面向维护者。下载和本地验签见 [README](../README.md#下载与升级)，设备结果见[兼容性记录](compatibility.md)。工作流已做本地演练，尚无 GitHub 上受保护环境签名和实际发布的验证记录。

## 首次配置

1. 将受信仓库的默认分支设为 `master`，保留完整 Git 历史。启用 GitHub Actions，默认令牌只读。限制 `master` 更新者，允许授权维护者直接推送及合并已审阅的 PR，禁止强推和删除。重点审阅工作流、Gradle、签名与发布脚本、证书指纹变更。不要给外部 PR 开放写令牌、密钥或受信运行器。
2. 首次接入前核对所有已分发版本，包括开发分支直接侧载的包。尽量让 `master` 快进接入完整开发历史。若把长分支压缩或作为非第一父合并，`2N` 可能小于已侧载版本码。先按下文计算，确保将分发的新包可以覆盖现有安装。自动检查只能看到 GitHub 的发布记录。不要用卸载、清数据、强推或强制降级处理冲突。
3. 设置标签规则。仅授权维护者可以创建 `v*.*.*` 正式标签，必须选已审阅的 `master` 第一父链提交。为 `test-*` 允许本仓库发布作业创建。禁止移动和删除这两类标签，限制手工发布者，建议启用不可变发布。标签工作流会执行标签所指提交的代码，必须在创建前核准该提交的工作流和脚本。
4. 预先建立 [GitHub Environment](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) `release`。Deployment branches and tags 使用选定规则，分支仅 `master`，标签仅 `v*.*.*`。通配符不能代替三段版本校验。需要审批时配置独立审核者，审批期间会阻塞同队列后续版本。两种渠道只用这一个环境。
5. 在该环境的 [Secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets) 配置 `ANDROID_KEYSTORE_BASE64`（单行 Base64 编码的密钥库）、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。环境变量 `RELEASE_CERT_SHA256` 填[仓库固定指纹](../scripts/release-cert.sha256)对应的 64 位十六进制值，需与独立保存的证书核对。不要在仓库级或组织级提供这些密钥，也不要向构建或发布作业传入。
6. 长期签名密钥库做两份加密离线备份，分开保管密码、别名、证书与恢复说明，限制访问并定期在隔离环境演练恢复。对照已分发包的签名，验证恢复后的公钥指纹。禁止将私钥、编码文本或密码放进项目、日志、命令行参数和历史。发现泄露时立即暂停发布、撤销环境访问、保全审计记录，按 [Android 签名规则](https://developer.android.com/studio/publish/app-signing) 评估影响。丢失密钥时先恢复备份，换证或改指纹无法保证覆盖升级。

## 触发与版本

| 事件 | 结果 |
| --- | --- |
| PR、其他分支推送、手动运行 | 只读检查，最多保留 14 天测试和 Lint 报告。没有可下载安装包 |
| 直接推送或合并 PR 更新 `master` | 每次 push 取最终非零 `after`。创建 `test-<版本码>-<提交前12位>` 和 Pre-release，附 `MiRecorderExtender-X.Y.Z-test.<版本码>.apk` 和同名 `.apk.sha256`。不设为 Latest |
| 新建 `vX.Y.Z` | 要求标签已存在、与该提交基础版本一致，提交在 `master` 第一父链且本次完整 CI 通过。可首次直接发布正式版，无需已有同提交预发布。附 `MiRecorderExtender-vX.Y.Z.apk` 和同名 `.apk.sha256` |

删除引用、移动标签、其他标签和 `test-*` 均不发版。一次只推送一个正式标签，避免 [GitHub 事件限制](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#push)。两渠道从构建开始共用 [`queue: max` 队列](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#concurrency)，普通 CI 独立。最多等待 100 个运行，超出会被取消。按开始排队时间处理，不能保证与提交顺序完全一致。不要并行手工发布。

- 基础版本是提交内 [gradle.properties](../gradle.properties) 的 `VERSION_NAME=X.Y.Z`，各段为无多余前导零的非负整数。使用完整检出，计算 `N=$(git rev-list --first-parent --count <提交SHA>)`。测试版为 `X.Y.Z-test.<2N>`，正式版为 `X.Y.Z`。同提交版本码依次为 `2N`、`2N+1`，下次提交的测试版至少为 `2N+2`。允许范围为 [1 至 2100000000](https://developer.android.com/studio/publish/versioning)。
- **防降级覆盖两个渠道。** 签名前、创建发布前及草稿公开前，分页读取已发布版本，按各历史标签指向的提交重算版本。每个新包的版本码必须高于两渠道共同最高码，基础版本按三段数值比较，不能低于任一已发布基础版本。正式版还须高于所有已发布正式版的基础版本。测试版可以沿用相同基础版本，例如同一基础版本依次发布测试版 200、正式版 201 和测试版 202。禁止在 202 之后补发 201。已有更高码正式版时跳过过期测试版。
- 同标签、同提交、同渠道且 APK 和校验文件摘要一致的已发布记录可幂等跳过。重跑不会自动增加版本码，重建也不保证字节一致。来源不明、标签与目标不一致、历史缺失、查询异常和同码异产物均停止。保护依赖保留历史、标签与发布记录，不能替设备核查未发布的本地包或阻止特权强制降级。

## 工作流与复核

[android.yml](../.github/workflows/android.yml) 固定 Action 的完整提交，[升级前核实官方发布与输入](https://docs.github.com/en/actions/reference/security/secure-use)。三个作业各自按触发 SHA 完整检出，不持久化检出令牌。使用 Ubuntu 24.04、JDK 17、SDK Platform 37.0、Build Tools 36.0.0 和项目 Wrapper。

- `build` 用 [release-channel.sh](../scripts/release-channel.sh) 核实原始事件，复核 Wrapper，执行单元测试、Lint、Debug、Android 测试包、未签名 Release 构建和隔离测试。只有发布事件传递未签名 APK。
- `sign` 使用只读令牌复核历史。仅签名步骤接收四个密钥及环境指纹，在受限临时目录校验对齐、包名、权限、版本、不可调试属性、模块内容和证书，签名后重验并清理。单独运行 [check-release.sh](../scripts/check-release.sh) 从原始事件重算版本并核对签名。仅按本次运行的产物 ID 传递 APK，保留一天，缺失或摘要不符直接失败。
- 仅 `publish` 获得 `contents: write`。由 [publish-release.sh](../scripts/publish-release.sh) 核对事件、版本和包，测试标签仅在缺失时创建。通过 [gh release create](https://cli.github.com/manual/gh_release_create) 创建带生成说明及对应提交兼容性链接的草稿，核对[远端附件](https://docs.github.com/en/rest/releases/releases#list-releases)的名称、上传状态和两个 SHA-256，再用 [gh release edit](https://cli.github.com/manual/gh_release_edit) 公开并复查。测试版在两个步骤均显式传 `--prerelease --latest=false`。

工作流中调用的接口如下。依赖运行器提供的 `GITHUB_EVENT_NAME`、`GITHUB_REF`、`GITHUB_SHA`、`GITHUB_REPOSITORY` 和 `GITHUB_EVENT_PATH`，由查询或发布步骤单独设置 `GH_TOKEN`。最后一条命令会写入远端，仅限发布作业。

```sh
bash scripts/release-channel.sh "$GITHUB_EVENT_PATH" "$GITHUB_SHA"
bash scripts/publish-release.sh --preflight "$CHANNEL" "$TAG" "$GITHUB_SHA"
bash scripts/check-release.sh "$CHANNEL" "$GITHUB_SHA" "$APK" "$(cat scripts/release-cert.sha256)"
bash scripts/publish-release.sh "$CHANNEL" "$TAG" "$GITHUB_SHA" "$APK"
```

本地按 [AGENTS.md](../AGENTS.md#验证与交付) 验证两个渠道。`test-release.sh` 使用系统 Python 3、PyYAML（Ubuntu 的 `python3-yaml`）、`jq`、临时 Git 仓库、一次性证书和模拟的 GitHub CLI，无需真实凭据。actionlint 1.7.12 尚不识别 `queue`，[配置](../.github/actionlint.yaml) 只过滤此工作流的这条完整诊断。测试另行解析 YAML，要求队列为 `max` 且禁止取消前次运行。升级到支持该语法的版本后删除兼容配置，再运行 `actionlint .github/workflows/android.yml`。

## 失败恢复与首次发布验收

1. 环境未配置、签名失败或证书不一致时，确认环境保护、密钥、别名和备份证书。修复后重新运行原始 push 对应的工作流。中间产物过期时重跑全部作业。手动触发只做检查。不得使用 Debug 或临时证书替代。
2. 查询异常时先只读复核关联的运行、标签、草稿及附件。若仅已创建同目标测试标签且无发布记录，可重跑。已有草稿时停止，留存草稿和附件供核查，尤其检查残缺上传、两个摘要、目标 SHA、签名和当前最高版本。不要自动删除、覆盖或直接公开残缺草稿。冲突或版本过期时在受审的新提交修复并递增版本，正式版使用新标签。
3. 真实仓库首次运行时检查普通分支、外部 PR 和手动运行均无环境、发布或 APK，直接推送和合并只发布最终提交。确认 Pre-release 不改变 Latest，正式版附件名、标签指向及兼容性记录正确。从 Releases 下载并按 README 校验两种包和校验文件。
4. 在获授权隔离设备依次验证测试版到测试版、测试版转正、正式版到后续测试版的普通覆盖安装，检查版本、签名、首装时间、UID、应用启动和专用测试配置保留。再确认旧测试版、旧正式版及异证书包被拒，原配置未变。结果见[覆盖升级记录](compatibility.md#覆盖升级)。LSPosed 远程配置、真实通话和录音仍需分别实测。
