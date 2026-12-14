# 第三方依赖说明

MiRecorderExtender 的原始代码由 Juicpt 提供，使用 [Apache License 2.0](LICENSE)。以下项目归各自作者和贡献者所有。版本以 [Gradle 版本目录](gradle/libs.versions.toml) 和实际解析结果为准。

## 应用与运行时

| 项目 | 用途和归属 | 许可证 |
| --- | --- | --- |
| [libxposed API](https://github.com/libxposed/api)、[Service](https://github.com/libxposed/service) | libxposed 贡献者。API 仅编译时引用，由框架提供。Service 和传递依赖 Interface 用于模块连接及远程配置 | Apache-2.0 |
| [AndroidX / Jetpack](https://android.googlesource.com/platform/frameworks/support/) | Android Open Source Project 贡献者。包括 Compose、Material 3、Activity、Lifecycle、Core、Startup、Emoji2、Graphics Path 和 ProfileInstaller 等。Compose BOM 用于版本约束 | Apache-2.0 |
| [Kotlin](https://github.com/JetBrains/kotlin)、[kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) | JetBrains 和项目贡献者。标准库、协程、JSON 序列化及配套编译插件 | Apache-2.0 |
| [JetBrains Annotations](https://github.com/JetBrains/java-annotations)、[JSpecify](https://github.com/jspecify/jspecify)、[Guava ListenableFuture](https://github.com/google/guava) | JetBrains、JSpecify 和 Google Guava 贡献者。运行时依赖树中解析到的注解与异步接口，未使用内容可能被 R8 移除 | Apache-2.0 |

## 构建与测试

- [Gradle 与 Wrapper](https://github.com/gradle/gradle)、[Android Gradle Plugin](https://android.googlesource.com/platform/tools/base/) 和 [R8](https://r8.googlesource.com/r8/) 由各上游项目维护，采用 Apache-2.0。Android SDK 和 JDK 由构建者另行安装。
- [JUnit 4](https://github.com/junit-team/junit4) 采用 [EPL-1.0](https://github.com/junit-team/junit4/blob/main/LICENSE-junit.txt)。[AndroidX Test](https://github.com/android/android-test) 与 Compose UI 测试库采用 Apache-2.0。测试工具与 Debug 测试清单不用于分发的 Release APK。

使用下列命令复核实际解析的直接和传递依赖。APK 中保留的上游许可文件位于 `META-INF/androidx/`。

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :app:dependencies --configuration debugAndroidTestRuntimeClasspath
```

小米系统组件、LSPosed 框架、飞书和 Lark 仅作为运行环境、适配目标或对照应用，不随项目分发。相关产品名称和商标归各自权利人所有。
