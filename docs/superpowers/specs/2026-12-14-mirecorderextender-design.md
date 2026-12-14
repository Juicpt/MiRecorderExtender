# MiRecorderExtender 首版设计

作者 Juicpt · 2026-12-14 · 待用户审批

## 要解决的问题

在小米原生「AI 录音纪要」中使用原本没有列出的第三方应用。第一验收对象是 Lark 国际版，基准是同一部手机、相同场景和设置下的飞书。用户在模块中管理候选应用，在小米原生页面选择哪些应用可以使用此功能。原生录音机负责音频、保存、转写及纪要，用户继续看到原有的授权和录音提示。

首版必须支持自定义应用，不能只为 Lark 写死一个条目。列表出现、事件触发、录到双方、转写、生成纪要分别取证。任何一项缺少证据都不能以另一项代替。

## 已确认的选择

1. 以已授权连接的当前手机为第一适配目标。允许最小范围的 LSPosed 系统框架 Hook，仅扩展用户选择的应用。保持系统音源、权限、隐私、通知及应用限制。
2. 采用独立模块管理页。新增条目默认关闭，用户在原生页面主动开启。保留原生全局开关、自动录音选项和停止方式。
3. 优先现代 Xposed API，保留现有 KernelSU 与 LSPosed 环境。未经实测不声称通用兼容。
4. 未核实会议页面的应用也可以在用户勾选后按原生通话条件触发。添加时明确告知语音聊天等场景也可能触发。厂商正式支持某应用后保留当时的原生开关，模块退出该应用的管理。

### 方案取舍

| 方案 | 收益与代价 | 结论 |
| --- | --- | --- |
| 模块管理，扩展小米音频组件与系统事件资格 | 能同时处理列表和自动触发。系统框架出错的影响面大，必须限制版本、调用位置和工作量 | 用户选择 |
| 同时在原生页面加入管理入口 | 少一次应用切换，需要额外适配系统设置页的布局、生命周期与跨应用跳转 | 用户选择只保留模块入口 |
| 仅在应用进程扩展 | 不进入系统框架，可以影响列表，当前未找到让 Lark 收到同等原生自动事件的依据 | 不满足首版目标 |

不写入全局配置，不部署 KernelSU 辅助模块，不以后台服务监听麦克风。若证明 LSPosed 存在具体能力缺口，先记录失败位置和证据，再评估是否确有必要调整方案。不得通过其他方式绕过用户同意、受保护音频、企业策略或厂商禁用规则。

## 实机基线与证据

2026-12-14 只读核对了 Xiaomi 14 Pro Ti（`shennong`，国行），HyperOS `OS4.0.2.0.XNBCNXM`，Android 17 / API 37，arm64。已确认 KernelSU root、LSPosed `v2.2.2 (7954)` 守护进程和框架文件。飞书 `com.ss.android.lark` 8.10.5、Lark `com.larksuite.suite` 8.10.4 均已安装。尚未加载本模块或进行测试通话。

以下是原机文件的 SHA-256。仅记录摘要与定位信息，不分发小米二进制、反编译源码、用户应用清单、设备地址或录音。

| 目标 | SHA-256 |
| --- | --- |
| `com.android.soundrecorder` 8.2.0-99d630057（802000） | `49f1580c1ba488b6281a2169f6a8758e431b937bdfdb155dd2af1ae09d13e06a` |
| `com.miui.audiomonitor` 17.4.0.28（20260915） | `a3d12e4d71ff88e01a952f98dbe794a9f9596c117bd1529b226ca7187497f6e0` |
| `/system_ext/framework/miui-services.jar` | `55d8a8fd5cdf3d322232b8e60e0afca147e722620350e87ee4c3e29f8d345711` |
| `/system_ext/framework/miui-framework.jar` | `5d6243c23a5889e149d5cdd10d175bef75c626bc71d781e71a938a3963ec9a79` |
| LSPosed `framework.dex` | `743625323695bfe344e96ce13336dae02ed67398d648f50ebe3f6ae927d27822` |

### 原生行为

以下方法取自本机样本的静态分析。包、属性、配置和组件解析结果来自 ADB，调用关系仍需运行时验证。

