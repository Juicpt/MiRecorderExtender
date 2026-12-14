# 生效检查、精简界面与项目说明 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 首页按方案 A 给出可核验的就绪结论和必要的下一步，精简 README，补齐 LSPosed 模块简介。

**Architecture:** 两个宿主分别读取当前凭据与已核实候选。前台通过私有 Provider 发起一次限时检查，将两份回报和当前本机条件合并为四项状态。诊断独立于原有就绪协议 2 和会话处理。

**Tech Stack:** Kotlin、Jetpack Compose Material 3、现有协程、Android ContentObserver / ContentProvider、libxposed 102、JUnit、AndroidJUnitRunner、Gradle、Build Tools 36.0.0。

**Spec:** [已批准的设计稿](../specs/2026-12-14-status-and-copy-design.md)（`6d9bbb8`），基于 `0.1.0-test.74`。

## Global Constraints

- 沿用当前开发分支，保持 `master` 不变。每阶段独立实现、先测后改、按路径提交、独立审阅，通过后再进入下一阶段。最后整体复核。不推送、不发版。
- 主用户，`im.ixz.mirecorderextender`，仅 `system`、`com.miui.audiomonitor`。保持所有权限、原生许可、提示、开关、录音控制和停止保存逻辑。禁止轮询、热重载、常驻服务、网络请求和管理页调用受保护的小米接口。
- 每轮至少 128 位随机值，最多等待 3 秒，成功超过 60 秒降为历史结果。最多 128 个候选。不得传包名清单、开关、音频或原凭据。不得从日志、勾选或运行进程推断就绪。
- 路径简写 `M`、`T`、`I` 分别指 `app/src/{main,test,androidTest}/kotlin/im/ixz/mirecorderextender` 对应目录。`F` 代表 `M/compat/framework`，`V` 代表 `M/compat/audiomonitor/voip_v1`。每个阶段按需同步 `AGENTS.md` 中变化的约定。
- 定向 JVM 命令均为 `./gradlew :app:testDebugUnitTest` 后接列明的 `--tests` 参数。Android 用例按 `AGENTS.md` 在隔离模拟器安装 Debug 和测试包并执行 `AndroidJUnitRunner`。红灯须是新增断言或缺失接口，绿灯须全部通过，不能把编译测试包当作运行。
- 下文测试片段给出用例名与断言，夹具和必要调用由实施者补齐。每阶段只暂存 Files 列出的实际改动路径和相应的 `AGENTS.md` 维护条目，运行 `git diff --cached --check`、`git diff --cached --stat`，按所列消息提交。证据脱敏，设备、密钥和厂商样本留在仓库外。

## Review Focus

1. 两端各有合格候选但互不重叠，或者仅第 128 个候选重叠，结论须正确。
2. 读取恰逢凭据收窄、撤销或原生名单重建，不能返回旧集合或触发重验。
3. 共享系统 UID 的错误调用包、重复回报、旧请求和退后台后的回复均不能点亮状态。
4. 相同配置重新绑定、安装身份变化或上次目录读取晚到，旧绿色结果须立即失效。
5. 设置入口点击前被停用或改归属，提示手动进入。大字模式下仍可看见处理办法并操作。

---

### Task 1: 两端只读状态与候选快照

**Files:** 新建 `M/status/HostEvidence.kt`、`T/status/HostEvidenceTest.kt`，修改 `F/MonitorConnection.kt`、`V/MonitorSettings.kt`、`V/MonitorSelection.kt`、`T/compat/MonitorConnectionTest.kt`、`T/compat/MonitorGenerationTest.kt`。

**Interfaces:** 复用 `Readiness.tag(Snapshot): ReadinessTag?`。提供 `HostRole`（`FRAMEWORK`、`AUDIO`）、`HostState`（`READY`、`NOT_READY`、`LIST_UNKNOWN`）、`Mask(low: Long, high: Long)`、`HostEvidence(tag: ReadinessTag, state: HostState, mask: Mask)`，缺失本轮有效配置时返回 null。角色由调用通道另行绑定。

- [ ] **1.1** 先写下列断言及对应合成夹具。当前条目须以完整 Candidate 身份匹配，名单明确为空与未知分开。

