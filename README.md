# AdGuard Home for Android

**ARM64 · Magisk / KernelSU · Ceromis & Ling**

在已 Root 的 Android 设备上，通过本机运行的 AdGuard Home 拦截广告和跟踪域名。DNS 过滤无需占用系统 VPN 通道，关闭管理器后仍会继续运行。

在管理器里，你可以查看查询记录、管理订阅、放行误拦截的域名，或为指定应用设置白名单。需要透明代理时，可从插件市场单独安装 Mihomo。

[安装与使用](#安装与使用) · [应用白名单方案](docs/AdGuardHome-Android-App-Allowlist.md) · [可选代理插件](#可选代理插件) · [构建](#构建) · [灵动岛说明](LIVE_ISLAND.md) · [更新日志](CHANGELOG.md)

## 项目特点

- **系统级过滤**：通过 Android DNSResolver 与独立 iptables 规则链接管 DNS，不依赖 VPN 广告过滤应用长期占用 VPN 槽位。
- **本地闭环**：AdGuard Home、控制桥和默认规则均随模块提供，核心服务不依赖管理器保持前台或后台运行。
- **无需长期授予 App Root**：管理器通过只监听 `127.0.0.1:3001` 的原生控制桥提交白名单命令，特权操作由模块执行。
- **防环路设计**：上游 DNS、bootstrap 地址和本地回环流量分别处理，避免透明转发把 AdGuard Home 自己的上游请求重新送回本机。
- **网络切换可恢复**：按 Android `netId` 保存原 DNS，接管前后执行解析与过滤探测；失败时回滚，不把半完成规则留在系统中。
- **代理按需兼容**：保存订阅后即扫描已发现的 Clash / Mihomo 配置并改写 DNS 指向，不依赖代理是否正在运行；关闭兼容或删除订阅后自动恢复原配置。
- **崩溃自愈**：服务监督器检测核心进程，先清理残留接管规则，再按退避策略重新启动。
- **可审计恢复**：安装时保存 IFW 和私有 DNS；卸载时恢复 IFW 与系统网络状态。
- **集中日志**：模块日志统一写入 `/data/adb/agh/logs`，管理器支持清理和打包导出。
- **系统灵动岛**：Android 16 / ColorOS 16 / HyperOS 2.0 下用系统 Live Updates 胶囊显示过滤状态与暂停倒计时，支持始终显示、暂停时显示、仅状态栏信息三种模式；旧系统退回普通常驻通知。

## 安装与使用

1. 使用 Magisk、KernelSU、SukiSU 或兼容模块管理器刷入[发行页面](https://github.com/Ceromis/AdGuard-Home-for-Android/releases) 中的主模块 ZIP。
2. 安装脚本会校验 `arm64-v8a`，使用内置核心对配置副本执行 `--check-config`。检查失败时安装会中止。若仅管理器安装失败，可手动安装同一批次的 APK。
3. 重启设备，服务会在 `sys.boot_completed=1` 后自动启动。
4. 打开管理器查看概览和过滤状态。

AdGuard Home 本地 Web/API 地址默认为 `http://127.0.0.1:3000`，可在管理器“设置 → 修改端口”中调整；保存后模块会自动重启 AdGuard Home 使新端口生效。默认账号和密码均为 `root`，接口只监听本机回环地址；仍建议首次使用后修改默认密码。

### 升级时哪些数据会保留

- 首次启动时按内置模板创建配置。升级时，两份订阅与个人规则分别处理。只有在两份快照就绪且列表开头完整匹配旧版 1,308 行时才移除这段旧规则，保留后续追加项。若旧列表中间有编辑、删除或重排，则原样保留。此时同一域名可能仍被个人规则命中。
- 默认 DoH 使用四主两备。主上游为 `223.5.5.5`、`223.6.6.6`、`101.226.4.6` 和 `218.30.118.6`。备用为 `101.101.101.101` 和 HiNet。HiNet 在核心中显示为 `sdns://`，内含目标 IP 与 TLS 主机名。只迁移匹配旧版默认组合的上游，保留自定义列表和上游文件设置。
- 默认 DNS 缓存 50 MiB，TTL 为 600～3600 秒。保留乐观缓存和用户自定义缓存参数。默认 NXDOMAIN 拦截应答单独缓存 300 秒。升级只迁移旧的 nxdomain + 30 秒组合。管理器保存自定义规则、一键放行或撤销时，会自动刷新核心、白名单中继和当前网络（含已连接的 VPN）的 DNS 缓存。系统限制导致刷新不完整时会提示。应用内部缓存或已有连接可能仍需重新打开应用后更新。
- 六份离线订阅用于补齐缺失的缓存，并在迁移时更新可识别的旧版种子。用户已经在线更新过的缓存会保留。

## 选择合适的放行方式

| 需求 | 管理器入口 | 影响范围 |
| --- | --- | --- |
| 只让某个游戏尝试加载激励广告 | 概览 → 保护控制 → 应用白名单 | 该 UID 可识别的 DNS 请求，包括与广告无关的域名 |
| 所有应用都需要访问一个误拦截域名 | 查询 → 一键放行 | 在核心中添加域名例外，可用“撤销放行”移除。原查询仍保留当时的判定 |
| 按订阅批量维护域名例外 | 过滤 → 允许列表 | 将允许订阅交给核心，作用于经过核心的查询 |

### 如何检查应用白名单

1. 在“概览 → 保护控制 → 应用白名单”搜索目标应用，核对用户和 UID 后勾选。共用 UID 的应用会一起放行。
2. 刷新页面，记录当前状态和命中次数。回到目标应用，重新触发一次请求，再刷新对比。
3. 若显示“仅支持应用直发 DNS”，系统代发的请求仍可能被过滤。若显示暂停，选择会保留，待网络条件允许时再尝试分流。

计数增加说明流量匹配了放行规则，不能保证广告平台一定下发素材。缓存、代理代发和应用自带的加密 DNS 都会影响判断。请勿为了放行一个应用而把整个代理加入白名单。

[查看分流图、缓存处理和双应用验证步骤](docs/AdGuardHome-Android-App-Allowlist.md)

## 可选代理插件

主包不携带 Mihomo、aghrun、aghbox、ASN 数据库和代理规则。默认只显示概览、查询、过滤和设置。由旧版升级时，先停止原代理，配套升级管理器和主模块并重启一次。旧订阅与代理配置保留在 `/data/adb/agh/proxy/`。

打开「设置 → 插件市场 → 安装」，或者从 [GitHub 插件目录](https://github.com/Ceromis/AdGuard-Home-for-Android/tree/main/tun) 下载 ZIP 后使用「本地安装」。请在手机主用户下操作。安装前管理器和主模块分别验证清单签名及插件 SHA-256，成功后底栏显示「代理」。不需要重新刷入模块或重启。安装后，首页「服务控制」会显示独立的代理启停按钮。

在安卓控制中心点「编辑」，可分别添加过滤保护和代理磁贴。过滤保护仅暂停或恢复过滤，需先启动 AdGuard Home。代理磁贴需要安装 Mihomo 插件。

暂停过滤会保留 AdGuard Home 的 DNS 服务。完全停止 AdGuard Home 后，运行中的 Mihomo 会独立接管 DNS。重新启动 AdGuard Home 后，DNS 会切回协同模式。

管理器 91、模块 1210030 搭配插件 1.0.1 或更高版本时，代理概览可查看最近 24 小时、7 天或 30 天的运行时长和流量。按 Mihomo 计数，包含经过它的直连流量，与订阅服务商的计费口径可能不同。每分钟左右采样一次，启动和停止时补采。只保存本地汇总计数，按小时清理超过 30 天的样本，停用期间在下次采样时清理。

在「代理 → 规则 → 订阅管理」添加订阅。点「更新订阅」可单独刷新，代理停止时也能更新缓存。启动代理后，在手动节点列表选择订阅，再点具体节点切换出口。多份订阅同时启用时，节点名前的序号用来区分不同来源的同名节点。

插件市场支持搜索、按安装状态筛选和本地安装。点击「卸载」并确认后，管理器自动停止代理、恢复 DNS。如停止或恢复失败，会保留插件和设置。成功后，插件、订阅、节点、设置、缓存和专用日志将永久删除。旧版卸载留下的数据可在「已安装」中点击「清理残留」手动删除。主模块 DNS、应用白名单和外部代理订阅兼容数据不受影响。

插件文件位于 `/data/adb/agh/plugins/tun/`，与用户数据分离。插件包只供本管理器安装。插件市场从 [GitHub 签名清单](tun/manifest.json) 读取版本、文件名、大小和 SHA-256。首次本地安装前先联网打开插件市场一次，之后可用已验证的缓存清单安装对应 ZIP。更新时保留订阅和设置，运行中的代理会短暂中断。只打开市场不会自动安装更新。

### 发布代理插件

1. 调整 `plugin/plugin.json` 的三段式版本号，构建并检查插件 ZIP。已发布的版本与文件名不可复用。
2. 在持有发布密钥的 Windows 账户下使用 PowerShell 7 执行 `pwsh -File plugin/sign-manifest.ps1 -Zip dist/AGH-Mihomo-1.0.2-arm64.zip -Minimum 1210020`（按实际版本替换文件名）。脚本使用 Windows CNG 密钥 `Ceromis.AdGuard.Tun.Manifest.v1`，只输出签名清单。
3. 将生成的 `plugin/manifest.json` 复制到 `tun/manifest.json`，与新 ZIP 一起提交至 GitHub main，保留旧版 ZIP。更换签名公钥或插件接口需要同步更新主模块和管理器。自行构建时应使用自己的签名密钥、公钥及仓库地址。

## 总体架构

```mermaid
flowchart TB
    subgraph Android["Android 系统"]
        APP["应用 DNS 请求"]
        RESOLVER["Android DNSResolver / netd"]
        IPT["独立 iptables / ip6tables 链"]
        NET["Wi-Fi / 移动网络 / VPN"]
        SYSTEMUI["SystemUI / 灵动岛\nLive Updates 胶囊"]
    end

    subgraph Module["Root 模块 /data/adb/modules/adguardhome"]
        SUP["service.sh\n服务监督与状态同步"]
        CTL["aghctl\nDNS 接管与事务控制"]
        AGH["AdGuard Home v1.0.2\n127.0.0.1:5353"]
        BRIDGE["aghbridge\n127.0.0.1:3001"]
        PROXY["aghproxy\n代理运行态与配置适配"]
        CLEAN["aghappclean\n系统策略维护"]
        APPS["aghapps / aghuid\n按应用分流"]
    end

    subgraph Manager["原生 Android 管理器"]
        UI["Compose / Miuix / Material UI"]
        API["AdGuard Home API Client"]
        MCC["ModuleControlClient"]
        TIMER["LiveIslandService\n系统胶囊与暂停倒计时"]
    end

    APP --> RESOLVER --> IPT
    APP -->|"直接查询"| IPT
    IPT -->|"普通过滤"| AGH
    AGH -->|"DoH / DNS 上游查询"| NET
    UI --> API -->|"127.0.0.1:3000"| AGH
    UI --> MCC --> BRIDGE --> CTL
    UI -->|"开始或取消有时限暂停"| TIMER
    TIMER -->|"持续更新状态"| SYSTEMUI
    SYSTEMUI -->|"点击胶囊/通知"| UI
    SYSTEMUI -->|"立即恢复"| TIMER
    TIMER -->|"到期恢复保护"| API
    SUP --> AGH
    SUP --> BRIDGE
    SUP --> PROXY
    CTL --> RESOLVER
    CTL --> IPT
    CTL --> CLEAN
    CTL --> APPS
    IPT -->|"白名单启用时按 UID 判断"| APPS
    APPS -->|"放行"| NET
    APPS -->|"过滤"| AGH
    PROXY -->|"备份、改写、热重载、恢复"| NET
```

### 组件职责

| 组件 | 职责 |
| --- | --- |
| `service.sh` | 等待开机完成、启动控制桥、监督 AdGuard Home、周期同步网络、维护日志、监听代理状态变化 |
| `aghctl` | 核心事务控制器；负责启动停止、DNSResolver 接管、iptables 规则、健康验证、网络恢复、日志导出 |
| `aghbridge` | ARM64 原生本地控制桥，仅监听回环地址，只接受预定义动作和受限参数 |
| `aghproxy` | 由订阅链接驱动，扫描固定配置位置并备份改写，触发热重载，关闭或删除订阅时恢复；不依赖代理是否正在运行 |
| `aghappclean` | 维护私有 DNS 与 IFW 等系统策略；过滤运行期间每 60 秒执行一次 |
| `aghapps` | 校验包名与 UID、安装分流规则、核对实际命中和中继状态 |
| `aghuid` | 项目自带的原生工具，在本地 UDP 中继中识别请求套接字的 UID，选择放行或过滤 |
| Android 管理器 | 展示状态、调用 AdGuard Home API、通过控制桥执行模块级操作 |
| `LiveIslandService` | 在有时限暂停期间以前台服务维护倒计时通知，到期后通过本地 API 自动恢复保护 |

## DNS 过滤链路

运行时配置会将 AdGuard Home DNS 监听迁移到 `127.0.0.1:5353`，管理 API 默认监听 `127.0.0.1:3000`（可在管理器设置中修改）。下图展示未启用应用分流时的常规路径。Android DNSResolver 优先使用 `127.0.0.1:53`，再由模块规则重定向到实际监听端口。

```mermaid
sequenceDiagram
    participant App as Android 应用
    participant Resolver as DNSResolver / netd
    participant Rules as AGH_DNS 规则链
    participant AGH as AdGuard Home :5353
    participant Upstream as DoH / 上游 DNS

    App->>Resolver: 查询 example.com
    Resolver->>Rules: UDP/TCP 53
    Rules->>AGH: REDIRECT 到 5353
    AGH->>AGH: 缓存、过滤器、自定义规则
    alt 命中拦截规则
        AGH-->>Resolver: 拦截响应
    else 允许访问
        AGH->>Upstream: 使用放行路径查询
        Upstream-->>AGH: DNS 响应
        AGH-->>Resolver: 返回结果
    end
    Resolver-->>App: 解析结果
```

模块按网络 ID 保存原有 DNS。常规接管时，若写入本机解析器后探测失败，模块会尝试恢复该网络原来的 DNS，并保留可用的 iptables 重定向。看到 `running (iptables fallback)` 时，核心仍在运行，应结合实际解析结果判断过滤是否有效。

启用应用分流时，模块向系统解析器提供当前网络筛选后的 DNS 地址，在本机 53 端口的出站链中区分请求。支持增强模式时，本地中继 `127.0.0.1:35436` 将确认命中白名单的请求送往当前网络 DNS，其余请求送到本机 5353。中继仅覆盖 IPv4 UDP，放行请求可能使用明文 DNS。

IPv6 环境会根据设备的 NAT 能力和网络 DNS 栈决定是否安装回落规则。IPv6-only 网络不会被强行套用仅适合双栈网络的 IPv4 回落策略。

## 启动与进程监督

```mermaid
stateDiagram-v2
    [*] --> 等待开机
    等待开机 --> 启动服务
    启动服务 --> 安装接管规则
    安装接管规则 --> 正常运行: 接管成功
    安装接管规则 --> 规则回退: 解析器探测失败且原 DNS 已恢复
    规则回退 --> 正常运行: 保留可用的重定向
    正常运行 --> 重新同步: 网络或分流状态变化
    重新同步 --> 正常运行: 同步完成
    正常运行 --> 清理残留: 核心异常退出
    清理残留 --> 延迟重启
    延迟重启 --> 启动服务
```

服务正常运行时每 5 秒执行监督，每两个周期同步一次网络状态。启动失败的重试间隔依次为 5、10、20、60 秒，避免高频重启占用系统资源。

### 控制桥连接异常

守护脚本核对 `aghbridge` 的进程名和可执行文件，并每六轮监督向 `127.0.0.1:3001` 发送一次不含凭据的健康探测。发现记录的 PID 失效时，会先检查现有监听进程。确认控制桥连续两次无响应后，单独重启控制桥，保留 DNS 服务和过滤规则。

管理器显示“连接异常，运行状态未知”时，先等待自动重连。标有“上次读取”的统计来自当前页面最近一次成功读取。首次连接失败时显示横线。如果提示认证失败，请使用同一批次的模块和 APK 并重启设备。持续连接失败时，可通过 Root 文件管理器查看 `/data/adb/agh/logs/bridge.log` 和 `service.log`。

## 代理兼容方案

代理兼容用于解决 Clash / Mihomo 类代理同时接管 DNS 时形成的冲突。模块采用**订阅链接驱动**：保存订阅后即扫描固定配置位置（Box / Box BLL / Clash 模块 / Android 代理应用的导入配置）改写 DNS 指向，不再依赖「代理是否在运行」或应用包名白名单，因此换成纯代理模块（不使用代理 App）也能工作。已识别且内容未变的配置会用指纹跳过重复检查。

### 支持的目标

- Box / Box for Root / Box BLL
- Mihomo / Clash Root 模块常见目录
- Clash Meta for Android Alpha
- Clash Meta for Android
- Clash for Android 常见配置

Android 代理应用的导入配置会从路径推导包名，改写后通过私有 `PROFILE_CHANGED` 广播热重载；应用未运行时不唤醒，下次启动自然读取新配置。

### 适配内容

`ProxyConfigEditor` 先解析 YAML 结构特征，再将受支持配置调整为 `redir-host`。业务 DNS 字段指向 `127.0.0.1:5353`：

- `nameserver`
- `fallback`
- `direct-nameserver`
- `nameserver-policy`

用于启动代理和解析节点域名的 `default-nameserver`、`proxy-server-nameserver` 使用独立 IP 引导 DNS，避免代理出站与 AdGuard Home 的加密上游互相依赖。

用户保存的一个或多个 HTTP(S) 订阅地址会写入代理配置的 provider 结构。订阅备注仅保存在管理器本地，用于区分条目，不会写入代理 YAML。

### 状态切换

保存订阅后，模块尝试适配已识别的配置。代理进程停止时，已适配的配置可留到下次启动使用。删除全部订阅或关闭兼容时，模块尝试恢复原配置。

每个配置文件在修改前都会单独备份。写入采用临时文件和原子替换，并保留原所有者与 SELinux context。恢复时会比较修改后文件哈希：只有文件仍是模块写入的版本才自动恢复；如果用户或代理软件后来改过文件，模块会跳过覆盖并写入日志，避免抹掉用户的新配置。监督器每 10 秒校准一次接管集合，只有集合变化时才重装拦截规则。

代理配置变化后，Root 模块会重启对应服务；Android 代理应用使用其私有 profile change 广播进行热重载，不会擅自启动一个已经关闭的 VPN。代理出现或消失后，服务监督器还会重新安装拦截规则并绑定新的 DNSResolver `netId`。

> 使用订阅兼容时应关闭代理应用中的“系统代理”功能。TUN 或透明代理仍可能代发 DNS。检测到 VPN 时，应用分流会暂停。硬编码 IP、应用内置 HTTPDNS 和不经过系统 DNS 的流量不属于 DNS 过滤覆盖范围。

## Android 管理器

在「设置 → 主题 → 液态玻璃悬浮底栏」可切换 Miuix 底栏。点击标签或按住拖动均可切页。已有悬浮底栏偏好会保留。底栏采用原生 Compose。Android 7.0 起支持拖动、弹性形变、图标缩放和传感器高光，Android 12 起支持背景模糊，Android 13 起使用 AGSL 增强折射和色散，来源及许可见 [NOTICE](third_party/liquid-glass/NOTICE)。

管理器最低支持 Android 7.0（API 24），使用 Kotlin、Jetpack Compose、Material 3 和 Miuix 构建。核心服务在模块中常驻，关闭管理器不会停止过滤。

| 页面 | 功能 |
| --- | --- |
| 概览 | 实时刷新运行状态；显示查询量、拦截量和拦截率；启动、停止、重启；开启/关闭过滤保护；预设或自定义时分秒暂停；暂停期间显示剩余时间通知 |
| 查询 | 查看查询类型、客户端与历史拦截结果，识别 PTR 反向 DNS 查询，添加或撤销域名放行规则 |
| 过滤 | 管理拦截列表、允许列表和应用白名单，支持添加、编辑、删除、启停和更新订阅 |
| 设置 | 插件市场、核心管理（内置 Web 界面）、订阅兼容、主题、灵动岛、管理端口、系统 DNS、缓存清理、紧急网络恢复和日志管理 |
| 自定义规则 | 页面进入时预载；批量新建；逐条编辑与删除；长按拖动排序；右侧快速跳转 |
| 代理订阅 | 多链接管理、可选备注、编辑与删除；展示等待代理/已生效/恢复状态；新增后给出即时反馈 |
| 主题 | Miuix（默认）、混合、Material 三种样式；暗色模式、Monet 动态色、自定义强调色、模糊效果 |
| 关于 | 应用图标、版本、作者、QQ 交流群；清理日志；导出完整日志压缩包 |

### AI 引擎（扩展测试）

入口默认隐藏。在“设置 → 关于”连续点击应用 Logo 10 次，看到“扩展测试功能已激活”后返回设置，打开“AI 引擎”。可选择故障排查或规则抓取。抓取开始后，在 20 秒内复现广告。候选域名写入报告供核查，不会自动写入自定义规则。

默认可在本机分析。配置外部模型后，请求会向所选服务发送用户需求、诊断摘要和采样域名。请只使用可信的 HTTPS API 地址，并核对 API Key 和模型 ID。报告位于公开的 `Download/AdGReport/`，分享前请检查敏感信息。

模块控制桥允许的动作在 `ModuleControlClient` 和 `aghbridge` 中双重白名单校验。管理 API 和控制桥都只绑定回环地址，不向局域网开放。

## 系统改动与恢复

### IFW 处理

IFW 会影响本项目目标过滤策略，因此模块采用明确的备份、运行清理、卸载恢复流程：

1. **首次安装**：完整备份 `/data/system/ifw` 到 `/data/adb/agh/ifw-backup`，后续升级不会覆盖这份最初快照。
2. **过滤运行期间**：`aghappclean` 启动后立即清理一次，此后每 60 秒清理 `/data/system/ifw/*`。
3. **卸载模块**：根据首次安装时记录的 `present/absent` 状态，恢复原文件和 SELinux context，或恢复为原本不存在的状态。

不要手动删除 `/data/adb/agh/ifw-backup`，否则卸载时无法恢复安装前的 IFW 内容。

### 其他恢复项

- 安装时保存原私有 DNS 模式和主机名，停止或卸载时恢复。
- DNSResolver 状态按启动 ID 和网络 ID 保存，避免把上一轮开机或另一个网络的 DNS 写回当前网络。
- “恢复系统网络”会停止模块服务、撤销代理适配、恢复原 DNS、移除 iptables 规则并验证系统解析。
- 卸载脚本先停止服务和清理接管，再恢复 IFW，最后移除模块数据。

## 数据与日志

运行数据集中保存在 `/data/adb/agh`：

| 路径 | 内容 |
| --- | --- |
| `/data/adb/agh/AdGuardHome.yaml` | 运行配置，升级保留个人规则和自定义上游 |
| `/data/adb/agh/work/dns-apps.list` | 应用白名单，每行保存一组 `UID:包名` |
| `/data/adb/agh/work` | AdGuard Home 工作目录 |
| `/data/adb/agh/logs` | 服务、控制、DNS、代理兼容、安装和故障现场日志 |
| `/data/adb/agh/proxy-compat` | 代理路径、订阅、备份、文件状态和运行标记 |
| `/data/adb/agh/ifw-backup` | 首次安装前的 IFW 快照 |

AdGuard Home 和 Mihomo 的标准输出与错误输出按进程限流，每分钟最多写入 32 KiB 及一条限流提示。Mihomo 1.0.2 自带日志限流组件。查询代理控制日志和核心日志时，每份最多读取末尾 24 KiB，再分别显示最近 60 行和 80 行。单文件将超过 512 KiB 时原地保留末尾 256 KiB。监督器启动时及正常运行期间约每 5 分钟检查其他模块日志。导出只读取每文件最后 512 KiB。DNS 查询明细默认只在内存中保留最近 1,000 条，核心重启后不保留本次运行的新明细。24 小时统计和代理流量历史独立保存。启动时及正常运行期间约每分钟检查 `work/data/querylog.json` 和 `querylog.json.1`。单份超过 16 MiB 时只保留末尾 256 KiB 内的完整行。升级后重启核心可切换已有配置。升级后建议重启设备，让已运行的核心也使用新的日志限制。管理器导出日志时会将当前日志打包为：

```text
/storage/emulated/0/Download/ADGlogs/ADGrizhi.zip
```

## 源码结构

```text
.
├── app/                         Android 管理器与 Gradle wrapper
│   └── app/src/main/
│       ├── AndroidManifest.xml  管理器组件、权限与前台服务声明
│       ├── java/com/adguardhome/android/
│       │   ├── ManagerActivity.kt
│       │   ├── PortSync.kt       端口校准与控制桥 token 兼容
│       │   ├── liveisland/       系统灵动岛（Live Updates）
│       │   └── ui/               Compose 页面、主题与交互组件
│       └── res/drawable/
│           └── ic_shield.xml
├── rules/                       Ceromis 订阅及来源许可，构建时打入离线快照
├── build_zip.py                 模块刷入包打包脚本
├── module/                      Magisk / KernelSU 模块根目录
│   ├── AdGuardHome.yaml         默认配置
│   ├── customize.sh             安装、备份与 APK 安装
│   ├── service.sh               常驻监督器
│   ├── uninstall.sh             卸载与状态恢复
│   ├── seed/filters/            离线种子规则
│   └── system/bin/              AdGuard Home 与控制组件
├── docs/AdGuardHome-Android-App-Allowlist.md  应用白名单实现与验证
├── experiments/uid-dns/         UID 分流实验与测试脚本
├── native/aghuid.c              UID 匹配与 DNS 中继源码
├── native/aghbridge.c           特权控制桥源码
├── third_party/adguardhome/     AdGuard Home 上游许可证与说明
└── build.ps1                    Windows 构建和打包脚本
```

`module/system/bin/AdGuardHome` 是官方 ARM64 AdGuard Home 二进制；`module/system/bin/aghbridge` 可由 `native/aghbridge.c` 在构建时重新编译。

## 构建

### 环境要求

- Windows PowerShell 或 PowerShell 7、Python 3、JDK 17
- Android SDK Platform 37、Build Tools 37.0.0，以及包含 `aarch64-linux-android24-clang` 的 Android NDK
- 首次构建需要下载 Gradle 和项目依赖

### 准备 Mihomo 核心

Mihomo 仅用于可选代理插件。主模块和管理器均不内置该核心。普通用户通过插件市场安装即可。

完整构建会同时打包代理插件。源码不再单独附带 Mihomo 可执行文件，请从 [Mihomo 官方 v1.19.35 发布页](https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.35) 下载 Android ARM64 版本 `mihomo-android-arm64-v8-v1.19.35.gz`，解压为 `module/system/bin/mihomo`，文件名不带扩展名。也可以在项目根目录用 PowerShell 下载并校验。

```powershell
$url = 'https://github.com/MetaCubeX/mihomo/releases/download/v1.19.35/mihomo-android-arm64-v8-v1.19.35.gz'
$gz = [IO.Path]::GetTempFileName()
try {
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $gz -ErrorAction Stop
    if ((Get-FileHash $gz -Algorithm SHA256).Hash -ne 'e4392f29e9f9858772570c5bac5e5e21d64e8cd7794759c2fdffad17a3201824') { throw 'Mihomo download checksum mismatch' }
    python -c "import gzip,sys,pathlib; pathlib.Path('module/system/bin/mihomo').write_bytes(gzip.open(sys.argv[1]).read())" $gz
    if ($LASTEXITCODE -ne 0) { throw 'Mihomo extraction failed' }
} finally {
    Remove-Item -LiteralPath $gz
}
```

### 编译与打包

在项目根目录执行以下命令，先将示例路径换成本机路径。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_HOME = 'C:\path\to\Android\Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\build.ps1
```

脚本会编译 `aghbridge`、`aghlog`、`aghquery`、`aghuid` 和 `aghrun`，生成 `BuildConstants.java` 与独立的 `agh-resolver.jar`，再执行 `assemblePerformance` 和 `lintPerformance`。若需单独指定 Lint 使用的 JDK，可在构建前设置 `AGH_LINT_JAVA_HOME`。Lint 失败时脚本仍可能生成产物，请检查构建日志。

| 文件 | 用途 |
| --- | --- |
| `dist/AdGuardHome-Android-v<版本号>.zip` | 可刷入的模块，内含配套管理器 |
| `dist/AdGuardHome-Android-performance.apk` | 同一次构建的独立管理器安装包 |
| `dist/AGH-Mihomo-1.0.2-arm64.zip` | 可选代理插件，供管理器本地安装 |
| `AdGuardHome-Android-<版本号>-src-YYYYMMDD-HHmmss.zip` | 开发用源码归档，需解压后构建，不能直接刷入 |

**请配套使用同一次构建的模块和 APK。** 每次构建都会生成新的控制桥凭据，即使版本名相同，混用也可能导致管理命令失败。源码归档保留 `BuildConstants.java.template`，由构建脚本生成带凭据的文件。

## 兼容范围与限制

- 仅提供 `arm64-v8a` 核心和原生桥。
- 管理器最低 Android 7.0。模块仍需 ARM64 和 Root 环境，其脚本依赖较新的 Android `cmd netd resolver`、iptables 和系统服务输出格式。
- OEM 对 netd、SELinux、后台 Activity 启动或代理私有接口的修改可能影响部分功能。
- 代理适配只处理能够识别的 Clash / Mihomo YAML 结构，不会修改未知格式。
- DNS 过滤无法拦截硬编码 IP，HTTPDNS、应用内 DoH/DoT 或其他绕过系统解析器的流量需要额外策略。
- 默认上游和过滤订阅需要联网更新；模块保留种子规则，在远程拉取失败时可继续使用已有缓存。
- 应用分流要求设备提供可用的网络 DNS 和重定向规则。增强模式需要模块能读取 `/proc/net/udp` 并识别请求套接字的 UID。共享 UID、代理代发与缓存会限制应用识别。

## 许可证与第三方组件

本项目原创代码按照 [GNU General Public License v3.0](LICENSE) 发布。

项目包含 AdGuard Home `v1.0.2` ARM64 二进制，其版权与许可证归上游项目所有；相关许可证和说明位于 `third_party/adguardhome/`。AndroidX、Jetpack Compose、Miuix、libsu 和 HiddenApiBypass 等依赖分别遵循各自的上游许可证。

## 作者

- Ceromis：主导开发
- Ling：共创

## 交流与反馈

QQ 交流群：[点击加入](https://qm.qq.com/q/vJDf21uGZM)

反馈网络或过滤问题时，请在管理器“关于”页面导出 `ADGrizhi.zip`，并同时描述设备型号、Android 版本、Root 方案、是否启用代理及问题发生前后的操作步骤。
