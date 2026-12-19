# TProxy Meta

基于 **Mihomo (Clash.Meta)** + Linux **TPROXY** 的 Android Root 宿主级透明代理方案，由 **Root 守护模块** 与 **原生 Jetpack Compose 遥控 App** 组成。

与传统 Android VPN 代理客户端不同，TProxy Meta **不占用系统 VPN 槽位**，代理内核完全运行在宿主 Root 守护进程中：退出控制 App 后代理照常生效，且可与 Tailscale、WireGuard、OpenVPN 等 VPN 应用无缝共存。

## 核心特性

- **不占 VPN 槽位，完美共存**：通过 `iptables` mangle + `TPROXY` + 策略路由（`pref 9000`）拦截目标流量，并自动识别绕过系统内已安装的 VPN 应用 UID 及 `100.64.0.0/10` 网段。
- **独立 Root 守护进程**：支持 KernelSU / Magisk / APatch，开机自动按上次状态恢复，退出 UI 进程零影响，内置 watchdog 规则自愈。
- **指定 Wi-Fi 自动休眠**：按 Wi-Fi 名称（SSID）维护「不启用服务的 Wi-Fi 列表」，连入已有旁路由/透明网关的 Wi-Fi 时自动停核免套娃，离开后自动恢复；支持从当前 Wi-Fi 一键加入或从已保存 Wi-Fi 列表勾选（Root 读取，无需定位权限），也支持当前网络下临时强制开启。
- **完整分应用代理**：支持「全部应用 / 黑名单排除 / 白名单专享」三种模式，修改即时生效。
- **多配置管理与编译**：支持订阅链接导入/更新、本地 YAML 导入、在线编辑校验，自动编译为防 DNS 泄露的 `redir-host` + TPROXY 运行配置。
- **节点测速与控制中心磁贴**：支持策略组查看、单节点/全组延迟测速、实时流量统计，以及 Android 快速设置（QS Tile）一键开关。

## 项目结构

```text
tproxy-meta/
├── module/          # Root 守护模块 (KernelSU / Magisk / APatch)
│   ├── service.sh   # 开机自启与 watchdog 守护进程
│   ├── lib.sh       # TPROXY / iptables / DNS / Wi-Fi SSID 检测核心库
│   ├── ctl.sh       # 供 App 通过 su 调用的同步控制 CLI
│   ├── action.sh    # Root 管理器快捷状态查看脚本
│   └── customize.sh # 模块刷入权限初始化脚本
├── android/         # Android 控制端 App (Kotlin + Jetpack Compose)
└── scripts/         # 模块打包脚本
```

## 快速安装

### 1. 刷入 Root 模块

1. 准备 `arm64-v8a` 架构的 [mihomo](https://github.com/MetaCubeX/mihomo/releases) 可执行文件。
2. 使用打包脚本生成可刷入模块：
   ```bash
   ./scripts/build_module.sh /path/to/mihomo-android-arm64
   ```
3. 在 KernelSU / Magisk / APatch 管理器中刷入生成的 `dist/TProxyMeta-module-v*.zip` 并重启手机。

### 2. 安装控制端 App

```bash
cd android
./gradlew assembleRelease
```

安装生成的 APK 后，在 Root 管理器中授予 `TProxy Meta`（`io.github.igngserver.tproxymeta`）Root 权限，即可在 App 中导入订阅/配置并启用透明代理。

> **发布签名配置（可选）**：如需使用自定义签名构建 Release APK，可通过环境变量 `SIGNING_STORE_FILE`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD` 或在 `android/local.properties` 中配置对应的 `signing.*` 属性；未配置时自动回退为 debug 签名。

## 技术原理简述

- Mihomo 进程以 `uid=0, gid=23333` 启动：保留 `CAP_NET_ADMIN` 用于 `TPROXY`，同时 `iptables -m owner --gid-owner 23333` 100% 豁免内核自身发出的流量，避免回环。
- 使用 `fwmark 0x200000`（bit 21），避开 Android `netd` 路由标记位段。
- DNS 请求通过 `nat OUTPUT REDIRECT` 转发至 Mihomo 内置 `redir-host` DNS（`:1053`），避免 `fake-ip` 对黑名单应用与其他 VPN 的干扰；IPv6 外网流量通过 `ip6tables REJECT` 快速回落至 IPv4 TPROXY，同时保留局域网与 ULA（`fc00::/7`）。

## License

本项目采用 [GNU General Public License v3.0](LICENSE) 开源协议。