```kotlin
@Test fun lastCandidate() = assertEquals(Mask(0, Long.MIN_VALUE), maskOf(all128, all128.entries.takeLast(1)))
@Test fun peekAfterTenSeconds() { assertEquals(before, probeCount); assertEquals(0, scheduled.size) }
@Test fun restrictedOrRevoked() { assertEquals(onlyB, peek.mask); assertNotEquals(READY, revoked?.state) }
@Test fun listLost() = assertEquals(LIST_UNKNOWN, unknown?.state)
```

- [ ] **1.2** 运行 `--tests '*HostEvidenceTest' --tests '*MonitorConnectionTest' --tests '*MonitorGenerationTest'`，确认新检查尚不存在。
- [ ] **1.3** 在 `HostEvidence.kt` 实现 `maskOf(snapshot: Snapshot, verified: Collection<Candidate>): Mask`。按完整配置下标编码，`Mask.intersect(other: Mask): Mask`、`Mask.validFor(count: Int): Boolean` 覆盖 0、63、64、127 和越界。只有 READY 可携带非空结果。
- [ ] **1.4** 在 `MonitorConnection` 增加 `peek(): HostEvidence?`。只读当前代的存活链接与已收窄子集，检查采样前后的配置、链接、已撤销标记和有效集合。沿用已核实的唯一 UID 结果，禁止调用 `ready`、`verified(name)`、重试或发起握手。
- [ ] **1.5** 在 `MonitorSettings` 的现有更新点先作废、成功后发布不可变的本轮名单及候选结果。`MonitorSelection.peek(settings: MonitorSettings): HostEvidence?` 只读匹配本轮的 `verified()`、`generation.ready` 及该快照。冷启动未知不触发 `ensureVendor`，排除厂商和系统名单，禁止后台读取主线程可变数组。检查异常不得撤销正常业务凭据。
- [ ] **1.6** 重跑 1.2 和 `--tests '*Monitor*Test' --tests '*SessionGateTest'`。健康交接、撤销、重新发布、厂商接管和旧会话回归全绿。
- [ ] **1.7** 提交 `feat: 提供两个宿主的只读就绪快照`。

### Task 2: 前台请求与私有状态回传

**Files:** 新建 `M/status/{StatusWire,HostObserver,StatusProvider,StatusClient}.kt`、`T/status/StatusRoundTest.kt`、`I/status/StatusProviderTest.kt`，修改 `F/FrameworkAdapter.kt`、`V/VoipV1.kt`、`V/MonitorSelection.kt`、`app/src/main/AndroidManifest.xml`。

**Interfaces:** 消费 Task 1 的 `MonitorConnection.peek()` 和 `MonitorSelection.peek(settings)`。`HostObserver(role: HostRole, read: () -> HostEvidence?)` 提供 `attach(context: Context)` 与 `close()`。`suspend fun StatusClient.check(context: Context, snapshot: Snapshot): RoundResult` 返回 `RoundResult(framework: Reply, audio: Reply)`。`Reply(evidence: HostEvidence?, failure: Failure?)` 记录成功或缺席、异常、构建不符、配置失配。取消须关闭该轮。

- [ ] **2.1** 核对目标样本中两个宿主的主用户 UID、私有组件访问和内容通知路径。先写以下用例，覆盖两端到达次序互换、错误来源、共享 UID 错包、空调用包、角色混淆、同修订不同摘要、Bundle 往返、重复冲突、不可重放和取消。

```kotlin
@Test fun sharedUidWrongPackage() = assertFalse(accept(1000, "other", FRAMEWORK))
@Test fun lateOrCancelled() { assertFalse(acceptAt(3001L)); assertFalse(newRound.accept(oldReport)) }
@Test fun wrongBuildOrDigest() = assertFalse(result.complete)
@Test fun privateEndpoint() { assertFalse(info.exported); assertFalse(info.grantUriPermissions) }
```