| 环节 | 可复核的位置 | 对首版的影响 |
| --- | --- | --- |
| 设置入口 | 录音机 `SoundRecorderSettings$a.K0` 与 `SoundRecorderSettings.R0` 检查 `support_voip_record` 并解析 `miui.intent.action.VOIPRECORD_SETTINGS`。实机解析为 `com.miui.audiomonitor/.VoipRecordSettingsActivity` | 列表属于小米音频组件，首版不需要给录音机进程安装 Hook |
| 配置 | `voiprecord.utils.CloudControlUtil.initCloudData(Context)` 读取 `Settings.Global` 的 `voiprecord`，缺失或异常时有地区预置配置。实机有效配置共 5 项，含飞书、不含 Lark。飞书对应的 `ByteRTCMeetingActivity` 和 `ByteRTCMeetingActivityInstance` 在两个包内均可解析 | 这台手机不能只改预置数组。尚无证据确定全局值的写入方、下发时间或远端策略 |
| 显示与启用 | `voiprecord.view.VoipRecordSettingsActivity2$SettingsFragment.refreshAppList` 生成原生复选框，`setIcon` 检查安装状态与 `BlockListHelper`，`onPreferenceChange` 按包名存储开关。禁用列表另有 `app_record_blocklist` 云配置路径 | 包名、文案、键、安装状态及禁用判断必须一致。当前缓存未命中飞书或 Lark，不代表永久允许 |
| 系统事件 | `com.android.server.audio.AudioServiceStubImpl.broadcastRecorderState` 调用 `android.media.AudioServiceInjector.broadcastRecorderState`。普通 VoIP 分支需要 `supportVoipMode` 且客户端音源为 7。静态表含飞书、不含 Lark。另有独立企业策略分支 | 只改变页面不能让系统发出同等事件。保留系统产生的状态、会话、包名、音源与签名权限广播 |
| 录音控制 | `VoipRecordIntentReceiver.onReceive` 将 `state/pkg/source` 交给 `MiuiVoipRecorderService`。其 `isRecordingAllowed`、`createUIManger` 和 `IslandViewManager.chooseAppropriateUI` 有不同分支。本机超级岛属性和 VoIP 设备特性开启，AI 能力另由宿主查询 | 核对总开关、应用开关、自动模式、提示、停止路径。不能把首次提醒名单或 `VoipContentProvider` 的 AI 操作名单等同于通话事件名单 |
| 录音与纪要 | `IslandViewManager.startRecoring` 经 `AIRecorderManager` 传递配置并启动录音，停止后通知保存。录音机侧 `AIRecorderServiceBinderProxy` 校验调用者，`AIRecordService` 取配置并启动录音。另见 `AsrService.onStartCommand` 的转写、摘要分支 | 模块不直接调用录音、转写和云接口。找到入口不能证明 Lark 的实际音源、远端声音或 AI 结果 |

关键只读复核命令包括 `adb shell settings get global voiprecord`、`adb shell cmd package resolve-activity --brief -a miui.intent.action.VOIPRECORD_SETTINGS`、`adb shell pm path com.miui.audiomonitor` 和 `adb shell pm path com.android.soundrecorder`。目标组件可用 `cmd package resolve-activity --brief -n` 逐项核对。无需打开私人会议或读取历史录音。

### 参考项目

