# MiRecorderExtender 开发约定

MiRecorderExtender 由 Juicpt 维护。应用 ID 为 `im.ixz.mirecorderextender`。目标是在保留 HyperOS 原生授权、通知和录音流程的前提下，扩展「AI 录音纪要」可选应用。优先用 Lark 对照同机飞书验收。

## 开始工作

- 先读当前任务和[首版设计](docs/superpowers/specs/2026-12-14-mirecorderextender-design.md)，检查 `git status --short --branch`。保留已有改动，分阶段验证，只提交本阶段涉及的路径。未经要求不推送。
- 对不熟悉且尚未定位的实现，先运行 `jbcontext search "描述一个具体行为"`。一次只问一个问题，命中后直接阅读文件。未命中时用项目相对路径 `jbcontext search -p <目录> "更具体的问题"` 或改写查询再查一次。只有两次都未定位或需要跨多个未知区域时，才交给只读 `context_explorer`。已知文件直接阅读。
- 设计、计划、说明和审阅材料使用简体中文，保留真实包名、代码标识和命令。用户要求按阶段推进时，设计审批通过后再制定实施计划并开始开发。

## 代码边界

- 模块管理页采用 Kotlin 和 Jetpack Compose。原生页面沿用小米的控件。新增候选默认关闭，用户在原生列表主动开启。不得把添加候选当作授权。
- 管理页只负责配置与状态。共享规则不引用厂商类。录音机检查、音频组件适配、系统框架适配分别维护。系统线程不做磁盘、网络、阻塞式跨进程查询或 DEX 扫描，不初始化 Compose。
- 应用源码在 `app/src/main`，纯规则在 `app/src/main/kotlin/im/ixz/mirecorderextender/core`。`compat/recorder` 通过 `PackageManager` 读取录音机和音频组件的安装声明。结构检查通过表示可以尝试，AI 能力以宿主观测为准。
- `config/XposedConnection.kt` 负责模块端绑定和后台串行提交。只写 `selection` 组的 `snapshot`，提交失败后保留确认值，等待新绑定。作用域和写入结果均不能证明 Hook 生效。两个宿主分别持有 `config/SelectionStore.kt` 中的 `SelectionReader`，初始化调用 `refresh()`，事件路径只读 `current()`。后台用 `installedIdentity` 核对本次安装，原生开关的本轮标识只由音频组件维护。读取异常时立即暂停，后台有界重读。损坏时仅在内部保留最高修订号，禁止将其当成确认移除。包替换时缺少可用行也要保留同一轮开关，待安装身份重新核实后再准入。
- `ui/AppCatalog.kt` 在后台按主用户安装身份核对候选，管理页使用 `QUERY_ALL_PACKAGES` 才能按名称或包名搜索未知且无桌面入口的应用。清单仅在本地处理，图标按需异步加载，安装身份或更新时间变化时废弃旧图标。原生配置只读，部分行缺字段时保留已知原生项，完整名单由音频组件核实。确认添加前再核对身份及原生名单，界面只显示连接层确认的快照。
- `ui/MainActivity.kt` 用 `AppsViewModel.resume()/pause()` 管理前台检查和包变更监听。重查、绑定代次、确认配置或相关安装变化均撤销旧结果。包变更命中候选包名或 UID 时，取消在途检查并重查。诊断等待连接、目录和双端回报共用 3 秒单调时限。超时后本轮目录仍可更新浏览列表，不再参与诊断。刷新中旧列表只允许搜索和移除。`ui/HealthCheck.kt` 先核对本机条件，再按完整配置顺序求本机和双端候选的交集。`getRunningTargets()` 只辅助识别旧进程。成功超过 60 秒降为历史，不轮询。用 `CheckRefreshTest` 核对取消、超时、重绑、重装和过期。
- `ui/AppsScreen.kt` 由 `HealthCard` 默认折叠展示本轮结论，异常直接给出处理办法，展开后显示四项和时间。保存期间禁用重新检查。仅确认保存后短暂显示成功，延时收起不得清除新的失败。打开「AI 录音纪要」前通过 `RecorderProbe.settingsIntent` 直接核对进程所属用户、当前显式组件、启用、导出与访问权限，失败提示从录音机设置进入。用 `AppsScreenTest` 和 `RecorderEntryTest` 核对界面与入口，模拟器合成结果不证明原机跳转和就绪。
- `hook/ModuleEntry.kt` 分发宿主回调，`HookGroup.kt` 在整组安装完成后启用。现代模块声明在 `app/src/main/resources/META-INF/xposed`。检查 APK 中的入口类、API 102 和静态作用域 `system`、`com.miui.audiomonitor`。不得给系统进程引入界面或管理端依赖。
- `compat/audiomonitor/voip_v1` 以宿主重新生成的数组区分原生名单和上轮合并结果。只在原生设置页确认开关后保存本轮标识，保留厂商接管的开关。接收器转交服务前用 `core/SessionGate.kt` 按原始会话配对。按实际透传顺序记录开始请求，最多保留 128 条。顺序失配或队列溢出时保留已有停止配对，暂停新增扩展直至服务重建，继续观察原生接管。溢出后仍按序核对已记录的请求，直到队首失配或记录耗尽。若命令无法配对，只有本轮服务实际准入且命令返回后活动包吻合时，才按原生优先撤销旧停止权。不得改动原生参数或授权结果。
- 主用户解锁后，音频组件在受保护的握手确认、后台安装复核返回主线程时检查当前 `Verified` 引用和有效安装行。若原生名单尚未初始化且无初始化在途，每个进程最多主动调用一次 `ensureVendor`。锁内只读内存，锁外调用宿主。调用后须仍有本轮凭据且已发布同一 `Verified` 才能记录成功。失败不主动重试，保留真实开始事件按需初始化和原生页面刷新。首页检查只读。
- `MonitorListPublication.invokeAutomatic` 仅替换本次调用同步进入的首个初始化回调。自动合并失败时名单保持未知，禁止沿用旧行，不撤销握手或安排重验。仅当配置快照和自动初始化遗留的包名数组引用均未变时，后续安装复核与开始事件才将残缺名单视为未知。原生嵌套、并发刷新和独立失效仍走原有撤销流程。若宿主数组随后修复但未再次初始化，可由已选应用的真实开始事件按需合并一次。
- 音频组件后台仅在本轮有可用候选且能力缓存为空时复用原生只读检查。按宿主实际能力读取 AI 或普通隐私协议，分支不明确时暂停新增。管理页不得代查受限接口。
- `hook/Readiness.kt` 定义两端共享的受保护请求和回包。仅在后台校验 Provider、模块构建、协议及配置摘要。请求必须带专用非空 `type`，禁止传入原生控制类型。音频端只响应主用户的系统调用。脱敏日志分别记录挂接组启用和返回就绪凭据，仍需单独核对框架端接受回包及真实事件。
- `status/HostEvidence.kt` 按完整配置顺序标记最多 128 个已核实候选，必须匹配安装身份与本轮标识。后台诊断采样 `MonitorConnection.peek()` 和 `MonitorSelection.peek(settings)` 后，只读对应宿主的暂停标记。框架资格查询不完整或累计三次异常、音频服务队列失配或溢出、原生配对或历史溢出时，回报 `NOT_READY` 和空掩码。服务重建仅恢复队列暂停。不得触发重验、初始化名单或改变准入。音频端在原生初始化进入、退出及主线程更新名单前作废旧结果，初始化抛错时保持未知。仅本轮合并成功且无初始化在途时可发布排除系统和厂商条目的不可变掩码。名单未知与已知无可扩展应用分开处理。
- `status/StatusClient.kt` 每次只保留一个前台请求，使用 128 位随机值和 3 秒单调时限。取消或替换后立即拒收旧回报。两个挂接组启用后，由 `HostObserver` 在独立后台队列注册和回报，使用固定私有组件，禁止根据通知更改目标。检查协议 1 与就绪协议 2 独立。`StatusProvider` 不导出、不授权 URI，先核对系统 UID 和实际调用包，再校验角色、完整配置和位集。不得记录载荷。用 `StatusProviderTest` 检查本地通知、拒收、超时和取消，原机双端注册与真实回传仍需单独验证。
- `compat/framework/FrameworkAdapter.kt` 仅在已核实的设备、系统增量版本和 SDK 上绑定。后台核对用户解锁、安装身份、唯一 UID 归属与 Provider，按完整快照握手。`MonitorConnection.kt` 在配置或相关包变更、Binder 死亡时立即撤销旧结果，只做有界重试。系统普通表命中时原生广播缺少客户端 UID，音频组件不为这类包新增条目或补充授权。厂商已支持的条目仍按原生处理。
- 就绪协议 2 的受保护请求附带平台 `ResultReceiver`，通过验证才保留。接收端撤销时先在本地拒绝新会话，再异步发送无载荷通知。通知只撤销本次凭据，重试沿用 Binder 死亡的有界退避。为防通知丢失，核验满 10 秒后由候选事件触发一次后台重验，不轮询或重放。后台核对安装身份和 UID 后，在访问 Provider 前立即将旧凭据收窄到两次核验的交集。新合格的应用须等回包和 Binder 校验通过才能准入。交接前任一方撤销、失联或重验失败都要立即停止新增，交接后忽略旧回调。使用 `ReadinessParcelTest` 复核平台类型和参数边界。
- `compat/framework/hyperos4` 只在原生广播方法的同步调用中处理两次同包查询。普通表未命中、非企业、非 K 歌且来源为 7 时才核实客户端与会话。第二次资格查询沿用本次决定，退出时恢复嵌套上下文。删除或失联后只保留已准入会话的结束配对。两次查询不完整时暂停新扩展，不反优化。分别核对挂接、通过回包、首次实际补齐资格的限频日志，真实收发及录音另行取证。
- 缺失停止时，只有新的合格请求与在途配对冲突才异步调用 `hook/RecordingActivity.kt`。两个 UID 1000 宿主只比较已跟踪的会话号，禁止在系统录音锁内同步查询。仅在确认原会话已不活跃且配对未变时释放，接收侧还须无在途命令且服务空闲。结果未知时保留原停止权，禁止按超时清理或补发请求。
- 接收侧单独保留已核实结束的原生配对，按用户、包名、会话号和音源匹配。仅在扩展持有停止权时隔离匹配的迟到或重复停止。相同配对的新原生开始和正常停止优先，保留旧记录防止再次迟到。扩展不得复用有歧义的配对，拒绝的开始仍按扩展配对处理。最多保留 128 条不同历史记录。活动原生配对或历史记录溢出时，本进程暂停新增扩展。活动配对满载后仅为上述历史记录额外标记复用，禁止淘汰旧记录继续准入。
- 首次补充资格前，保存 Binder 原始调用身份后立即恢复，期间禁止业务或跨进程操作。宿主方法退出时再次恢复原值，覆盖第二次查询缺失及抛错。第二次查询后允许本会话停止重入，外层迟到返回不得操作新会话。包变更按包名和 UID 撤销就绪，反复死亡的 Binder 不得无限重连。
- 隐藏的客户端包名和 UID getter 在 `app/src/main/java/im/ixz/mirecorderextender/compat/framework/hyperos4/ClientGetters.java` 绑定。调整编译工具后，用 `dexdump -d` 复核 `invoke-polymorphic` 的参数为单个对象、返回类型分别为字符串与基本类型整数，并运行合成接口测试。
- 复用平台能力和稳定、持续维护的开源库。引入前核查上游正式发布、维护记录、许可证、体积、传递依赖和权限。集中固定版本，优先复用已有依赖。不要自行维护已有成熟实现的副本。
- 不绕过授权、企业策略、厂商禁用规则、音源限制或录音提示。不伪造系统事件，不写全局配置，不引入常驻服务。错误时保持原生行为，避免重复调用和影响已开始会话的停止与保存。

