# Ceromis · AdGuard Home DNS 订阅

由 Ceromis 维护，适用于 AdGuard Home for Android 和使用相同过滤语法的 AdGuard Home。两份列表独立更新，可以分别暂停。

| 添加位置 | 订阅地址 |
| --- | --- |
| DNS 拦截列表 | [Ceromis 拦截](https://raw.githubusercontent.com/Ceromis/AdGuard-Home-for-Android/main/rules/block.txt) |
| DNS 允许列表 | [Ceromis 放行](https://raw.githubusercontent.com/Ceromis/AdGuard-Home-for-Android/main/rules/allow.txt) |

保留 GOODBYEADS 基础订阅。使用这里的合并版时，无需再单独添加拾遗，也无需把这些规则粘贴进自定义规则。其他订阅或已有自定义规则仍可独立命中相同域名。

## 合并策略

首版合并项目原有的出厂自定义规则和 [liuzq2002 的拾遗](https://github.com/liuzq2002/shiyi/tree/95ce08587837cb51173976d6cc635efd08aac69c)，由 Ceromis 人工审核更新。首次发布含 1,098 条拦截及 128 条放行，名单会随维护变化。

- 纠正四条缺少 `$` 的旧规则和一条域名结尾标记，去重后按用途分表。
- 美团 `i.meituan.com` 和淘宝 `pages-fast.m.taobao.com` 存在相反规则，保留放行。神马搜索和 TapTap 保留带 `denyallow` 限定的例外，避免连带放行其广告或 DNS 子域。
- 不重新启用旧版的 `xn--*.com` 泛拦截和 `open.douyin.com` 拦截。这两条已从当前拾遗移除。
- 列表涉及广告、跟踪、部分应用内 DNS 和厂商服务。部分规则带 `$important`，可能影响应用功能。若出现异常，先检查查询日志中的规则来源，再对照暂停相应订阅。反馈时请提供应用、触发步骤和命中域名，注意隐去个人信息。

## 来源与许可

拾遗部分版权归 liuzq2002 所有，遵循 [MIT 许可证](LICENSE-shiyi.txt)。两份纯文本订阅中也保留了该许可。项目其他内容沿用[本仓库许可](../LICENSE)。