- [ ] **2.2** 运行 `--tests '*StatusRoundTest'` 及 `./gradlew :app:assembleDebugAndroidTest`，确认新增契约缺失。
- [ ] **2.3** `StatusWire` 固定 authority `im.ixz.mirecorderextender.status`、路径 `/check/<32位小写十六进制随机值>`、方法 `report`、检查协议 1。仅允许标量字段，核实格式、长度、角色、完整 tag、状态与位集范围，拒绝额外参数。`im.ixz.mirecorderextender.status.StatusProvider` 在管理进程中禁止导出和 URI 授权，只受理此方法。先核对 Binder UID 1000 和实际 callingPackage `android` / `com.miui.audiomonitor`，禁止从参数推断身份。无查询、写业务数据或控制入口。
- [ ] **2.4** `StatusClient` 在发出通知前建立本轮，使用 SecureRandom、elapsedRealtime、单一前台内存请求和限时等待。后台 `notifyChange(uri, null, 0)`。按角色各收一次，不能用重复回报凑齐两个角色，冲突拒绝。保留已确认的分项，旧轮清理不得清掉新轮。超时与取消不等待阻塞中的 Binder 返回。
- [ ] **2.5** 仅整组启用后，利用框架已有的应用上下文和音频端首次成功 attach 的应用上下文，在独立后台任务幂等注册观察者。监听固定父路径的子 URI，回调只校验、限频和排队。回传前核实固定私有组件归属模块包、类名、进程和启用状态。注册、采样、发送失败隔离且不泄露载荷，允许下次合法挂接重试。不得依赖 UI、在音频路径做 IPC、主动拉起音频组件或影响原有回包。
- [ ] **2.6** 重跑 2.2，隔离模拟器运行新增 Provider 用例与原 `ReadinessParcelTest`。验证合并清单、错误调用被拒、序列化、超时及取消。模拟器不能替代原机两个进程的实际调用。
- [ ] **2.7** 提交 `feat: 按需回传系统框架与应用通话录音状态`。

### Task 3: 前台检查、状态判定与过期处理

**Files:** 新建 `M/ui/HealthCheck.kt`、`T/ui/HealthCheckTest.kt`、`I/ui/CheckRefreshTest.kt`。修改 `M/compat/recorder/RecorderProbe.kt`、`M/config/XposedConnection.kt`、`M/ui/{AppCatalog,AppsViewModel,MainActivity}.kt`、`T/compat/RecorderProbeTest.kt`、`T/config/SelectionStoreTest.kt`、`T/ui/AppCatalogTest.kt`。

**Interfaces:** 消费 `StatusClient.check`。`RecorderProbe.issue(facts: RecorderFacts): RecorderIssue?` 提供结构化原因，与 `checkStructure` 共用判据。增加 `AppsState.health: Health`，含 `summary`、四项有类型的结果 `lsposed, recorder, framework, audio`、可操作的 `remedy`、`checkedAtMillis: Long?`、`stale: Boolean`。`AppsViewModel.resume()`、`pause()`、`recheck()` 控制生命周期，保留现有浏览和保存接口。

- [ ] **3.1** 用合成时钟、连接、目录和可控延迟的回报写回归。覆盖录音机缺失、停用、未知版本结构正常、作用域缺一、系统不支持、空配置和不可见名单。每个测试只改变一个条件。

```kotlin
@Test fun disjoint() = assertEquals(NO_COMMON, summary(framework = maskA, audio = maskB))
@Test fun lastBitMatches() = assertEquals(READY, summary(framework = bit127, audio = bit127))
@Test fun missingScope() { assertEquals(0, requests); assertEquals(AUDIO_SCOPE, health.remedy) }
@Test fun oldRefreshFinishes() = assertNotEquals(READY, afterRebind.summary)
@Test fun expiredWithoutPoll() { assertTrue(at(60_001L).stale); assertEquals(1, requests) }
@Test fun mixedVendorRows() = assertNull(AppCatalog.nativePackages(mixedJson))
```

