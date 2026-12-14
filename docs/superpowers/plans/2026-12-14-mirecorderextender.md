# MiRecorderExtender Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在当前 HyperOS 的原生 AI 录音纪要中添加第三方应用，以同机飞书为基准验证 Lark，交付可安装 APK、源码和实测记录。

**Architecture:** 管理页只写候选，两个 Hook 进程消费只读快照。系统框架仅在原生 VoIP 事件内补充资格，音频组件合并名单并保留原生开关、录音和 AI 流程。每个组件独立检查兼容性，规则由可在 JVM 上回归的纯 Kotlin 代码处理。

**Tech Stack:** Kotlin、Jetpack Compose、Material 3、AndroidX、libxposed API 与 Service 102.0.0、Gradle Kotlin DSL、JUnit、Compose UI Test。

**Spec:** [已批准的第二稿](../specs/2026-12-14-mirecorderextender-design.md)（`e1108a8`）。执行前同读 [AGENTS.md](../../../AGENTS.md)。

## Global Constraints

- 作者 Juicpt，应用 ID 和命名空间 `im.ixz.mirecorderextender`，应用名 `MiRecorderExtender`。首版主用户，优先适配 `shennong`、`OS4.0.2.0.XNBCNXM`、Android 17 / API 37。
- 不限制 `com.android.soundrecorder` 版本。选择适配要有唯一且有效的接口证据，保留旧实现和样例。未知系统事件语义不扩展。
- [现代模块作用域](https://github.com/libxposed/api/blob/102.0.0/api/src/main/java/io/github/libxposed/api/package-info.java) 只含 `system` 和 `com.miui.audiomonitor`。不注入录音机、Lark、飞书，不新增 KernelSU 模块。
- 只扩展明确选择的应用。保留原生源类型 7、授权、隐私、厂商禁用、企业策略、通知与停止流程。新增默认关闭。提示语和状态按设计原文。
- 不写全局设置、伪造广播或直接调用录音及云服务。无后台常驻、联网、录音、存储、通知及 root 权限。主用户完整应用搜索如需 `QUERY_ALL_PACKAGES`，说明原因并核查合并清单。
- 稳定开源库优先。每阶段按下列红灯、绿灯和审核步骤执行，提交仅含当期路径，更新计划勾选与受影响的开发说明。不得提交私钥、设备信息、厂商二进制、反编译源码或私人内容。

## Review Focus

1. 录音机更新但接口有效应继续工作，同版本缺组件也应拒绝新增扩展，能力超时可恢复。由任务 1 验证。
2. 远程写入失败但库内缓存已变化，不能把失败报告为已保存。两端乱序刷新不能复活旧授权。由任务 2 验证。
3. 同名应用、同包重装或原生接管时，名称与残留开关不能替代用户本轮确认。由任务 2、3、4 验证。
4. 同包重叠会话、一侧停用或移除后迟到的停止事件不能终止别人的录音。由任务 4、5 验证。
5. 系统名单方法从无关位置调用、嵌套、原生抛错或被内联时不得扩大影响、再次调用或虚报成功。由任务 5、6 验证。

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

测试片段列出要断言的结果，构造数据由各测试文件的局部夹具提供。各任务先执行指定测试确认因预期行为缺失而失败，构建环境错误单独排除。每项完成时核对 `git diff --cached --check`、`git diff --cached --stat` 和提交后的 `git status --short`，不使用全仓暂存。

### 任务 1　可构建工程和录音机有效性检查

**文件**　新增 `.gitignore`、`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradle/libs.versions.toml`、`gradle/wrapper/gradle-wrapper.{jar,properties}`、`gradlew`、`gradlew.bat`、`app/build.gradle.kts`、`M/AndroidManifest.xml`、`M/res/values/strings.xml`、`K/core/Compatibility.kt`、`K/compat/recorder/RecorderProbe.kt`、`T/compat/RecorderProbeTest.kt`。更新 `AGENTS.md`。

**接口**　输入 `RecorderFacts` 包含包存在性、启用状态、入口解析目标、服务及 Provider 归属、能力观测和诊断版本。输出 `RecorderProbe.check(facts: RecorderFacts): Check` 与 `selectUnique(matches: List<String>): Check`。`Check` 区分通过、待确认、不支持，携带原因和匹配标识，`isReady` 仅表示本项核验通过。

- [ ] 1. 准备隔离的 JDK 17、SDK Platform 37.0 和 Build Tools 36.0.0。使用 [AGP 9.2.1 与 Gradle 9.4.1](https://developer.android.com/build/releases/agp-9-2-0-release-notes)，校验官方 Gradle SHA-256，生成 Wrapper。首选 minSdk 33、compileSdk/targetSdk 37、JVM 17。固定 Kotlin 与同版 Compose 编译插件，使用稳定 BOM 和 JUnit 4.13.2。在无业务实现的工程执行 `./gradlew :app:tasks`，应列出测试与构建任务。
- [ ] 2. 写 `versionIsDiagnosticOnly`、`missingServiceBlocks`、`timeoutCanRecover` 和 `ambiguousMatchIsRejected`。

```kotlin
assertEquals(pass, checkKnown.copy(version = "unknown").let(RecorderProbe::check))
assertEquals(unsupported, checkMissingService.let(RecorderProbe::check))
assertEquals(pending, checkTimeout.let(RecorderProbe::check))
assertEquals(pass, checkRecovered.let(RecorderProbe::check))
assertFalse(selectUnique(listOf("v1", "v2")).isReady)
assertFalse(selectUnique(emptyList()).isReady)
```

- [ ] 3. 执行 `./gradlew :app:testDebugUnitTest --tests '*RecorderProbeTest'`，确认接口未实现导致失败。
- [ ] 4. 实现上述两个函数和 `RecorderProbe.inspect(context: Context): RecorderFacts`。用 PackageManager 核对设计中的设置入口、`AIRecordService` 和 `com.android.soundrecorder.airecordprovider`，不向录音机发起试录或权限请求。结构检查和 AI 结果分别表示。补 `upgradeAndDowngradeRechecksFacts`，模拟旧版、未知新版、降级后三次检查及入口变更，断言匹配标识不受版本号影响，缺失组件无法沿用旧结果。
- [ ] 5. 重跑测试和 `./gradlew :app:assembleDebug`，要求测试通过且产生 APK。在开发说明中补入实际工具版本、命令和路径。
- [ ] 6. 提交本阶段文件，提交说明为 `build: 建立 Android 工程和录音机能力检查`。

### 任务 2　候选身份和跨进程配置

**文件**　新增 `K/core/Selection.kt`、`K/config/SelectionStore.kt`、`K/config/XposedConnection.kt`、`T/config/SelectionStoreTest.kt`。更新 `gradle/libs.versions.toml`、`app/build.gradle.kts` 和 `M/AndroidManifest.xml`。

**接口**　`AppIdentity(packageName: String, uid: Int, firstInstallTime: Long, signer: String)`，`Candidate(identity: AppIdentity, token: String)`，`Snapshot(revision: Long, entries: List<Candidate>)`。提供 `SelectionStore.save(next: Snapshot): Result<Snapshot>`、`SelectionStore.accept(next: Snapshot): Boolean`、`SelectionStore.current(): Snapshot`，以及 `XposedConnection.state: StateFlow<ConnectionState>` 表示服务、作用域和能力。

- [ ] 1. 写 `failedCommitKeepsLastConfirmed`、`staleUpdateIgnored`、`newInstallRequiresNewOptIn`、`unsupportedSchemaDisablesNewSessions`。模拟写失败后底层缓存已是新值。

```kotlin
assertTrue(store.save(rejectedWrite).isFailure)
assertEquals(confirmed, store.current())
assertFalse(store.accept(older))
assertNotEquals(removed.token, readded.token)
assertTrue(invalidStore.current().entries.isEmpty())
```

- [ ] 2. 运行 `./gradlew :app:testDebugUnitTest --tests '*SelectionStoreTest'`，确认写失败或快照缺失的红灯。
- [ ] 3. 使用 [API](https://github.com/libxposed/api/releases/tag/102.0.0) 的 `compileOnly` 和 [Service](https://github.com/libxposed/service/releases/tag/102.0.0) 的 `implementation`。用 `XposedServiceHelper.registerListener` 管理绑定和断开。用稳定序列化库编码包含独立格式版本的单一配置值，远程组 `selection`，键 `snapshot`。
- [ ] 4. 模块后台串行提交，仅在 `commit()` 成功后发布确认值。对失败缓存重新绑定或核验后再提交。Hook 端注册并持有监听器，校验用户、字段、数量和修订号，发布只读快照，损坏时禁止新扩展。删除重加生成新标识，保留结束配对。
- [ ] 5. 重跑指定测试和 `./gradlew :app:testDebugUnitTest`，包含乱序、重复写、无作用域、断开与恢复，要求全绿。
- [ ] 6. 提交 `feat: 管理候选身份和可验证的远程配置`。

### 任务 3　Compose 应用管理

**文件**　新增 `K/ui/MainActivity.kt`、`K/ui/AppsScreen.kt`、`K/ui/AppsViewModel.kt`、`K/ui/AppCatalog.kt`、`T/ui/AppCatalogTest.kt`、`D/ui/AppsScreenTest.kt`、`M/res/drawable/ic_launcher.xml`。更新清单、字符串、版本目录和应用构建文件。

**接口**　消费任务 1 的 `Check` 和任务 2 的配置及连接状态。提供 `AppCatalog.filter(rows: List<AppRow>, query: String): List<AppRow>`，`AppsViewModel.state: StateFlow<AppsState>`，`@Composable fun AppsScreen(state: AppsState, onAction: (AppsAction) -> Unit)`。界面事件包括搜索、添加、确认、撤销和移除。

- [ ] 1. 写 `sameLabelKeepsBothPackages`、`excludeIneligibleApps` 和 Compose 用例 `saveFailureDoesNotAddRow`、`removeShowsPending`。覆盖无桌面入口、已停用、系统包、模块自身、重名及原生重复项。

```kotlin
assertEquals(listOf("com.larksuite.suite"), AppCatalog.filter(rows, "LARKSUITE").map { it.packageName })
assertEquals(2, AppCatalog.filter(sameLabel, "会议").size)
compose.onNodeWithText("移除已保存，生效待确认").assertIsDisplayed()
```

- [ ] 2. 执行 `./gradlew :app:testDebugUnitTest --tests '*AppCatalogTest' :app:assembleDebugAndroidTest`，确认缺失的目录规则和 UI 入口。
- [ ] 3. 实现主用户应用查询、按包名区分、异步图标加载及生命周期刷新。用 Compose Material 3 展示作用域、兼容性、搜索和移除确认。仅持久化选中身份，保留原生开关。写失败、配置待生效和无可见性分别显示，不暴露内部类名。只显示可证实的状态，远程提交成功后不能据此显示 Hook 已生效。
- [ ] 4. 重跑步骤 2。用测试数据执行 `./gradlew :app:connectedDebugAndroidTest`，检查大字体、深浅色、返回和提示。没有已授权测试设备时保留待测项，不把测试 APK 编译当作已执行。
- [ ] 5. 提交 `feat: 用 Compose 管理第三方录音候选`。

### 任务 4　音频组件列表和原生开关

**文件**　新增 `K/compat/audiomonitor/MonitorAdapter.kt`、`K/compat/audiomonitor/voip_v1/VoipV1.kt`、`K/core/NativeList.kt`、`K/core/SessionGate.kt`、`K/hook/ModuleEntry.kt`、`K/hook/HookGroup.kt`、`M/resources/META-INF/xposed/{java_init.list,module.prop,scope.list}`、`T/compat/MonitorAdapterTest.kt`、`T/core/SessionGateTest.kt`。

**接口**　消费任务 1 的选择函数和任务 2 的只读快照。提供 `mergeNative(base: NativeList, additions: List<NativeEntry>): NativeList`、`SessionGate.decide(event: VoipEvent, eligible: Boolean): Decision`。事件包含用户、包、会话、音源和开始或结束状态，结果区分原生放行、接受扩展、忽略扩展。`ModuleEntry : XposedModule` 用 `onPackageReady` 调用 `MonitorAdapter.install(loader: ClassLoader, group: HookGroup)`。

- [ ] 1. 写 `mergeTwiceIsStable`、`mismatchedArraysLeaveHostIntact`、`vendorTakeoverPreservesToggle`、`lateStopCannotEndNewSession`、`readdStartsOff` 和 `installFailureLeavesGroupOff`。

```kotlin
assertEquals(once, mergeNative(once, additions))
assertSame(misaligned, mergeNative(misaligned, additions))
assertFalse(readded.isEnabledForCurrentToken)
assertEquals(Decision.IGNORE, gate.decide(lateStop, false))
assertEquals(Decision.ACCEPT, gate.decide(pairedStopAfterRemoval, false))
```

- [ ] 2. 运行 `./gradlew :app:testDebugUnitTest --tests '*MonitorAdapterTest' --tests '*SessionGateTest'`，验证合并及配对行为尚未实现。
- [ ] 3. 配置入口 `im.ixz.mirecorderextender.hook.ModuleEntry`、最低与目标 API 102、静态作用域。按设计核验 `CloudControlUtil.initCloudData`、`refreshAppList`、`onPreferenceChange` 和 `VoipRecordIntentReceiver.onReceive`。使用原生结果构造完整的新数组和集合，验证后替换，失败回滚。在重复刷新时剔除上一轮自己的条目，不移除刚由厂商接管的同包项。
- [ ] 4. 校验安装身份、禁用列表、协议、原生明确开启和本次添加标识。用原机可解析的两个会议页面匹配 Lark，无页面的应用保持原生判断。接收边界按原始会话配对，保留已接受会话的停止。原生事件不改。日志只记阶段和原因，限频。用 `nativeEntryWinsWithoutOldConsent` 和 `blockedOrDisabledNeverStarts` 断言原生条目不重复、旧开关不自动授权、禁用时无扩展会话。
- [ ] 5. 重跑步骤 2 和 `./gradlew :app:assembleDebug`，校验 APK 中的三份元数据及两条作用域，模拟单侧失效及云配置变化。此阶段不对外宣称录音可用。
- [ ] 6. 提交 `feat: 扩展原生音频组件列表并隔离会话`。

### 任务 5　系统框架的 VoIP 事件适配

**文件**　新增 `K/compat/framework/FrameworkAdapter.kt`、`K/compat/framework/hyperos4/AudioEvents.kt`、`K/core/EventPolicy.kt`、`T/compat/FrameworkAdapterTest.kt`、`T/core/EventPolicyTest.kt`。更新 `K/hook/ModuleEntry.kt`。

**接口**　消费只读配置、`HookGroup` 和会话配对规则。`ModuleEntry.onSystemServerStarting` 调用 `FrameworkAdapter.install(loader: ClassLoader, group: HookGroup)`。`EventPolicy.allowExtension(context: EventContext, snapshot: Snapshot): Boolean` 只判断是否补充资格。上下文包含事件、客户端 UID、系统原判、是否企业接管及调用位置。

- [ ] 1. 写 `onlyQualifiedSourceSeven`、`unknownEnterpriseBranchKeepsResult`、`nestedCallsRestoreContext`、`nativeFailureProceedsOnce`、`unselectedNativeAppUnchanged`、`removedSessionStillEnds`。覆盖同签名语义变化以及不支持的系统构建。

```kotlin
assertTrue(policy.allowExtension(selectedVoice, snapshot))
assertFalse(policy.allowExtension(selectedVoice.copy(source = 1), snapshot))
assertFalse(policy.allowExtension(enterpriseUnknown, snapshot))
assertFalse(policy.allowExtension(outsideBroadcast, snapshot))
assertEquals(1, originalCallsAfterThrow)
assertNull(contextAfterThrow)
```

- [ ] 2. 执行 `./gradlew :app:testDebugUnitTest --tests '*FrameworkAdapterTest' --tests '*EventPolicyTest'`，确认策略未实现。
- [ ] 3. 仅对实证系统实现绑定 `AudioServiceInjector.broadcastRecorderState(int, AudioRecordingConfiguration)` 和 `supportVoipMode(String)`。在同步调用内保存并最终恢复上下文。使用实际客户端 UID 与包名匹配候选，排除企业、K 歌及其他调用。保留原生的两次资格查询、0/2 与 1/3 状态映射及广播权限。异常时不得重复调用原方法。
- [ ] 4. 只在内存中查快照，限制活动配对记录数量，单独处理移除后的结束。无可靠身份、冲突或关键方法失效时禁止新扩展。无实机证据不得反优化。
- [ ] 5. 补 `mixedAdaptersAndLateRemoval`，分别让音频组件和框架先收到删除、模拟两侧均迟到和两端状态语义不一致。断言先更新的一端拒绝新扩展、界面保持待确认、已有配对仍可结束。重跑步骤 2 与 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`，核对无关调用、作用域和日志。
- [ ] 6. 提交 `feat: 限定系统 VoIP 事件的应用扩展范围`。

### 任务 6　安装包、设备验证与开源交付

**文件**　新增 `scripts/check-apk.sh`、`README.md`、`docs/compatibility.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`，更新 `AGENTS.md`。产物在 `app/build/outputs/apk/debug/app-debug.apk`，签名密钥和设备原始输出留在仓库外。

**接口**　消费任务 1 至 5 的实际 APK。提供 `bash scripts/check-apk.sh <apk>`，不满足签名、ID、入口、权限或作用域要求时返回非零，成功输出 SHA-256。交付可侧载的测试签名 APK，明确签名用途，不宣称正式发布。

- [ ] 1. 先写包检查，使用缺失元数据的测试 ZIP 和错误应用 ID 验证会失败。核对清单、签名与 `system`、`com.miui.audiomonitor` 两条作用域。运行以下命令并检查结果。

```sh
./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
bash scripts/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

- [ ] 2. 复核目标设备与版本，先记录未介入时飞书和 Lark 的原生基线。只操作授权设备。真实通话需要双方同意的测试对端，不向私人联系人发起呼叫。无对端时继续可做的安装、列表和故障回退验证，单独标明语音证据缺口。
- [ ] 3. 核实包名和原有安装状态后安装 APK。检查模块加载、作用域和两个目标内的实际回调。涉及系统重启时确认影响和窗口。用原生页面检验搜索、添加、默认关闭、单独开关、重复刷新、删除、重加、停用与恢复。验证无关应用和已有飞书设置保持不变。
- [ ] 4. 依设计对比提示后手动与原生自动模式、两端轮流发言、耳机回放、停止保存、转写、纪要及普通录音。检查迟到停止、进程异常和兼容性回退。若系统方法没有命中，记录证据并补针对性失败测试，再修复和重跑受影响阶段。
- [ ] 5. 写中文安装、构建、兼容性、故障恢复、已知限制和隐私说明。记录事实等级及回滚结果，补齐 Apache-2.0 许可证和依赖归属。核对所有文档命令与最终 APK 摘要。修复后必须重验最终产物。
- [ ] 6. 提交 `docs: 交付构建验证、兼容性记录和使用说明`，检查剩余文件、分阶段提交及最终差异，独立审阅后给出可安装文件和实际验证结果。不推送、不发布。
