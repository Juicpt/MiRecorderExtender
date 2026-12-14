# MiRecorderExtender

为小米录音机的 AI 录音纪要添加更多可选应用。

请在手机主用户下使用。需要已适配的 HyperOS、小米原生「AI 录音纪要」和支持现代 Xposed API 102、系统框架及远程配置的 LSPosed。先核对[支持的机型和系统版本](docs/compatibility.md#原机基线)。

## 下载与升级

发布后到本项目的 GitHub **Releases** 下载 APK 和同名校验文件。正式版看 **Latest**，测试版标有 **Pre-release**。请[校验安装包](docs/usage.md#校验安装包)后安装。两种版本可互相覆盖升级，须同签名、版本码更高且基础版本不降低。

## 开始使用

1. 在 LSPosed 启用 MiRecorderExtender，只勾选「系统框架」和「应用通话录音」。结束通话和录音后按提示重启。
2. 打开模块，点「添加应用」，搜索应用名称或包名，核对后确认添加。
3. 点「打开 AI 录音纪要」，按小米提示完成授权，检查总开关，再开启刚添加的应用。**新应用默认关闭。**

录音前请取得所有参与者同意。开启后，语音聊天也可能触发录音。是否自动录音取决于录音机设置。

## 常见问题

- **暂未确认生效？** 点「检查详情」，按提示处理后点「重新检查」。
- **扩展已就绪，为什么没录音？** 就绪只说明至少一个应用通过检查。请核对目标应用的原生开关、录音模式和[已知限制](docs/compatibility.md#已知限制与回归范围)。

[使用与排错](docs/usage.md) · [兼容性与实测](docs/compatibility.md) · [从源码构建](docs/building.md) · [发布与恢复](docs/releasing.md)

Copyright 2026 Juicpt · [Apache-2.0](LICENSE) · [第三方依赖说明](THIRD_PARTY_NOTICES.md)
