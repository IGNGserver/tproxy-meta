# 网络控制审查与真机验收

## 结论与复现范围

基线为 v2.0.0（`b46dcf6`）。本次保留 Root、Linux Netfilter TPROXY 和 Mihomo。可从源码确认黑名单应用已经有 UID 豁免，原有 MARK 也使用了掩码。仍需优先验证系统 DNS、Wi-Fi 切换、核心重载三条路径。微信延迟只有用户报告，尚无设备侧时序、丢包或消息样本，不能归因到特定环节。

### 本机新连接路径

```text
系统路由与 VPN 约束
  └─ OUTPUT
     ├─ 核心 GID、必要系统 UID、显式选网、VPN、控制端、门户、原生名单或局域网 → 原路径
     ├─ 当前应用策略未选中或可信 Wi-Fi 旁路 → 原路径
     ├─ 选中应用的明文 DNS（auto）
     │   ├─ IPv4 nat REDIRECT → 127.0.0.1:1053 → redir-host
     │   └─ 双栈 IPv6 走下方标记路径 → [::1]:7895 → Mihomo DNS 出站
     └─ 选中应用的 TCP/UDP → mangle MARK 0x200000/0x200000
         → ip rule 14500 → 本地表 19860 → lo PREROUTING
         → TPROXY 7893（IPv4）或 7894（双栈 IPv6）
         → Mihomo → DIRECT 或规则选出的代理节点
```

原生路径不进入核心。Meta DIRECT 仍在核心内转发。兼容模式仅对被选中应用的外网 IPv6 TCP/UDP 做快速拒绝，保留原来的 IPv4 回落。热点转发不走本机 UID 规则，PREROUTING 只挂 lo。系统代解析、私有 DNS 与应用自带 DoH 的原始调用者不能从 53 端口计数推断。共享系统解析保留系统路径，受代理应用也可能使用系统 DNS。没有启用 Fake-IP、强制关闭 Private DNS、修改全局超时或清空 conntrack。

## 基线问题与修正

表中行号指向原提交。源码行为置信度高，对消息时延的影响均待设备验证。测试可在仓库根目录运行 `python3 -B android/tests/network_control.py -v`。脚本使用临时数据和命令替身，禁止将模拟命中当成内核证据。