## 新增版本适配

1. **定位变化。** 从获授权的原机或样本核实包名、版本、摘要及相关方法或组件。分清录音机、音频组件、系统框架和云配置各自的作用。未找到依据时注明未知。
2. **先补回归。** 为变化的组件补最小化、脱敏的样例。录音机版本不得作为准入条件。必须覆盖未知版本但接口有效、相同版本但接口失效两种情况。
3. **保留历史。** 接口相同就复用现有适配，接口变化则按组件新增独立实现、注册项与测试。保留历史逻辑和样例。匹配为零或不唯一时暂停相关扩展，不猜最新实现。系统事件路径还要核对状态映射、权限和企业分支。
4. **验证升级与回退。** 运行新旧样例，检查独立升级、降级、混合版本、配置失效、原生接管、移除重加、会话结束及单侧失效。记录静态、自动化和实机证据各自覆盖的范围。

## 验证与交付

文档阶段使用以下命令检查待提交内容，提交前核对暂存路径。

```sh
git status --short --branch --untracked-files=all
git diff --cached --check
git diff --cached --stat
```

构建需要完整 Git 历史、JDK 17、Android SDK Platform 37.0 和 Build Tools 36.0.0，并设置 `JAVA_HOME` 与 `ANDROID_HOME`。将 JDK 的 `bin` 加入 `PATH`，校验脚本使用 Linux、Bash、Python 3、awk 和 GNU coreutils。已使用 Corretto 17.0.21.1、AGP 9.2.1 和 Gradle Wrapper 9.4.1 运行以下命令。依赖版本集中在 `gradle/libs.versions.toml`，Wrapper 会校验 Gradle 发行包的 SHA-256。