- [ ] **3.2** 运行 `--tests '*HealthCheckTest' --tests '*AppCatalogTest' --tests '*RecorderProbeTest' --tests '*SelectionStoreTest'` 及编译新 Android 测试，确认失败。
- [ ] **3.3** 复用录音机声明核查，不改变宿主使用的 `checkStructure` 和 AI 判定。`Catalog` 保存结构化检查及 `FrameworkProfile.knownBuild` 结果。混合缺字段的原生名单不能视作完整，也不能丢掉已明确的原生条目。本机名单不完整时由宿主快照判定，只有本机身份有效的候选参与交集，读取失败保留已确认的配置。
- [ ] **3.4** `suspend fun XposedConnection.refreshAndRead(): ConnectionState`，在原串行队列刷新后返回本轮状态。为绑定分配代次，相同内容的重新绑定也撤销旧检查。仅在适用时用 `getRunningTargets()` 区分明确过期的宿主，查询失败、无进程或勾选均不作成功依据。保持旧写入失败锁定。
- [ ] **3.5** `HealthCheck.evaluate(connection: ConnectionState, catalog: Catalog?, result: RoundResult?): Health` 按设计表优先级判断。已知的用户、配置、作用域、录音机或系统问题优先。无候选、全部失效、检查中、未知名单和超时分别处理。仅两份本轮成功与本机集合三方交集非空才就绪。检查详情保留各项独立结论。
- [ ] **3.6** `MainActivity` 前后台驱动 ViewModel。等待同轮连接和目录完成，合并重复触发，显式重查可替换旧轮。前台收到相关包安装、卸载或替换、绑定变化或已确认保存时立即淘汰旧结果，按需重新读取。用可取消任务实现 3 秒等待与 60 秒过期，计时依赖单调时钟。暂停撤销任务，取消后迟到的读取不得覆盖新状态。浏览、编辑和保存不受诊断阻塞。
- [ ] **3.7** 重跑 3.2，在模拟器运行 `CheckRefreshTest`、已有 `AppsScreenTest`。复核同摘要重绑、安装身份变更、返回前台、保存失败和无轮询。
- [ ] **3.8** 提交 `feat: 根据本轮连接与共同候选判定扩展状态`。

### Task 4: A 布局、应用操作与原生入口

**Files:** 修改 `M/ui/{AppsScreen,AppsViewModel,MainActivity,AppCatalog}.kt`、`M/compat/recorder/RecorderProbe.kt`、`app/src/main/res/values/strings.xml`、`I/ui/AppsScreenTest.kt`、`I/compat/RecorderEntryTest.kt`，新建 `M/ui/HealthCard.kt`。

**Interfaces:** 消费 `AppsState.health` 和 `recheck()`。增加 `AppsAction.Recheck`、`AppsAction.DismissNotice`、`RecorderProbe.settingsIntent(context: Context): Intent?`。`AppsScreen(state: AppsState, onAction: (AppsAction) -> Unit, openSettings: () -> Boolean)` 由 Activity 注入跳转，更新全部调用方。

- [ ] **4.1** 先写界面测试。用可控检查结果和假的跳转捕获次数，补测大字、深色、系统返回、搜索同名包、保存成功与失败。

```kotlin
@Test fun compactHome() { onNodeWithText("扩展已就绪").assertIsDisplayed(); onNodeWithText("待验证").assertDoesNotExist() }
@Test fun expandAndRetry() { click("检查详情"); assertFourRows(); click("重新检查"); assertEquals(1, retries) }
@Test fun actionVisible() = onNodeWithText(missingScopeHelp).assertIsDisplayed()
@Test fun targetChanged() { assertNull(intent); assertEquals(0, launches) }
@Test fun removedIcon() = assertNull(iconAfterUninstall)
```

- [ ] **4.2** 先用旧调用接口在隔离模拟器运行首页断言，确认旧版缺少摘要。再补重查和入口的接口测试。
- [ ] **4.3** `HealthCard(health: Health, onRecheck: () -> Unit)` 默认折叠，按方案 A 原地展示结论、四项、时间和重查。错误时直接显示处理办法，过期时去掉成功色，按钮有无障碍说明。移除固定副标题、实现文字、长期说明和按包名硬编码的标签。新增所有用户文案放入字符串资源。
- [ ] **4.4** 已添加行保留图标、名称、移除和必要异常，点名称核对包名。图标随安装身份和更新变化失效。添加列表与确认可辨认同名包。添加与移除确认保留设计指定的隐私、自动模式、原生开关和历史录音提醒。只有保存确认后才短暂显示「已添加，请在 AI 录音纪要中开启」或「已移除」，消失时不能清掉后到的错误。
- [ ] **4.5** 列表下放「打开 AI 录音纪要」。复用现有显式 Intent 构造与解析，在点击时核对启用、导出、精确组件及访问权，失败或启动抛错只提示从录音机设置进入。返回自动刷新，不代开任何开关。
- [ ] **4.6** 重跑全部 Android 用例，核对浅色、深色及大字下折叠、异常、浏览和确认交互，无重叠或不可达操作。还原隔离模拟器设置。
- [ ] **4.7** 提交 `feat: 精简应用管理页并按需展开生效检查`。

