# 解锁后自动准备应用名单 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 已启用的应用在首次解锁后自动准备，完全不打开原生页面也能核验结果。

**Architecture:** 复用系统端解锁后的受保护握手。在音频端现有异步安装复核回到主线程时，若本轮已获握手确认且宿主尚无名单，最多主动初始化一次。保留通话按需初始化、原生页面、云更新和首页只读检查。

**Tech Stack:** Kotlin、libxposed 102、Android Handler、现有协程和 JUnit，沿用 Gradle 及 APK 校验脚本。

**Spec:** [已批准的短设计](../specs/2026-12-14-auto-prepare-design.md)（`bf8d560`）。实机对照为 `test.104`。

## Global Constraints

- 保留当前开发分支、`master` 和历史包。逐阶段独立实现、先红后绿、按路径提交、独立审阅，最后整体复核。不推送。
- 仅主用户，沿用两处作用域。禁止改握手协议、授权、通知、开关规则、音源和会话控制。无新权限、服务、网络、页面拉起、模拟事件、轮询或新增自动重试。
- `V` 为 `app/src/main/kotlin/im/ixz/mirecorderextender/compat/audiomonitor/voip_v1`，`T` 为 `app/src/test/kotlin/im/ixz/mirecorderextender/compat`。测试片段中的辅助函数在测试类内用已有合成候选和计数器实现。
- 提交前仅暂存本阶段路径，运行 `git diff --cached --check` 和 `git diff --cached --stat`。设备、日志和签名材料留在仓库外。

## Review Focus

1. 配置失效或换轮时，旧任务不能触发初始化或消耗新配置的机会。
2. 原生已在初始化、重复握手或初始化回调重入，不能二次准备或覆盖较新结果。
3. 初始化异常、缺少名单或仅有空候选，不能显示虚假成功、打断握手或影响后续真实事件。
4. 首次核验在解锁前或确认前到达，等有有效安装行且凭据确认后才能准备。进程重建应重新获得一次机会。
5. 未进入原生页的重启测试必须能证明准备独立于管理页检查，仍保留原生开关。

---

### Task 1: 限制主动初始化的时机与次数

**Files:** 修改 `V/MonitorSettings.kt`，新增 `T/AutoPreparationTest.kt`。

**Interfaces:** 在现有 `MonitorListPublication` 添加 `fun prepareOnce(eligible: () -> Boolean, initialized: () -> Boolean, prepare: () -> Boolean): Boolean?`。返回 null 表示跳过，true 表示本轮有效快照已发布，false 表示实际尝试失败。

- [ ] **1.1** 先写合成测试，使用真实 publication 和可控回调。分别覆盖 coldOnce、skippedThenEligible、nativeInFlight、reentrant、failedThenNativeRecovery、freshProcess。

```kotlin
assertNull(attempt(eligible = false))
assertNull(attempt(initialized = true))
publication.initialize({ assertNull(attempt()) }, {})
assertEquals(true, attempt { assertNull(attempt()); true })
assertNull(attempt())
assertEquals(1, calls)
// 独立失败实例。失败不得自动重试，原生初始化仍可重新发布。
assertEquals(false, attempt { error("故障") })
assertNull(attempt())
assertEquals(true, freshProcessAttempt())
```

- [ ] **1.2** 运行 `./gradlew :app:testDebugUnitTest --tests '*AutoPreparationTest'`，预期缺少 prepareOnce；接入空实现后确认冷启动断言失败。
- [ ] **1.3** 实现接口。与原生初始化计数共享同步边界，先核对条件再占用本进程一次机会；不得持锁调用宿主初始化、跨进程查询或执行日志。异常隔离，跳过不消耗机会。跨线程交错以原有换代规则拒绝过期发布。
- [ ] **1.4** 运行 `./gradlew :app:testDebugUnitTest --tests '*AutoPreparationTest' --tests '*MonitorGenerationTest' --tests '*MonitorProjectionTest'`，预期全部通过。
- [ ] **1.5** 提交 `feat: 限制音频进程主动准备名单的次数与重入`。

### Task 2: 接入解锁后的已确认配置

