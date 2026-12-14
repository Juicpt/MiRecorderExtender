# MiRecorderExtender Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在当前 HyperOS 的原生 AI 录音纪要中添加第三方应用，以同机飞书为基准验证 Lark，交付可安装 APK、源码、实测记录以及 GitHub Actions 自动打包与发版流程。

**Architecture:** 管理页只写候选，两个 Hook 进程消费只读快照。系统框架仅在原生 VoIP 事件内补充资格，音频组件合并名单并保留原生开关、录音和 AI 流程。每个组件独立检查兼容性，规则由可在 JVM 上回归的纯 Kotlin 代码处理。

**Tech Stack:** Kotlin、Jetpack Compose、Material 3、AndroidX、libxposed API 与 Service 102.0.0、Gradle Kotlin DSL、JUnit、Compose UI Test、GitHub Actions、Android Build Tools、GitHub CLI。

**Spec:** [已批准的第二稿](../specs/2026-12-14-mirecorderextender-design.md)（`e1108a8`）。计划第四稿涵盖 GitHub Actions 自动打包、`master` 直接推送或合并后的测试发布和同证书升级验证。执行前同读 [AGENTS.md](../../../AGENTS.md)。

## Global Constraints

- 作者 Juicpt，应用 ID 和命名空间 `im.ixz.mirecorderextender`，应用名 `MiRecorderExtender`。首版主用户，优先适配 `shennong`、`OS4.0.2.0.XNBCNXM`、Android 17 / API 37。
- 不限制 `com.android.soundrecorder` 版本。选择适配要有唯一且有效的接口证据，保留旧实现和样例。未知系统事件语义不扩展。
- [现代模块作用域](https://github.com/libxposed/api/blob/102.0.0/api/src/main/java/io/github/libxposed/api/package-info.java) 只含 `system` 和 `com.miui.audiomonitor`。不注入录音机、Lark、飞书，不新增 KernelSU 模块。
- 只扩展明确选择的应用。保留原生源类型 7、授权、隐私、厂商禁用、企业策略、通知与停止流程。新增默认关闭。提示语和状态按设计原文。
- 不写全局设置、伪造广播或直接调用录音及云服务。无后台常驻、联网、录音、存储、通知及 root 权限。主用户完整应用搜索如需 `QUERY_ALL_PACKAGES`，说明原因并核查合并清单。
- 稳定开源库优先。每阶段按下列红灯、绿灯和审核步骤执行，提交仅含当期路径，更新计划勾选与受影响的开发说明。不得提交私钥、设备信息、厂商二进制、反编译源码或私人内容。
- 可供用户安装的测试版和正式版使用同一应用 ID、同一长期签名证书，均为不可调试的 Release 构建。每次直接推送到 `master` 或合并 PR 更新 `master` 时，构建并通过检查后自动发布 GitHub Pre-release。保留正式版 `vX.Y.Z` 标签发布流程。普通 CI 不提供可下载的 Debug APK。

## Review Focus

1. 录音机更新但接口有效应继续工作，同版本缺组件也应拒绝新增扩展，能力超时可恢复。由任务 1 验证。
2. 远程写入失败但库内缓存已变化，不能把失败报告为已保存。两端乱序刷新不能复活旧授权。由任务 2 验证。
3. 同名应用、同包重装或原生接管时，名称与残留开关不能替代用户本轮确认。由任务 2、3、4 验证。
4. 同包重叠会话、一侧停用或移除后迟到的停止事件不能终止别人的录音。由任务 4、5 验证。
5. 系统名单方法从无关位置调用、嵌套、原生抛错或被内联时不得扩大影响、再次调用或虚报成功。由任务 5、6 验证。

发版另需验证其他分支误发、直接推送漏发、外部 PR 获取签名权限、两渠道证书不一致、覆盖升级失败、标签错配和重跑覆盖附件的风险，见任务 6、7。自动构建不能代替通话验收。

---

## 目录与执行约定

下文 `M` 代表 `app/src/main`，`K` 代表 `app/src/main/kotlin/im/ixz/mirecorderextender`。测试根 `T`、`D` 分别为 `app/src/test/kotlin/im/ixz/mirecorderextender` 和 `app/src/androidTest/kotlin/im/ixz/mirecorderextender`。每项下的相对文件名均从所列根目录解析。

| 目录 | 职责 |
| --- | --- |
| `K/core` | 纯规则、快照、身份与会话配对 |
| `K/compat/{recorder,audiomonitor,framework}` | 每个目标独立的检查和适配，保留历史版本 |
| `K/config`、`K/ui` | 远程配置、包查询、Compose 管理页 |
| `K/hook`、`M/resources/META-INF/xposed` | 进程分发、异常隔离、Hook 生命周期和声明 |
| `docs/compatibility.md`、`README.md`、`AGENTS.md` | 实测证据、用户说明、开发约定 |
| `.github/workflows/android.yml`、`scripts/`、`docs/releasing.md` | 自动构建与发版、可本地复现的校验、维护者签名与恢复指引 |

测试片段列出要断言的结果，构造数据由各测试文件的局部夹具提供。各任务先执行指定测试确认因预期行为缺失而失败，构建环境错误单独排除。每项完成时核对 `git diff --cached --check`、`git diff --cached --stat` 和提交后的 `git status --short`，不使用全仓暂存。

### 任务 1　可构建工程和录音机有效性检查

**文件**　新增 `.gitignore`、`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradle/libs.versions.toml`、`gradle/wrapper/gradle-wrapper.{jar,properties}`、`gradlew`、`gradlew.bat`、`app/build.gradle.kts`、`M/AndroidManifest.xml`、`M/res/values/strings.xml`、`K/core/Compatibility.kt`、`K/compat/recorder/RecorderProbe.kt`、`T/compat/RecorderProbeTest.kt`。更新 `AGENTS.md`。

**接口**　输入 `RecorderFacts` 包含包存在性、启用状态、入口解析目标、服务及 Provider 归属、能力观测和诊断版本。输出 `RecorderProbe.check(facts: RecorderFacts): Check` 与 `selectUnique(matches: List<String>): Check`。`Check` 区分通过、待确认、不支持，携带原因和匹配标识，`isReady` 仅表示本项核验通过。

- [x] 1. 准备隔离的 JDK 17、SDK Platform 37.0 和 Build Tools 36.0.0。使用 [AGP 9.2.1 与 Gradle 9.4.1](https://developer.android.com/build/releases/agp-9-2-0-release-notes)，校验官方 Gradle SHA-256，生成 Wrapper。首选 minSdk 33、compileSdk/targetSdk 37、JVM 17。固定 Kotlin 与同版 Compose 编译插件，使用稳定 BOM 和 JUnit 4.13.2。在无业务实现的工程执行 `./gradlew :app:tasks`，应列出测试与构建任务。
- [x] 2. 写 `versionIsDiagnosticOnly`、`missingServiceBlocks`、`timeoutCanRecover` 和 `ambiguousMatchIsRejected`。

```kotlin
assertEquals(pass, checkKnown.copy(version = "unknown").let(RecorderProbe::check))
assertEquals(unsupported, checkMissingService.let(RecorderProbe::check))
assertEquals(pending, checkTimeout.let(RecorderProbe::check))
assertEquals(pass, checkRecovered.let(RecorderProbe::check))
assertFalse(selectUnique(listOf("v1", "v2")).isReady)
assertFalse(selectUnique(emptyList()).isReady)
```

- [x] 3. 执行 `./gradlew :app:testDebugUnitTest --tests '*RecorderProbeTest'`，确认接口未实现导致失败。
- [x] 4. 实现上述两个函数和 `RecorderProbe.inspect(context: Context): RecorderFacts`。用 PackageManager 核对设计中的设置入口、`AIRecordService` 和 `com.android.soundrecorder.airecordprovider`，不向录音机发起试录或权限请求。结构检查和 AI 结果分别表示。补 `upgradeAndDowngradeRechecksFacts`，模拟旧版、未知新版、降级后三次检查及入口变更，断言匹配标识不受版本号影响，缺失组件无法沿用旧结果。
- [x] 5. 重跑测试和 `./gradlew :app:assembleDebug`，要求测试通过且产生 APK。在开发说明中补入实际工具版本、命令和路径。
- [x] 6. 提交本阶段文件，提交说明为 `build: 建立 Android 工程和录音机能力检查`。

### 任务 2　候选身份和跨进程配置

**文件**　新增 `K/core/Selection.kt`、`K/config/SelectionStore.kt`、`K/config/XposedConnection.kt`、`T/config/SelectionStoreTest.kt`。更新 `gradle/libs.versions.toml`、`app/build.gradle.kts` 和 `M/AndroidManifest.xml`。

**接口**　`AppIdentity(packageName: String, uid: Int, firstInstallTime: Long, signer: String)`，`Candidate(identity: AppIdentity, token: String)`，`Snapshot(revision: Long, entries: List<Candidate>)`。提供 `SelectionStore.save(next: Snapshot): Result<Snapshot>`、`SelectionStore.accept(next: Snapshot): Boolean`、`SelectionStore.current(): Snapshot`，以及 `XposedConnection.state: StateFlow<ConnectionState>` 表示服务、作用域和能力。

- [x] 1. 写 `failedCommitKeepsLastConfirmed`、`staleUpdateIgnored`、`newInstallRequiresNewOptIn`、`unsupportedSchemaDisablesNewSessions`。模拟写失败后底层缓存已是新值。

```kotlin
assertTrue(store.save(rejectedWrite).isFailure)
assertEquals(confirmed, store.current())
assertFalse(store.accept(older))
assertNotEquals(removed.token, readded.token)
assertTrue(invalidStore.current().entries.isEmpty())
```

- [x] 2. 运行 `./gradlew :app:testDebugUnitTest --tests '*SelectionStoreTest'`，确认写失败或快照缺失的红灯。
- [x] 3. 使用 [API](https://github.com/libxposed/api/releases/tag/102.0.0) 的 `compileOnly` 和 [Service](https://github.com/libxposed/service/releases/tag/102.0.0) 的 `implementation`。用 `XposedServiceHelper.registerListener` 管理绑定和断开。用稳定序列化库编码包含独立格式版本的单一配置值，远程组 `selection`，键 `snapshot`。
- [x] 4. 模块后台串行提交，仅在 `commit()` 成功后发布确认值。对失败缓存重新绑定或核验后再提交。Hook 端注册并持有监听器，校验用户、字段、数量和修订号，发布只读快照，损坏时禁止新扩展。删除重加生成新标识，保留结束配对。
- [x] 5. 重跑指定测试和 `./gradlew :app:testDebugUnitTest`，包含乱序、重复写、无作用域、断开与恢复，要求全绿。
- [x] 6. 提交 `feat: 管理候选身份和可验证的远程配置`。

### 任务 3　Compose 应用管理

**文件**　新增 `K/ui/MainActivity.kt`、`K/ui/AppsScreen.kt`、`K/ui/AppsViewModel.kt`、`K/ui/AppCatalog.kt`、`T/ui/AppCatalogTest.kt`、`D/ui/AppsScreenTest.kt`、`M/res/drawable/ic_launcher.xml`。更新清单、字符串、版本目录和应用构建文件。

**接口**　消费任务 1 的 `Check` 和任务 2 的配置及连接状态。提供 `AppCatalog.filter(rows: List<AppRow>, query: String): List<AppRow>`，`AppsViewModel.state: StateFlow<AppsState>`，`@Composable fun AppsScreen(state: AppsState, onAction: (AppsAction) -> Unit)`。界面事件包括搜索、添加、确认、撤销和移除。

- [x] 1. 写 `sameLabelKeepsBothPackages`、`excludeIneligibleApps` 和 Compose 用例 `saveFailureDoesNotAddRow`、`removeShowsPending`。覆盖无桌面入口、已停用、系统包、模块自身、重名及原生重复项。

```kotlin
assertEquals(listOf("com.larksuite.suite"), AppCatalog.filter(rows, "LARKSUITE").map { it.packageName })
assertEquals(2, AppCatalog.filter(sameLabel, "会议").size)
compose.onNodeWithText("移除已保存，生效待确认").assertIsDisplayed()
```

- [x] 2. 执行 `./gradlew :app:testDebugUnitTest --tests '*AppCatalogTest' :app:assembleDebugAndroidTest`，确认缺失的目录规则和 UI 入口。
- [x] 3. 实现主用户应用查询、按包名区分、异步图标加载及生命周期刷新。用 Compose Material 3 展示作用域、兼容性、搜索和移除确认。仅持久化选中身份，保留原生开关。写失败、配置待生效和无可见性分别显示，不暴露内部类名。只显示可证实的状态，远程提交成功后不能据此显示 Hook 已生效。
- [x] 4. 重跑步骤 2。只在隔离模拟器或专用测试设备用测试数据执行 `./gradlew :app:connectedDebugAndroidTest`，检查大字体、深浅色、返回和提示。不得用临时签名覆盖主力机上的长期签名版本。没有可用的隔离环境时保留待测项，不能用测试 APK 编译替代执行。
- [x] 5. 提交 `feat: 用 Compose 管理第三方录音候选`。

第三阶段已通过 34 项 JVM 测试和 12 项 Android 测试。为隔离同时连接的个人手机，使用 [AGENTS.md](../../../AGENTS.md) 中显式指定测试模拟器的 instrumentation 命令执行同一套测试。未运行 `connectedDebugAndroidTest`。Android 13 模拟器已核对搜索、无桌面入口、深浅色、大字和返回行为。真实 LSPosed 与小米原生列表留到第六阶段。

### 任务 4　音频组件列表和原生开关

执行补充已获用户批准。增加 `K/compat/audiomonitor/voip_v1/MonitorReadiness.kt`、共享就绪契约及测试。按设计「双端就绪核验」在完整接收组可用后才响应受保护的专用请求，核对应用与进程、系统调用方、模块构建、事件协议和本轮配置。验证宿主原生调用不受影响、无接收组、错误调用方、错误协议与修订不一致均不提供就绪证明。可在应用构建中启用 BuildConfig。

**文件**　新增 `K/compat/audiomonitor/MonitorAdapter.kt`、`K/compat/audiomonitor/voip_v1/VoipV1.kt`、`K/core/NativeList.kt`、`K/core/SessionGate.kt`、`K/hook/ModuleEntry.kt`、`K/hook/HookGroup.kt`、`M/resources/META-INF/xposed/{java_init.list,module.prop,scope.list}`、`T/compat/MonitorAdapterTest.kt`、`T/core/SessionGateTest.kt`。

**接口**　消费任务 1 的选择函数和任务 2 的只读快照。提供 `mergeNative(base: NativeList, additions: List<NativeEntry>): NativeList`、`SessionGate.decide(event: VoipEvent, eligible: Boolean): Decision`。事件包含用户、包、会话、音源和开始或结束状态，结果区分原生放行、接受扩展、忽略扩展。`ModuleEntry : XposedModule` 用 `onPackageReady` 调用 `MonitorAdapter.install(loader: ClassLoader, group: HookGroup)`。

- [x] 1. 写 `mergeTwiceIsStable`、`mismatchedArraysLeaveHostIntact`、`vendorTakeoverPreservesToggle`、`lateStopCannotEndNewSession`、`readdStartsOff` 和 `installFailureLeavesGroupOff`。

```kotlin
assertEquals(once, mergeNative(once, additions))
assertSame(misaligned, mergeNative(misaligned, additions))
assertFalse(readded.isEnabledForCurrentToken)
assertEquals(Decision.IGNORE, gate.decide(lateStop, false))
assertEquals(Decision.ACCEPT, gate.decide(pairedStopAfterRemoval, false))
```

- [x] 2. 运行 `./gradlew :app:testDebugUnitTest --tests '*MonitorAdapterTest' --tests '*SessionGateTest'`，验证合并及配对行为尚未实现。
- [x] 3. 配置入口 `im.ixz.mirecorderextender.hook.ModuleEntry`、最低与目标 API 102、静态作用域。按设计核验 `CloudControlUtil.initCloudData`、`refreshAppList`、`onPreferenceChange` 和 `VoipRecordIntentReceiver.onReceive`。使用原生结果构造完整的新数组和集合，验证后替换，失败回滚。在重复刷新时剔除上一轮自己的条目，不移除刚由厂商接管的同包项。
- [x] 4. 校验安装身份、禁用列表、协议、原生明确开启和本次添加标识。用原机可解析的两个会议页面匹配 Lark，无页面的应用保持原生判断。接收边界按原始会话配对，保留已接受会话的停止。原生事件不改。日志只记阶段和原因，限频。用 `nativeEntryWinsWithoutOldConsent` 和 `blockedOrDisabledNeverStarts` 断言原生条目不重复、旧开关不自动授权、禁用时无扩展会话。
- [x] 5. 重跑步骤 2 和 `./gradlew :app:assembleDebug`，校验 APK 中的三份元数据及两条作用域，模拟单侧失效及云配置变化。此阶段不对外宣称录音可用。
- [x] 6. 提交 `feat: 扩展原生音频组件列表并隔离会话`。

### 任务 5　系统框架的 VoIP 事件适配

执行补充已获用户批准。增加 `K/compat/framework/MonitorConnection.kt` 及测试，复用任务 4 就绪契约。系统侧在音频线程外按需核验 Provider 与对端，监听 Binder 死亡，音频路径只读同一构建、协议、有效配置下的内存结果。未就绪、过期回包、失联、配置切换和单侧安装失败禁止新扩展，保留结束配对。验证恢复和旧连接死亡回调不清除新结果。

**文件**　新增 `K/compat/framework/FrameworkAdapter.kt`、`K/compat/framework/hyperos4/AudioEvents.kt`、`K/core/EventPolicy.kt`、`T/compat/FrameworkAdapterTest.kt`、`T/core/EventPolicyTest.kt`。更新 `K/hook/ModuleEntry.kt`。

**接口**　消费只读配置、`HookGroup` 和会话配对规则。`ModuleEntry.onSystemServerStarting` 调用 `FrameworkAdapter.install(loader: ClassLoader, group: HookGroup)`。`EventPolicy.allowExtension(context: EventContext, snapshot: Snapshot): Boolean` 只判断是否补充资格。上下文包含事件、客户端 UID、系统原判、是否企业接管及调用位置。

- [x] 1. 写 `onlyQualifiedSourceSeven`、`unknownEnterpriseBranchKeepsResult`、`nestedCallsRestoreContext`、`nativeFailureProceedsOnce`、`unselectedNativeAppUnchanged`、`removedSessionStillEnds`。覆盖同签名语义变化以及不支持的系统构建。

```kotlin
assertTrue(policy.allowExtension(selectedVoice, snapshot))
assertFalse(policy.allowExtension(selectedVoice.copy(source = 1), snapshot))
assertFalse(policy.allowExtension(enterpriseUnknown, snapshot))
assertFalse(policy.allowExtension(outsideBroadcast, snapshot))
assertEquals(1, originalCallsAfterThrow)
assertNull(contextAfterThrow)
```

- [x] 2. 执行 `./gradlew :app:testDebugUnitTest --tests '*FrameworkAdapterTest' --tests '*EventPolicyTest'`，确认策略未实现。
- [x] 3. 仅对实证系统实现绑定 `AudioServiceInjector.broadcastRecorderState(int, AudioRecordingConfiguration)` 和 `supportVoipMode(String)`。在同步调用内保存并最终恢复上下文。使用实际客户端 UID 与包名匹配候选，排除企业、K 歌及其他调用。保留原生的两次资格查询、0/2 与 1/3 状态映射及广播权限。异常时不得重复调用原方法。
- [x] 4. 只在内存中查快照，限制活动配对记录数量，单独处理移除后的结束。无可靠身份、冲突或关键方法失效时禁止新扩展。无实机证据不得反优化。
- [x] 5. 补 `mixedAdaptersAndLateRemoval`，分别让音频组件和框架先收到删除、模拟两侧均迟到和两端状态语义不一致。断言先更新的一端拒绝新扩展、界面保持待确认、已有配对仍可结束。重跑步骤 2 与 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`，核对无关调用、作用域和日志。
- [x] 6. 提交 `feat: 限定系统 VoIP 事件的应用扩展范围`。

阶段 4、5 的独立复核截至 `7faaa7c`。音频组件在原始接收处配对，按原生实际准入和服务接管结果决定是否保留停止权。系统框架只对本机实证的通话音源路径补齐资格。原机 `services.jar` 的 `RecordingActivityMonitor.updateSnapshot` 在同一把锁内转交，包名取 UID 对应包列表的第一项，已加入共享 UID 变化失效和重入测试。音频配置为空的原生事件可能没有厂商广播，模块不补发。JVM 124 项和隔离模拟器 12 项通过，Debug Lint 0 错误、15 警告。尚不能确认系统实际内联、双端就绪、通话或保存。

### 任务 6　安装包、设备验证与开源交付

执行补充已获用户批准。用脱敏证据区分两端加载、就绪核验、配置应用与真实录音。记录单端不可用时的表现和恢复，缺少运行期证据的项目保留待验证。

**文件**　新增 `scripts/check-apk.sh`、`scripts/sign-apk.sh`、`README.md`、`docs/compatibility.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`，更新 `AGENTS.md`、`gradle.properties`、`app/build.gradle.kts` 和 `.gitignore`。待签名包来自 `app/build/outputs/apk/release/app-release-unsigned.apk`，签名密钥和设备原始输出留在仓库外。

**接口**　`bash scripts/check-apk.sh <apk>` 核验签名、ID、入口、权限和作用域并输出 SHA-256。`bash scripts/sign-apk.sh <unsigned-apk> <output-apk>` 供本地和 CI 共用，从受控环境取得签名材料并核对固定证书指纹。按任务 7 的版本规则准备测试包。Debug 与临时证书包仅用于隔离验证，不作为用户安装包。

- [x] 1. 先写包检查，使用缺失元数据的测试 ZIP 和错误应用 ID 验证会失败。核对清单、签名与 `system`、`com.miui.audiomonitor` 两条作用域。运行以下命令并检查结果。

```sh
./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash scripts/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

- [x] 2. 实现任务 7 的版本计算和两渠道共用的签名脚本，检查 APK 中实际版本名、版本码与公开证书指纹。已有发布证书时沿用，首次建钥需明确私钥保管位置及备份方式，禁止在聊天中传递私钥和口令。未就绪时只做隔离验签，保留同证书交付待验证。复核设备与版本，先记录未介入时飞书和 Lark 的基线。实际通话只用双方同意的测试对端，缺少对端时继续其余可做的验证。
- [ ] 3. 检查用户测试包的 ID、非调试属性、签名指纹与已安装版本，确认可覆盖后安装。遇到签名冲突或版本倒退立即停止安装并说明原因，不卸载、不清数据。检查模块加载、作用域和两端实际回调。重启前确认影响与窗口。检验搜索、添加、默认关闭、单独开关、重复刷新、删除、重加、停用与恢复。核实无关应用和已有飞书设置不变。
- [ ] 4. 依设计对比提示后手动与原生自动模式、两端轮流发言、耳机回放、停止保存、转写、纪要及普通录音。检查迟到停止、进程异常和兼容性回退。若系统方法没有命中，记录证据并补针对性失败测试，再修复和重跑受影响阶段。
- [x] 5. 写中文安装、构建、兼容性、故障恢复、已知限制和隐私说明。记录事实等级及回滚结果，补齐 Apache-2.0 许可证和依赖归属。核对所有文档命令与最终 APK 摘要。修复后必须重验最终产物。
- [x] 6. 提交 `docs: 交付构建验证、兼容性记录和使用说明`，保留最终签名包的摘要与公开证书指纹供任务 7 比对。

第 6 阶段截至 `2e17300`。步骤 3 已核对真机安装、重启后的两个作用域、挂接与就绪、Lark 搜索、移除重加、独立开关和刷新，保留单侧进程失效、完全停用及恢复待验。步骤 4 暂无专用通话对端，未发起通话或录音。详见[兼容性与实测记录](../../compatibility.md)。

### 任务 7　GitHub Actions 自动打包与发版

**文件**　新增 `.github/workflows/android.yml`、`scripts/release-channel.sh`、`scripts/check-release.sh`、`scripts/publish-release.sh`、`scripts/test-release.sh` 和 `docs/releasing.md`。复用任务 6 的版本、签名和检查逻辑，更新 `README.md` 和 `AGENTS.md`。

**接口**　`bash scripts/release-channel.sh <event-json> <commit>` 只输出 `ci`、`test` 或 `stable` 及验证过的版本参数。`bash scripts/check-release.sh <channel> <commit> <apk> <expected-cert-sha256>` 复用任务 6 的检查并校验版本、非调试属性和长期证书。`VERSION_NAME` 来自 `gradle.properties`，格式为无多余前导零的 `X.Y.Z`，只约束模块版本。

**覆盖升级规则**　两渠道固定 `im.ixz.mirecorderextender`，无应用 ID 后缀。让 `N` 等于目标提交沿 `master` 第一父链的提交数量，用完整历史执行 `git rev-list --first-parent --count <commit>`。测试版 `versionCode = 2N`、`versionName = X.Y.Z-test.<2N>`。同提交正式版 `versionCode = 2N + 1`、`versionName = X.Y.Z`，正式标签必须与之匹配。这样同一提交转正和后续推送都能递增，重跑保持原值。正式提交须在 `master` 第一父链上。发布前读取两个渠道的已发布最高版本码，拒绝倒退、非同产物的重复码、历史不全及超出 1 至 2100000000 的值。正式版本名还须高于上个正式版。若已有更新的正式版，跳过过期测试版。[Android 版本规则](https://developer.android.com/studio/publish/versioning)和[签名说明](https://developer.android.com/studio/publish/app-signing)用于核对实际升级条件。

| [触发事件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows) | 执行内容 | 产物与权限 |
| --- | --- | --- |
| `pull_request`、推送到 `master` 以外的分支、`workflow_dispatch` | 校验 Wrapper、单元测试和 Lint，构建内部 Debug、Android 测试包及未签名 Release | 只读，最多上传 14 天的测试报告。无发布密钥、不上传安装包、不创建 Release |
| `push` 更新 `master`，包括直接推送和合并 PR | 完成检查后用正式密钥签名，创建指向本次推送最终提交的 `test-<versionCode>-<短SHA>` 标签 | GitHub **Pre-release**，使用 `--prerelease --latest=false`。附件为 `MiRecorderExtender-<测试版本名>.apk` 和 `.apk.sha256`，不抢占 Latest |
| 新建 `vX.Y.Z` 正式标签 | 核对稳定版本、目标提交和已测 `master` 历史，执行同一构建、签名和检查 | 正式 GitHub Release。附件为 `MiRecorderExtender-vX.Y.Z.apk` 和 `.apk.sha256` |

按 [GitHub 安全使用建议](https://docs.github.com/en/actions/reference/security/secure-use) 固定完整提交。以下为本次核对的候选，实施及升级时复核发布来源与输入参数。

| Action | 正式发布 | 对应提交 |
| --- | --- | --- |
| `actions/checkout` | [v7.0.1](https://github.com/actions/checkout/releases/tag/v7.0.1) | `3d3c42e5aac5ba805825da76410c181273ba90b1` |
| `actions/setup-java` | [v6.3.0](https://github.com/actions/setup-java/releases/tag/v6.3.0) | `d1374f8ac74474200d16ef8ecee22c7ae7a51880` |
| `gradle/actions/setup-gradle` | [v6.5.0](https://github.com/gradle/actions/releases/tag/v6.5.0) | `e8fca55a592a1b6a1217db26eec54c8faaf5aceb` |
| `actions/upload-artifact` | [v7.0.2](https://github.com/actions/upload-artifact/releases/tag/v7.0.2) | `cf430e030ddbb5b0abf93d22962f4752f3646cd9` |
| `actions/download-artifact` | [v8.0.2](https://github.com/actions/download-artifact/releases/tag/v8.0.2) | `9000827ccba6bdab643e8b6fd33ac0654aef8333` |

- [x] 1. 写 `scripts/test-release.sh`，用本地 Git 测试仓库、一次性测试证书和模拟的 GitHub CLI 响应验证事件分类及升级顺序。断言直接推送、一次推送多个提交、普通合并、Squash 和 Rebase 更新 `master` 都触发测试版，每次推送仅使用最终提交。覆盖其他分支、仅 PR 事件、删除分支、标签删除或移动、手动运行、外部 PR、接口异常和重跑。

```sh
bash scripts/test-release.sh
# master 第一父链长度为 100 时，测试版 200，同提交正式版 201，下一次 master 更新的测试版至少 202
# 直接 push 到 master 与合并 PR 到 master 都发布测试版。其他分支和手动任务不使用发布密钥。
# v1.2、v1.2.3-rc.1、v1.02.3 不能发布正式版
# 已发布的相同附件保持不变，冲突或不完整的草稿保留并报告
```

- [x] 2. 先运行上述测试确认缺少事件分类或工作流会失败。仅当事件为 `push`、完整引用等于 `refs/heads/master` 且分支未被删除时进入测试发布。校验事件的非零 `after` SHA 与本次检出的提交一致，固定该提交构建和打标。无须关联 PR 或分析提交标题。正式标签只走正式发布分支，自动生成的 `test-*` 标签不得再次触发发布。
- [x] 3. `build` 使用 Ubuntu、JDK 17、固定 SDK 组件和 Wrapper，执行任务 6 的构建与包检查。默认权限 `contents: read`，无须查询 PR。完整检出历史并核实来源、版本及目标提交。只有满足发版条件才传递本次构建的未签名包，丢失产物立即失败。禁止用 `pull_request_target` 执行来稿，不跨工作流复用外部 PR 产物。
- [x] 4. `sign` 只接收通过检查的 `test` 或 `stable` 构建。两者使用同一个受保护的 [GitHub Environment](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) `release`，仅允许 `master` 和正式标签，分支规则应允许获授权的维护者直接推送。环境 Secrets 为 `ANDROID_KEYSTORE_BASE64`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`，环境变量为 `RELEASE_CERT_SHA256`。仅签名步骤注入，私钥在临时目录解码并保证清理。先检查对齐，再用 [apksigner](https://developer.android.com/tools/apksigner) 签名和核验指纹。缺密钥、证书不符、包名错误、可调试或版本倒退一律停止，禁止退回 Debug 签名。
- [x] 5. 仅 `publish` 获得 `contents: write`，执行 `bash scripts/publish-release.sh <channel> <tag> <commit> <apk>`。测试标签绑定本次 `master` 推送的 `after` SHA，正式标签必须已存在。核对目标后用 [GitHub CLI](https://cli.github.com/manual/gh_release_create) 的 `--verify-tag --draft --generate-notes` 创建带附件的草稿，区分预发布与正式标志。核实远端附件摘要后用 `gh release edit` 的 `--draft=false` 自动发布，测试版同时保持 `--prerelease --latest=false`，附上该提交的兼容性记录。两渠道共用发布并发组，发布前复查版本。相同标签、提交和摘要已发布则幂等跳过，冲突、旧版本、残缺草稿或查询错误时停止，不删除、不覆盖。
- [x] 6. 执行 `actionlint .github/workflows/android.yml`、`bash scripts/test-release.sh`、完整 Gradle 检查和所有脚本语法检查。用同一临时证书在隔离设备验证测试版到测试版、测试版到正式版、正式版到后续测试版的覆盖升级，核实配置保留。验证错误证书、缺少密钥、错误包名、可调试包、降级均拒绝发布。测试密钥只在本机使用，无 GitHub 运行或设备证据的部分标为待验证。
- [x] 7. `docs/releasing.md` 记录首次配置、分支及标签保护、[密钥管理](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets)、证书备份、版本递增、失败恢复和升级验证。README 说明预发布和正式下载入口、证书校验及覆盖升级条件。同步开发约定，提交 `ci: master 更新时发布同签名测试版并支持正式标签发版`。复核全部阶段和最终工作区。当前仓库未配置远端，此次计划不自动创建远端、推送或触发首发。

第 7 阶段截至 `a504154`。测试版和正式版共用最高版本码，基础版本也不得回退。直接推送、PR 合并、多提交、同码冲突、过期重跑、历史查询失败和草稿期间出现新版本均有本地演练。同一临时证书的隔离模拟器实际覆盖升级、五项降级拒绝和换证拒绝结果见[兼容性记录](../../compatibility.md)。两渠道构建、隔离签名、模拟发布、脚本语法和工作流检查通过。未配置远端，GitHub 线上运行与真实发版待验证。