### Task 5: 模块简介、安装包校验与使用文档

**Files:** 修改 `app/src/main/AndroidManifest.xml`、`app/src/main/res/values/strings.xml`、`scripts/{check-apk,test-apk}.sh`、`README.md`、`docs/compatibility.md`、`AGENTS.md`。新建 `docs/usage.md`、`docs/building.md`。保留现有 `docs/releasing.md` 的单一发布规则来源。

**Interfaces:** 应用级 `android:description="@string/module_description"`。沿用现有 APK 校验脚本的参数和退出码。README 链接四份专题文档。

- [ ] **5.1** 先增加错误描述引用、私有 Provider 错误归属、导出和允许 URI 授权的独立夹具。沿用实际二进制清单和 `reject`，确保命中预期拒绝原因。

```bash
reject '模块简介' bash scripts/check-apk.sh "$work/description"
reject '状态组件' bash scripts/check-apk.sh "$work/authority"
reject '状态组件' bash scripts/check-apk.sh "$work/exported"
reject '状态组件' bash scripts/check-apk.sh "$work/grant"
```

- [ ] **5.2** 运行 `./gradlew :app:assembleDebug :app:assembleRelease && bash scripts/test-apk.sh`，确认现有检查漏检或缺少简介。每次提交后需重建再校验版本。
- [ ] **5.3** 增加简介「为小米录音机的 AI 录音纪要添加更多可选应用。」从 APK 中解析 application 本身的资源引用及对应文本，按独立节点核对状态 Provider 类、authority、未导出、禁止授权和实际 DEX 类，不能混用 AndroidX 或 libxposed 的属性。保留权限与版本校验。
- [ ] **5.4** README 压到一屏左右，保留用途、使用条件、下载升级、启用与添加、录音同意、常见问题、文档导航、作者及许可证。把校验、状态含义、隐私、停用与排错移入 usage，环境和构建移入 building。不虚构发布地址。兼容性文档区分 test.48 与 test.74，按原验收记录补齐覆盖、双端和开关证据，另记用户实测群组通话开麦触发录制，明确未验部分。更新开发约定。
- [ ] **5.5** 重跑 5.2 与 `bash scripts/test-release.sh`，确认正常包通过、变造包按原因被拒。用 Python 标准库按每份文档所在目录解析本地 Markdown 链接，要求 `assert not missing`，逐条核对操作与现有界面一致。
- [ ] **5.6** 提交 `docs: 精简使用说明并校验 LSPosed 简介与私有组件`。

## 整体复核与交付

- [ ] 独立审阅 `6d9bbb8..HEAD` 的设计覆盖、只读边界、并发、隐私及文档。逐项复现并修复影响交付的问题，复核通过后锁定最终提交，使用本地进度记录避免验证后再提交勾选导致版本变化。
- [ ] 最终 HEAD 执行 `AGENTS.md` 中的 clean 构建、全部 JVM 测试、Lint、Android 测试、两渠道 APK 与发布脚本测试、脚本语法和 actionlint。核对测试数及错误，保留警告记录。最后重建测试渠道。
- [ ] 只向用户交付现有长期证书签名的非调试测试 APK。核对证书和版本码高于 74 及实际已安装版本。仅在隔离模拟器验 74 → 新包普通覆盖，再验证反向安装被拒且数据保留。源码 Git bundle、浏览 ZIP、APK、校验和与脱敏验收报告按最终提交输出到 `build/outputs/`，保留旧交付。
- [ ] 在已授权原机核实设备、版本和证书后才普通覆盖安装。查看 LSPosed 简介、旧进程提示、原生跳转和既有 Lark、飞书开关。需要重启时等用户明确确认当时空闲，只用 KernelSU 软重启，无法使用就保留待验。复连后核对真实双端回报、展开与重查、开关保持。禁止硬重启、读取私人录音或发起真实通话。将实测、用户反馈、模拟结果与未验证项分别记录。