**Files:** 修改 `V/VoipV1.kt`、`V/MonitorSettings.kt`、`V/MonitorSelection.kt`、`T/AutoPreparationTest.kt`、`AGENTS.md`、`docs/usage.md` 和 `docs/compatibility.md`。

**Interfaces:** 消费 Task 1 的 `MonitorListPublication.prepareOnce(eligible: () -> Boolean, initialized: () -> Boolean, prepare: () -> Boolean): Boolean?`。在 `V/MonitorSelection.kt` 新增 `internal fun prepareVerifiedList(rows: Verified, current: () -> Verified?, generation: MonitorGeneration, publication: MonitorListPublication, initialized: () -> Boolean, initialize: () -> Unit): Boolean?`。复用 `VoipV1` 中 selection 的主线程发布回调，不改系统端。

- [ ] **2.1** 在测试中用真实 MonitorGeneration、Verified、MonitorListPublication 及 peekAudio 串联校验。补充 waitingForAck、emptyRows、staleVerified、revoked、readOnlyPeek、firstHandshakePrepares、failedListStillUnknown 和 nativeTakeover，用真实快照及位集作断言。

```kotlin
generation.publish(snapshot)
assertNull(runPreparation())
assertTrue(generation.arm(snapshot))
assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
assertEquals(0, calls)
assertEquals(true, runPreparation())
assertEquals(Mask(1, 0), peek()?.mask)
assertNull(runPreparation())
assertEquals(1, calls)
// 独立的失效、空名单及原生接管用例
assertNull(prepareAfterRevocation())
assertNull(prepareStaleVerified())
assertNull(prepareEmptyRows())
assertEquals(HostState.LIST_UNKNOWN, peekAfterFailedAttempt()?.state)
assertEquals(Mask.EMPTY, peekAfterTakeover()?.mask)
```

- [ ] **2.2** 运行 `./gradlew :app:testDebugUnitTest --tests '*AutoPreparationTest'`，预期新增入口缺失或握手成功后仍未准备。
- [ ] **2.3** 实现 prepareVerifiedList。仅在当前 Verified 引用匹配、安装行非空、凭据已确认时申请一次机会。执行后复查资格，并以同一 Verified 确已发布为成功依据。原生接管后掩码可以为空，首页仍须求交集。
- [ ] **2.4** 在现有主线程更新后调用该入口。首次握手未确认时跳过，成功握手已有的 `selection.prepare()` 会重新核对安装与企业限制。调用 `settings.ensureVendor(context)` 复用实查的原生初始化和合并。隔离可选准备失败，避免与初始化回调互相调度。使用 HookLog 限频记录「音频组件已自动准备应用名单」或「音频组件自动准备未确认」，不记录载荷。首页 peek 不得调用准备。
- [ ] **2.5** 同步开发约定和使用说明。兼容性文档补充 test.104 已有实测基线、冷启动首次手动进入设置的证据，区分新版本待验和真实首通待验。
- [ ] **2.6** 运行 `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`，确认测试全绿、Lint 无新增错误。复查 MonitorProjectionTest 的首次事件兜底、MonitorGenerationTest 的初始化失效及 MonitorConnectionTest 的迟到凭据。校验 Markdown 本地链接。
- [ ] **2.7** 提交 `feat: 解锁后在双端核验通过时自动准备应用名单`。

## 整体复核与交付

- [ ] 复核全分支及 `8de99d4..HEAD`，重点查原生回调、拒绝旧配置、重复握手、失联和一次性失败。按 AGENTS.md 运行全量 clean 构建、JVM、Android、Lint、两个渠道的 APK 和模拟发布、脚本语法和 actionlint。核对版本码高于 104、同证书和普通覆盖升级，在隔离模拟器验证反向覆盖被拒且数据保留。
- [ ] 原机同签升级。待用户明确确认当时空闲后，只用 KernelSU 软重启。解锁后先不启动模块或原生页，先查本轮自动准备日志、双端注册及原生开关，再开模块确认首次状态与手动重查。最后进入原生页核实两行均开启。缺证据如实标注，不能用打开页面后的就绪代替自动准备。禁止发起通话或读取私人录音。
- [ ] 输出与最终提交一致的签名 APK、Git bundle、源码 ZIP、校验和及脱敏验收记录，分开说明软重启、完整开机及实际录音验证范围。