| 编号与级别 | 基线调用链与触发条件 | 影响和改动 | 核验及风险 |
|---|---|---|---|
| IM-001、NET-01、APP-01 P0 | `module/lib.sh:450–469`，all 或仅在 Meta 选 DIRECT | 微信仍依赖用户态转发。独立 native 名单在标记、重定向和 IPv6 回落前返回 | 比较 D、F，确认原生 UID 计数增长。共享 UID 整体受影响 |
| DNS-01 至 03、NET-05 P0 | `lib.sh:477–510,532–547`，黑名单跳过自身 DNS，但 netd 的 IPv4 查询仍被重定向且 IPv6 查询被拒绝 | 统一应用豁免与必要系统解析器豁免，强制编译真实地址 DNS。双栈按配置启用 | 测试 E、F、I。新增 IPv6 监听需核心及内核支持，无法按原应用分离共享 DNS |
| NET-02 至 04、APP-02 至 03 P0 | `lib.sh:417–436,471–475`，固定优先级 9000，直接替换表 100，已安装 VPN 包与实际 VPN 路径混用 | 保留 GID 防回环和单比特掩码。检查优先级、查表引用和 fwmark 掩码，保留系统选网，按接口排除 VPN | 检查 J 和双栈规则快照。厂商优先级、内核扩展和系统锁定策略仍须实测 |
| WIFI-01 P0、WIFI-02 至 08 P1 | `service.sh:38–52`、`lib.sh:574–614`，每六秒采样，未知 SSID 立即唤醒，手动拉起守护时又强制重启 | 监听路由事件，检查默认出口、验证状态及可选 BSSID。两次观察间隔至少三秒，未知最多保留三十秒。按有效策略切换 | 查看 G、H、漫游和门户。ROM 输出不可解析时标记 unknown。已有设置延续深度休眠，新设置默认快速旁路 |
| NET-06、SYS-01 至 02 P0 | `lib.sh:306–310,615–635`，启动查端口，运行时仅查 PID 和规则 | 复核 PID 所属 TCP/UDP 端口，核心退出通知守护，降级后退避重试。支持按选中范围临时阻断 | 验证端口冲突、退出及网络恢复。阻断依赖规则扩展，不能替代系统锁定 VPN |
| NET-07 至 12 P1 | `lib.sh:386–419,558–566`，热更新先拆规则，健康检查只验证入口 | 按表批量替换，摘要检查链体与重复入口，资源按启动周期登记，只删自有项。保留 LAN 和门户，支持已有连接延续 | 对比重复启停、规则截断和同名外部链。不同表之间没有跨表原子性，缺少 connmark 时诊断标记降级 |
| DNS-04 至 09 P1 | `lib.sh:446–448,477–547`、`ConfigCompiler.kt:57,85,129–159`，共享 DNS、局域网和外网未统一，TLS 嗅探含 5228 | 真实出口变更时请求清理核心 DNS 缓存，保留局域网和系统代理解析。去掉 5228 嗅探，显式双栈才开启 AAAA | 测 TCP/UDP、DNS 失败及回落耗时、系统 Private DNS 三种模式、IPv6-only、局域网域名。上游超时未全局加长 |
| APP-04 至 08 P1 | `lib.sh:171–220`，逐包查 owner 和 VPN，未区分分身 | 按用户批量读取 UID，包表变化或缓存过期重建。推送应用通过候选接口显式选择 | 验证重装、共享 UID、工作资料、厂商推送。无法获取完整映射时拒绝新策略 |
| SYS-03 至 08 P1 | `ctl.sh:171–191,253–274,350–355`、`BackendRepository.kt:112–129,151–161,205–231`，提交后另行重启，旧配置已被覆盖，日志带原始核心输出 | 锁内复核原文、预检后换入，热重载及端口检查，失败回退。状态和诊断分离，日志默认仅显示事件 | 测试错误配置、旧草稿、启动失败、App 强停、快速启停。用户主动重载和跨配置切换仍会重启 |