```sh
./gradlew :app:tasks
./gradlew :app:testDebugUnitTest --tests '*RecorderProbeTest'
./gradlew :app:testDebugUnitTest --tests '*SelectionStoreTest'
./gradlew :app:testDebugUnitTest --tests '*AppCatalogTest' --tests '*HealthCheckTest' :app:assembleDebugAndroidTest
./gradlew :app:testDebugUnitTest --tests '*Monitor*Test' --tests '*SessionGateTest'
./gradlew :app:testDebugUnitTest --tests '*AutoPreparationTest'
./gradlew :app:testDebugUnitTest --tests '*HostEvidenceTest' --tests '*MonitorConnectionTest' --tests '*MonitorGenerationTest'
./gradlew :app:testDebugUnitTest --tests '*StatusRoundTest' :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew :app:testDebugUnitTest --tests '*FrameworkAdapterTest' --tests '*EventPolicyTest' --tests '*MonitorConnectionTest' --tests '*SelectionStoreTest'
./gradlew :app:test :app:assembleDebug :app:lintDebug
./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash scripts/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
bash scripts/test-apk.sh
bash scripts/test-release.sh
./gradlew :app:assembleRelease -PreleaseChannel=stable
bash scripts/test-apk.sh stable
bash scripts/test-release.sh stable
for script in scripts/*.sh; do bash -n "$script" || exit 1; done
actionlint .github/workflows/android.yml
unzip -p app/build/outputs/apk/debug/app-debug.apk 'META-INF/xposed/*'
"$ANDROID_HOME/build-tools/36.0.0/aapt" dump badging app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/aapt" dump permissions app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/debug/app-debug.apk
```

