# Mihomo 代理插件

适用于 Ceromis AdGuard Home for Android，ARM64，主模块版本码 1210009、管理器版本码 71 起。仅使用 DNS 去广告时无需安装。

在手机主用户中打开 **设置 → 插件 → 下载并安装**。安装完成后底栏出现「代理」，添加订阅、选择节点并启动即可。安装插件不需要重启，也不会自动开启代理。

如无法在线下载，先[下载 AGH-Mihomo-1.0.0-arm64.zip](https://raw.githubusercontent.com/Ceromis/AdGuard-Home-for-Android/main/tun/AGH-Mihomo-1.0.0-arm64.zip)，然后在插件页选择「从本地安装 ZIP」。请保留压缩包原样，勿用 Magisk 或 KernelSU 刷入此文件。

需要卸载时，先停止代理，再到插件页面移除。插件目录为 `/data/adb/agh/plugins/tun/`，订阅、规则和设置保留在 `/data/adb/agh/proxy/`。

## 版本与校验

插件 1.0.0 包含 [Mihomo v1.19.35](https://github.com/MetaCubeX/mihomo/tree/v1.19.35)、启动器和代理控制脚本，分流方案参考 [Surfing](https://github.com/GitMetaio/Surfing)。源码出处与许可说明随包提供。

管理器配套的主模块会在解压前核对 SHA-256。校验失败时请检查版本与下载完整性。

```text
05b83001af7d088e7fb9388c639cef9226a6bcb4c65d145b886e9b27fe2d75af  AGH-Mihomo-1.0.0-arm64.zip
```
