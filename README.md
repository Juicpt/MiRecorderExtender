# MiRecorderExtender

为小米原生「AI 录音纪要」补充第三方应用选项。你在模块里选择候选，再到录音机中单独开启。录音提示、自动模式、授权、保存、转写和纪要都沿用小米原生流程。

**使用前请先看[兼容性记录](docs/compatibility.md)。** 当前以同机飞书对照 Lark。阶段样本已在目标手机确认两个宿主加载并完成就绪核验。新版撤销通知和会话恢复仍待原机复核。真实通话触发、双方声音、保存、转写和纪要仍待实测。请先取得所有参与者同意，再使用录音功能。

## 下载与升级

发布后，从项目 GitHub 仓库的 **Releases** 进入。正式版在 **Latest** 或 `vX.Y.Z` 下。测试版在完整列表中标为 **Pre-release**，标签为 `test-版本码-短提交号`。从同一版本的 **Assets** 下载 `MiRecorderExtender-*.apk` 和同名 `.apk.sha256`，按下文校验。若尚无发布记录，请勿使用 Actions 中间产物。

两种渠道都用同一应用 ID 和长期签名。**只覆盖安装版本码更高、基础版本不低于当前版本的包**，即使从测试版切到正式版也一样。若最新测试版的版本码高于 Latest，请等待更新的正式版。签名冲突或降级被拒时保留现有安装和数据，不要卸载重装或强制降级。更新后按框架要求重启并复核两处作用域与原生开关。

## 安装与启用