本地 Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。单元测试报告为 `app/build/reports/tests/testDebugUnitTest/index.html`，Lint 报告为 `app/build/reports/lint-results-debug.html`。

Release 共用 `app/build/outputs/apk/release/app-release-unsigned.apk`，切换渠道后会覆盖。基础版本从 `gradle.properties` 的 `VERSION_NAME` 读取，以当前提交第一父链计数计算版本码，详见[构建说明](docs/building.md#版本与渠道)。保留 R8 与资源压缩，调整 `app/proguard-rules.pro` 后复核现代模块公开无参入口、三个回调、Provider、序列化与 `ClientGetters` 的 DEX 签名。两渠道都要用已签名 Release 核对最终包。隔离测试仅在临时目录创建一次性证书，不需要传入发布密钥。

`scripts/check-apk.sh` 从二进制清单的 application 读取 `android:description`，按资源 ID 检查 `string/module_description` 与简介正文。按独立节点核对 `StatusProvider` 的类名、authority、未导出、禁止 URI 授权及实际 DEX 类，避免混用 AndroidX 或 libxposed 的属性。用 `scripts/test-apk.sh` 变造包回归，借助 `aapt2 dump xmlstrings` 按节点名和组件名定位属性。原机另验 LSPosed 模块列表简介、首页两端回报、重新检查、原生跳转和已有开关保持。

维护者使用同一套签名和校验脚本。先独立确认发布目标、历史版本与升级条件，设置 `EXPECTED_VERSION_NAME`、`EXPECTED_VERSION_CODE`、`REQUIRE_RELEASE=1` 和仓库外未占用的输出路径 `OUTPUT_APK`。两个脚本都从同目录的 [release-cert.sha256](scripts/release-cert.sha256) 读取固定指纹。受保护环境的 `RELEASE_CERT_SHA256` 在签名时必填，验签时可选，若提供则必须与固定值一致。仅在签名步骤从受控环境注入 `ANDROID_KEYSTORE_BASE64`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`，禁止写入项目、终端历史或日志。签名前检查对齐、包内容和证书，签名后重验并输出摘要。单独使用 `--unsigned` 的预检没有签名保证。

```sh
bash scripts/sign-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk "$OUTPUT_APK"
bash scripts/check-apk.sh "$OUTPUT_APK"
```

CI 签名与验签步骤均需从同一受信任提交检出两个脚本和固定指纹文件。在临时目录运行隔离测试时，仅给脚本副本配套一次性证书指纹，并核对仓库脚本拒绝同一密钥和指纹组合。不要修改仓库指纹来测试。

发版工作流、权限和恢复步骤见[维护者说明](docs/releasing.md)。`scripts/test-release.sh` 另需 `jq`、系统 Python 3 的 PyYAML、完整历史及与当前 HEAD 和所选渠道一致的本地 APK，使用隔离的 Git 仓库和模拟 `gh`。它不接触远端或真实密钥。先在默认测试版执行，再构建正式版并加 `stable` 复核。改动工作流时核对所有 Action 的官方发布、完整 SHA、输入参数和权限，参照维护者说明处理旧版 actionlint 对 `queue` 的单项误报。

由 `scripts/release-channel.sh` 绑定 GitHub 事件、检出提交和 `origin/master` 第一父链。`scripts/check-release.sh` 重算版本并验签。`scripts/publish-release.sh` 在签名前只读预检，创建标签或草稿前及草稿转正前复查两个渠道的全部已发布记录。新版本码必须高于两渠道共同最高码，测试版和正式版的基础版本均不得回退，正式版还要高于上个正式版。旧测试版不得占用新标签，同标签重跑只允许已发布的相同提交及相同附件幂等跳过。不要覆盖、删除冲突记录或强制安装旧包。

设置入口和 Compose 回归用例需要 Android 13 或更新版本。将 `MIRECORDER_TEST_ADB_PORT` 和 `MIRECORDER_TEST_EMULATOR` 设为已授权的测试模拟器所用 ADB 端口和序列号。以下命令会安装本地 Debug 构建、测试 APK，并运行全部 instrumentation 用例。

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
"$ANDROID_HOME/platform-tools/adb" -P "$MIRECORDER_TEST_ADB_PORT" -s "$MIRECORDER_TEST_EMULATOR" \
  install -r app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/platform-tools/adb" -P "$MIRECORDER_TEST_ADB_PORT" -s "$MIRECORDER_TEST_EMULATOR" \
  install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$ANDROID_HOME/platform-tools/adb" -P "$MIRECORDER_TEST_ADB_PORT" -s "$MIRECORDER_TEST_EMULATOR" \
  shell am instrument -w \
  im.ixz.mirecorderextender.test/androidx.test.runner.AndroidJUnitRunner
```

- 在隔离模拟器核对未连接时的浏览、搜索与系统返回，使用合成数据检查添加和移除提示、提交失败、深浅色及大字体。还原测试前的字体和主题设置。
- 只操作用户授权的目标设备。安装、重启或改变设备状态前确认授权范围和影响。录音测试使用经同意的专用会话，不读取已有私人录音，不联系真实联系人。
- 原机验收自动准备时，首次解锁后先不打开模块或原生页面，核对双端握手与音频端自动准备日志。再打开模块记录首次检查结果，最后才进入「AI 录音纪要」复核条目及原有开关。手动进入后才就绪不能算自动准备通过。软重启、完整关机开机与真实首通分别记录。
- 分别核对列表、原生开关与提示、事件启停、双方声音、保存回放、转写和纪要。缺少证据时写明待实测、失败或已知限制。不得用静态分析、构建成功或模拟测试替代实机结论。
- 设备地址、序列号、私人应用清单、录音及转写、签名私钥、厂商 APK、框架二进制和反编译源码均不得提交。诊断日志要脱敏并限频。
- 用户测试版与正式版共用包名及长期签名证书，验证递增版本码和覆盖升级。直接推送到 `master` 或合并 PR 更新 `master` 均触发测试预发布，每次推送只发布最终提交。其他分支、PR 检查和手动构建不接触发布密钥，禁止把临时签名的 APK 当作用户安装包。
- 目录、构建命令、适配方式或验收步骤变化时，在同一批改动中更新本文件。[README](README.md) 保留快速上手和导航。[使用说明](docs/usage.md) 负责安装校验、状态含义、隐私、停用与排错，[构建说明](docs/building.md) 负责本地环境和构建，[兼容性记录](docs/compatibility.md) 负责版本与实测结果，[维护者说明](docs/releasing.md) 负责发布与恢复。设计文档保留决策及证据。修改文档后按各文件所在目录核对相对链接和标题锚点。不要在多处重复维护版本清单。