- [MiRecorderEnhancer 的筛选逻辑](https://github.com/jasongzy/MiRecorderEnhancer/blob/4db189bccf15b970f6f81680eaf7612ac57279cd/app/src/main/java/com/jasongzy/mirecorderenhancer/FilterUi.java#L459-L491) 和[转写逻辑](https://github.com/jasongzy/MiRecorderEnhancer/blob/4db189bccf15b970f6f81680eaf7612ac57279cd/app/src/main/java/com/jasongzy/mirecorderenhancer/TranscriptionHook.java#L615-L628) 针对已有录音。参考其版本核对与故障隔离，项目采用 [Apache-2.0](https://github.com/jasongzy/MiRecorderEnhancer/blob/4db189bccf15b970f6f81680eaf7612ac57279cd/LICENSE)。
- [SoundRecorderAutoTrans](https://github.com/bookgeek99/SoundRecorderAutoTrans/blob/aed6bc05fe3630c7e6727f003453fe6b0c3e381e/app/src/main/java/com/example/autotrans/AutoTransHook.java#L432-L442) 演示已有文件如何进入转写。未确认[再分发授权](https://github.com/bookgeek99/SoundRecorderAutoTrans/blob/aed6bc05fe3630c7e6727f003453fe6b0c3e381e/README.md#L148-L150)，不复用代码。
- [HyperCeiler 录音机入口](https://github.com/ReChronoRain/HyperCeiler/blob/f7da9bb4eb2645d3b918f2d0301f46937f73db4d/library/libhook/src/main/java/com/sevtinge/hyperceiler/libhook/app/SoundRecorder.java#L29-L36) 及[场景适配](https://github.com/ReChronoRain/HyperCeiler/blob/f7da9bb4eb2645d3b918f2d0301f46937f73db4d/library/libhook/src/main/java/com/sevtinge/hyperceiler/libhook/rules/soundrecorder/UnlockRecordingScene.kt#L31-L86) 提供版本差异线索。相关规则标注 AGPL v3，不复制其代码或强制打开设备能力。

上述项目均未提供本机 Lark 双向录音的验证结论。模块采用独立实现，建议以 Apache-2.0 发布，保留依赖许可及归属说明。

## 用户操作与状态

模块只管理候选应用。首次打开显示模块连接、系统框架与音频组件的作用域及版本兼容情况。无法确认运行中的 Hook 时显示「待验证」，不能仅凭安装或作用域勾选显示「运行正常」。界面示意如下，具体排版由实现者调整。

```text
MiRecorderExtender                   ＋ 添加应用
系统框架 · 已授权       音频组件 · 已授权

已添加
Lark                    待实测           移除
com.larksuite.suite

添加后，请在录音机的「AI 录音纪要」中开启应用。
```

- 添加页按名称或包名即时搜索，显示图标、名称和包名。首版覆盖当前手机主用户已安装的第三方应用，包括没有启动图标的应用。系统应用、模块自身、已卸载及停用应用不可添加。对重复项、已由原生管理的条目做去重，不能覆盖厂商配置。
- 添加成功代表已保存候选。返回原生页面时按原生规则显示复选框。全局自动录音即使已开启，也必须先由用户单独开启新条目。在原生页面关闭只影响录音资格，模块中保留候选。
- Lark 使用实机核实的会议页面信息，保留真实包名与应用名，绝不冒充飞书。其他应用按同一规则加入，默认「兼容性待验证」。添加时提示「开启后，使用通话音源的语音聊天等场景也可能触发录音。是否自动开始取决于原生设置。」没有已核实会议页面时，仍允许系统按原生条件触发。需要页面匹配的原生分支继续按原生规则处理，不猜类名，不把任意前台页面认作会议。
- 能确定音源、系统禁用、未安装或版本不兼容时说明原因。没有事件证据时，不推断为应用不支持。模块内只显示能从本地配置、框架或权威状态取得的结论，进程内独有的失败通过限频日志和排错说明提供，不新增对外暴露的调试接口。
- 删除后停止扩展该应用的新会话，重新打开原生页面后条目消失。正在进行的会话仍可用原生控件停止，保留原生停止事件及保存流程。移除不会删除录音、转写或纪要。卸载再安装、移除再添加均需重新开启。若厂商后续在原生列表和系统事件路径均已支持该包，交还原生管理，保留当时的开关值。仅更新一处时，已支持的一处原样保留，另一处只对仍由用户选择的应用补足。不得因云配置刷新重置原生开关。
- 简体中文优先，遵循系统深浅色、字体缩放和返回行为。录音提示由系统显示，模块不另做覆盖层。

## 实现边界与保护措施

以下为工程建议，待审阅后用于制定计划。用户授权系统框架作用域，不代表可以修改系统分区或其他应用的授权。

### 模块及配置

- 建议使用 Kotlin、Android 原生视图和 Gradle Wrapper。应用 ID 建议为 `io.github.juicpt.mirecorderextender`。首版以当前设备为测试基线。安装范围和经过实测的兼容范围分开说明。
- 原机框架 DEX 的 `XposedInterface.LIB_API` 为 102，存在 `onSystemServerStarting`、`onPackageReady` 和 `getRemotePreferences`。采用 [libxposed API](https://github.com/libxposed/api)、[service](https://github.com/libxposed/service) 和现代模块元数据。仅声明系统框架及 `com.miui.audiomonitor` 两个目标。实现时验证目标框架的系统进程及远程配置能力，不把静态接口当成可用性证明。
- 模块应用是候选配置的唯一写入方。通过 [XposedService](https://github.com/libxposed/service/blob/master/service/src/main/java/io/github/libxposed/service/XposedService.java) 读写版本化配置。仅存包名、用户范围、安装身份及本次添加标识等必要字段。Hook 端只读，监听更新并切换不可变快照，校验格式、数量、包名、身份和版本。更新失败明确报错，不能把未提交的界面值当成已保存。服务断开、数据损坏、失配时禁止新增扩展录音。
- [Android 包可见性](https://developer.android.com/training/package-visibility/declaring) 会限制枚举。为搜索无桌面入口的第三方应用，拟仅声明必要的 `QUERY_ALL_PACKAGES`，在本机验证可见范围和可替代性，若范围更小的声明能完整满足需求则收窄。只在本地处理清单，不申请录音、通知、悬浮窗、存储、联网、写系统设置或 root 权限。不注册常驻服务。

### 小米音频组件

- 在原生配置初始化后、列表刷新前合并候选。以本轮原生结果为准，校验 `sPakages`、`sTitleName`、`sTitleName_en`、`KAY_VOIP_APPS` 对齐，同时保持 `sVoipPkgList` 和 `sAvtivityList` 一致。字段拼写来自实际 DEX。先构造完整副本，去重并校验后再替换。重复初始化、云配置更新、删除和页面重入不得残留旧项。失败恢复原值。
- 保留原生安装检查、禁用列表、协议、总开关及各应用开关。原生 `data` 偏好按包名记录字符串值。为模块条目独立记录本次添加标识，复用旧包名时先让旧的开启状态失效，仅当前一轮原生显式开启后允许启动。不得改写原生已有应用、总开关或授权值。
- 在音频组件接收扩展事件时再次核实本轮条目、启用状态、身份和禁用规则，阻止过期新增事件触发或打断其他会话。被忽略的开始事件不能让对应停止事件终止另一应用。保留属于已接受会话的结束处理。原生事件原样交给宿主。初次推广提醒及其他 AI 操作入口有独立名单，首版不扩大到未启用的应用，不注入助手、Lark 或飞书。

### 系统框架

- 只在 `system_server` 的小米 VoIP 事件调用路径中补充候选资格。优先在 `broadcastRecorderState(int, AudioRecordingConfiguration)` 的同步调用内限定 `supportVoipMode(String)` 的影响范围，退出时清理调用上下文。仅在原生普通名单未命中、显式选择、包名和用户身份匹配、音源为 7、非企业接管且状态已知时扩展。无法可靠区分策略拒绝与名单缺失时保持原判。其他调用点不变，原生已支持应用不变。
- 系统线程不读磁盘、不做网络或阻塞式跨进程查询，不扫描 DEX，不全局改写静态表，不构造或重放广播。保留原生发送路径、接收权限和所有参数。只为已通过的扩展事件按用户、包和音频会话维护有界的结束配对信息，处理重复、乱序、删除和异常退出。系统进程触发条件与音频组件原生开关职责分离。
- 先按系统版本和组件版本选择已知适配，再核验类、方法签名、字段类型与必要特征。未识别或多重匹配时关闭受影响的扩展并说明原因。若方法内联等导致回调不生效，需运行证据后再评估更窄的处理方式，不能全局反优化。
- Hook 异常与原生调用异常分开处理。原生调用最多一次，模块错误恢复原有行为。日志仅记版本、阶段、错误类别和必要的匿名诊断，重复错误限频并停用失效扩展。禁止输出录音、转写、联系人、文件名、会议标识和完整应用清单。模块停用并按框架要求重启后恢复原始路径，无需还原系统配置文件。

## 验收与交付

| 验收项 | 通过标准 |
| --- | --- |
| 构建与静态检查 | 干净环境可按 README 构建，记录 JDK、SDK、Gradle、依赖版本和构建命令。检查签名、应用 ID、现代 API 入口、作用域、权限和 APK 摘要 |
| 自动化回归 | 覆盖去重、键冲突、配置损坏和重复刷新、添加删除与重新安装、厂商接管前后的开关值、禁用列表、身份及版本失配、企业策略、无已知会议页面、错误音源、并发和会话结束。验证异常不重复调用宿主 |
| 设备基线 | 在模块未介入时，用获同意的专用测试通话确认飞书实际支持哪些行为，同样检查 Lark 原始状态。记录版本、场景、音频路由、原生设置与所用提示模式。没有对照证据不得声称完全等同 |
| 管理与原生列表 | 搜索添加 Lark，原生页面只出现一次且默认关闭。原有条目和选中状态不变。开关、移除、重加、进程重启和设备重启后的配置符合预期 |
| 实际录音 | 以同场景飞书为对照，测试 Lark 会议与通话，区分自动和提示后手动启动。检查真实音源、原生提示、开始、停止、保存、回放。双方轮流说不同的测试短句，优先用耳机排除扬声器串音。静音、单侧录音或仅创建文件均不得算双向成功 |
| AI 与回归 | 在相同宿主条件下逐项检查转写能否识别双方测试内容、纪要是否反映约定要点。原生飞书及普通录音仍正常。关闭、未选、禁用、移除中、无授权时无多余录音。检查异常、崩溃、系统服务重启和回退 |

只用专门安排且参与者同意的测试会话，不联系真实联系人、不读取既有录音。缺少测试对端、音源不符、原生 AI 服务不可用或实机环境不具备时，分别标为待实测、已观察到的限制或失败。不得用模拟事件、模拟音频、单元测试或静态分析代替实机验收。涉及设备重启、影响正在进行的通话或其他不可逆操作时先明确影响和执行窗口。

最终交付开源源码、许可证与依赖说明、构建配置、可安装的已签名 APK 及校验值、中文 README 和兼容性记录。文档区分已验证、未验证和客观限制，包含启用、停用、恢复及排错步骤。原机样本与私人数据不进仓库。当前阶段只完成需求澄清与前期调查，设计批准后再制定实现计划。
