# 从源码构建

## 环境

在 Linux 上使用包含完整历史的 Git 克隆、JDK 17、Android SDK Platform 37.0 和 Build Tools 36.0.0。设置 `JAVA_HOME`、`ANDROID_HOME` 并将 JDK 的 `bin` 加入 `PATH`。源码 ZIP 和浅克隆缺少计算版本码所需的历史。Gradle Wrapper 固定为 9.4.1，Android Gradle Plugin 和库版本见[版本目录](../gradle/libs.versions.toml)。

校验脚本使用 Bash、Python 3、awk 和 GNU coreutils。模拟发布另需 `jq` 和系统 Python 3 的 PyYAML。

## 构建与验证

在项目根目录执行。每次提交后重新构建，再用与当前提交和渠道一致的 APK 做检查。

```sh
./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash scripts/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
bash scripts/test-apk.sh
bash scripts/test-release.sh
```

Debug APK 在 `app/build/outputs/apk/debug/app-debug.apk`。构建 Android 测试包后还需在已授权的隔离模拟器上执行，命令和报告路径见[验证与交付](../AGENTS.md#验证与交付)。

Release 保留 R8 和资源压缩，输出 `app/build/outputs/apk/release/app-release-unsigned.apk`。构建不读取发布密钥。APK 检查覆盖包名、版本、权限、模块入口与作用域、LSPosed 简介、私有状态组件和签名等。隔离测试使用一次性证书和模拟的 GitHub CLI，不会发布版本。测试产物不可分发给用户安装。

## 版本与渠道

基础版本 `X.Y.Z` 取自 [gradle.properties](../gradle.properties) 的 `VERSION_NAME`，`N` 为 `git rev-list --first-parent --count HEAD` 的结果。默认构建测试版，版本码 `2N`，版本名 `X.Y.Z-test.<2N>`。同一提交的正式版版本码为 `2N+1`，版本名 `X.Y.Z`。

以下命令构建并检查正式版。**切换渠道会覆盖前一个未签名 Release 文件。** 切回测试版时，重新运行上方默认构建和检查命令。

```sh
./gradlew :app:assembleRelease -PreleaseChannel=stable
bash scripts/test-apk.sh stable
bash scripts/test-release.sh stable
```

长期签名、发布规则和失败恢复见[维护者说明](releasing.md)。