1. 检查手机主用户是否已有小米「AI 录音纪要」，以及能访问系统框架、支持现代 Xposed API 102 和远程配置的 LSPosed。管理页最低要求 Android 13，系统事件适配仅限[已核实的系统构建](docs/compatibility.md#原机基线)。
2. 只安装来自可信渠道、已用项目长期证书签名的 Release APK。核对发布时提供的文件 SHA-256 和下方证书指纹。测试版与正式版共用包名和证书，升级时选版本码更高的包。若签名冲突或版本倒退，请停止安装，保留已有数据。
3. 在 LSPosed 启用 MiRecorderExtender，只勾选「系统框架」(`system`) 和「应用通话录音」(`com.miui.audiomonitor`)。无需勾选录音机、飞书、Lark 或其他候选。结束通话和录音、保存手头工作，再按框架提示重启。
4. 打开 MiRecorderExtender，确认显示「LSPosed 已连接」和两个「已授权」。点「添加应用」，按名称或包名搜索，核对包名后确认。Lark 国际版为 `com.larksuite.suite`，飞书为 `com.ss.android.lark`。新增候选默认关闭。
5. 重新打开录音机设置中的「AI 录音纪要」，检查目标应用只出现一次。按原生提示确认协议、总开关和应用开关，自行选择自动或手动模式。**开启后，使用通话音源的语音聊天等场景也可能触发录音。是否自动开始取决于原生设置。**

模块只处理主用户已安装且启用的第三方应用，最多保存 128 项。厂商已支持的应用保留原生开关。如果系统本身会发送通话事件，但音频组件没有列出该应用，当前版本无法核实事件来自哪个用户，因此暂不补充该条目。若页面提示原生名单待核实，音频组件还会在合并时去重。没有核实会议页面的应用仍可添加，是否触发取决于实际音源和原生规则。

## 停用、恢复与排错

- **要立即停用某个应用**，先在原生页面关闭该应用。正在进行的录音请用原生控件结束并确认保存。模块里的「移除」只删除候选，保留已有录音、转写和纪要。移除重加或重新安装目标应用后，应重新确认原生开关。
- **显示「已保存，生效待确认」**，说明配置写入成功。宿主可能尚未刷新，旧配置在此期间仍可能有效。请重新进入原生页面核对列表和开关。连接和授权状态也不能证明一次通话已经被处理。
- **无法添加或保存**，检查主用户、作用域和框架连接。配置写入失败时保留上次确认值，重新连接 LSPosed 后再核对。若安装身份变化，移除旧候选后重新添加。同名应用请以包名为准。
- **列表或提示缺失**，检查小米录音机和「应用通话录音」是否启用、相关接口是否仍可用。系统升级、企业策略、厂商禁用、权限、实际音源和 AI 服务都可能影响结果。可重新打开页面检查，切勿强改系统设置或伪造事件。见[运行阶段与限制](docs/compatibility.md#如何判断生效)。
- **彻底停用或更新后异常**，待通话和录音结束，在 LSPosed 停用模块并按框架要求重启，复核原生列表及普通录音。需要恢复时重新启用两个作用域、重启并检查原生开关。无需清除录音机数据。反馈问题时仅提供版本、复现步骤和脱敏阶段日志。

## 校验安装包

应用 ID 为 `im.ixz.mirecorderextender`。项目长期签名证书的 SHA-256 为

```text
9f1b8381633aa3f45cf78fa4409211ae87c5cc3826b15e27ff4e818c707413d4
```

将下载的两个文件保留原名，放在单独目录，运行以下命令。确认文件校验结果为 `OK`，再用 Android Build Tools 的 [apksigner](https://developer.android.com/tools/apksigner) 确认签名有效、只有一个签名证书且 SHA-256 与上方指纹相同。检查 `aapt` 首行的包名、版本码和版本名。

```sh
sha256sum -c MiRecorderExtender-*.apk.sha256
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs MiRecorderExtender-*.apk
"$ANDROID_HOME/build-tools/36.0.0/aapt" dump badging MiRecorderExtender-*.apk | head -1
```

在项目根目录还可运行 `bash scripts/check-apk.sh <APK路径>`。默认允许检查本地 Debug，**不可将 Debug、未签名包或临时签名包用于用户安装**。核对发布产物时，使用发布记录中的实际版本名和版本码设置 `EXPECTED_VERSION_NAME`、`EXPECTED_VERSION_CODE`，并设置 `REQUIRE_RELEASE=1`，脚本会拒绝可调试包和版本不符的包。Release 验签始终核对[仓库固定的公开指纹](scripts/release-cert.sha256)，无需提供密钥或设置指纹变量。

## 从源码构建

在 Linux 使用完整 Git 克隆、JDK 17、Android SDK Platform 37.0、Build Tools 36.0.0。设置 `JAVA_HOME`、`ANDROID_HOME` 并将 JDK 的 `bin` 加入 `PATH`。脚本使用 Bash、Python 3、awk 和 GNU coreutils。Gradle Wrapper 固定为 9.4.1，Android Gradle Plugin 和库版本见[版本目录](gradle/libs.versions.toml)。

```sh
./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash scripts/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
bash scripts/test-apk.sh
```

待签名 Release 位于 `app/build/outputs/apk/release/app-release-unsigned.apk`。使用 R8 和资源压缩，构建时不读发布密钥。设 `N` 为 `git rev-list --first-parent --count HEAD` 的结果，基础版本 `X.Y.Z` 取自 [gradle.properties](gradle.properties)。默认构建测试版，版本码为 `2N`、版本名为 `X.Y.Z-test.<2N>`。同提交运行 `./gradlew :app:assembleRelease -PreleaseChannel=stable` 会生成版本码 `2N+1`、版本名 `X.Y.Z` 的正式版构建，覆盖前一个未签名文件。用 `bash scripts/test-apk.sh stable` 进行正式版隔离验证。

隔离测试自行生成一次性证书并清理。长期签名仅由维护者在受控环境中完成，参见[发版与恢复说明](docs/releasing.md)。本地构建或通过检查不会发布版本。

## 隐私与许可

为了按名称或包名搜索未知且无桌面入口的应用，管理页需要 `QUERY_ALL_PACKAGES`，应用目录仅在本机处理。另有 AndroidX 自动添加的本包签名级动态接收器权限。模块通过 LSPosed 保存候选包名、安装身份和本轮添加标识，音频组件另行维护本轮开关确认记录。两端就绪核验不传递应用清单。除配置摘要、必要的版本和应答信息外，请求携带仅用于撤销本次凭据的回调，回包携带用于监听对端存活的 Binder 引用。会话冲突时，两个宿主会在本机后台查询活动录音配置，只比对已跟踪的会话号，不保存或传递其他应用的信息。

模块不申请麦克风、联网、存储、通知或 root 权限，不注册常驻服务，不读取已有录音，不直接调用云服务。小米原生录音和 AI 服务仍按各自的授权及隐私设置处理数据。

Copyright 2026 Juicpt · [Apache-2.0](LICENSE) · [第三方依赖说明](THIRD_PARTY_NOTICES.md)
