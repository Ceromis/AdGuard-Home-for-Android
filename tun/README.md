# Mihomo 代理插件

适用于 Ceromis AdGuard Home for Android，ARM64，主模块版本码 1210009、管理器版本码 71 起。仅使用 DNS 去广告时无需安装。

进入「设置 → 插件市场」，安装或更新 Mihomo。主模块 1210020、管理器 81 起通过 [签名清单](manifest.json) 检查更新。旧版仍需使用对应的 1.0.0 安装包。

首次请联网打开市场。清单验证通过后也可从本地选择对应版本 ZIP。请勿通过 Magisk 或 KernelSU 直接安装插件。

更新保留订阅和设置，运行中的代理会短暂中断。卸载会停止代理并删除插件专用数据。

## 版本与校验

当前 1.0.0 包含 [Mihomo v1.19.35](https://github.com/MetaCubeX/mihomo/tree/v1.19.35)，分流方案参考 Surfing。源码出处与许可说明随包提供。请参阅[发布步骤](../README.md#发布代理插件)。