参考 [AOSP Fwmark 位域](https://android.googlesource.com/platform/system/netd/+/refs/heads/main/include/Fwmark.h)、[AOSP 路由优先级](https://android.googlesource.com/platform/system/netd/+/refs/heads/main/server/RouteController.h)、[Mihomo 控制接口](https://wiki.metacubex.one/api/) 和 [入站配置](https://wiki.metacubex.one/config/inbound/listeners/)。设备上的实际规则及命中优先于示例值。

## 控制端接入

- 协议 2 继续提供原有 `runtimeState`。以 `phase` 区分快速旁路 bypass 和已停核 suspended。显示接管状态用 `takeoverActive`，核心存活用 `mihomoRunning`。监听就绪不代表外网或 DNS 查询成功。
- 先用 `messagingCandidates()` 或 `appIdentities(packageName)` 展示用户、UID 和共用包。对用户明确选择的条目用 `AppIdentity.entry` 编码，保留 `getPackages("native")` 中其余选择后再调用 `savePackages("native", entries)`。裸包名指用户 0，`com.tencent.mm@10` 只匹配用户 10。native 优先于黑白名单。微信和推送服务默认均不加入。
- `setSetting` 支持 `WIFI_SLEEP_MODE=fast|deep`、`DNS_MODE=auto|system`、`FAILURE_POLICY=direct|block`。后者针对本应接管的流量，保留系统、VPN 和原生豁免。可通过 `saveWifiPins` 限制某个 SSID 的 BSSID。SSID 本身不能证明网络可信。
- `setDualStack(profileId, enabled)` 重新编译选定配置。双栈启用前需确认设备支持 IPv6 TPROXY，订阅更新保持该选项。节点策略仍由配置和全局模式决定，白名单只选择进入 Meta 的应用，不能承诺特定出站。
- `diagnostics(uid)` 提供路由状态、规则健康、事件时间（Unix 秒，0 表示未知）和计数。`api.observedPaths(status, uid)` 仅汇总可按 UID 识别的当前连接。无记录或缺少 UID 时显示未知。不要导出 `status`、原始核心日志、包名、SSID、连接目标或配置正文。
- 界面任务 PR #1 已引入 `expectedRaw`。集成时保留四参数调用、旧模块兼容分支与新模块锁内比较，同时保留该 PR 的连接列表和取消测速能力。

## 微信 A–J 真机对照

先在有备份的测试机保留旧配置和上个可用模块，确保系统时间已同步。每组使用相同设备、版本、信号和消息间隔，切换组别后重新建立测试连接。旧版 E、F 的对照可使用同一台设备分轮测试，记录版本差异。不要为了试验关闭全局 Doze 或改变 TCP 参数。

| 组 | 变量与判据 |
|---|---|
| A | 完全停用，核对双栈无模块链和表 19860 路由，建立原生基线 |
| B | 启用核心，临时使用空白名单，确认没有业务接管，排查资源影响 |
| C | 用户原完整配置，记录可复现的延迟和网络状态 |
| D | 保持接管，把测试连接在 Meta 中设为 DIRECT，确认连接出站 |
| E | 旧版将微信列为黑名单，保留旧系统 DNS 重定向，核对计数 |
| F | 新版将微信加入 native，检查业务、明文 DNS 和 IPv6 旁路。单独测试厂商推送 UID |
| G、H | 分别在 F、C 基础上关闭自动休眠，比较核心及规则事件时间 |
| I | 对比 IPv4、双栈、IPv6-only，记录 A/AAAA、TCP/UDP 53、Private DNS 和自带 DoH |
| J | 对比无 VPN、分应用、全隧道、始终开启和锁定模式，含工作资料与自定义接口 |

在设备 Root shell 里仅本地查看以下输出。计数按同一次规则生成期间的增量比较，nat 只统计新连接。停止时表不存在属于预期。外发前只保留诊断摘要。

```sh
ctl=/data/adb/modules/tproxy_meta/ctl.sh
sh "$ctl" uid-info com.tencent.mm
sh "$ctl" diagnostics
sh "$ctl" logs
ip -4 rule show
ip -6 rule show
ip -4 route show table 19860
ip -6 route show table 19860
iptables -t mangle -nvxL TPMETA_OUT
iptables -t nat -nvxL TPMETA_DNS
ip6tables -t filter -nvxL TPMETA_OUT6
ip6tables -t mangle -nvxL TPMETA_OUT
```

将上面查得的数字 UID 作为 `diagnostics` 的可选参数复测。分别记录发送、应用可观察到到达、系统通知显示时刻，区分消息与通知延迟。每个关键场景至少 100 条有效样本，P99 需扩大样本。覆盖前后台、锁屏 5/30/120 分钟、夜间、同名漫游、蜂窝双向切换、配置重载、核心异常和 VPN。对比 A 组，暂定额外 P50 ≤ 200 ms、P95 ≤ 1 s、P99 ≤ 3 s。记录超过十秒、补收、丢失、重连及对应网络事件，不用网页测速替代。

另做启停、热更新、网络切换各 100 次，检查外部链、回环、TCP/UDP/QUIC、局域网、投屏和热点互不影响。测试重复点按和管理端强停，模拟坏配置、端口被占和核心异常退出。对比 72 小时和 7 天内的内存、CPU、唤醒、日志体积及耗电。覆盖 API 29 起的代表性 ROM、Magisk、KernelSU、APatch 和不同 iptables 后端。

回滚时先用新版停用并核对清理结果，再恢复原模块及配置备份并重启。仅需回退双栈时，调用 `setDualStack(profileId, false)`。已运行的旧内核连接可能需要应用主动重连。
