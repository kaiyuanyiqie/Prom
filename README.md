# Prom

[中文](#中文) | [English](#english)

---

## 中文

**连上之后，还能顺手带朋友一起上网的代理客户端。**

Prom 这个名字取自 Prometheus（普罗米修斯）——希腊神话里，他把火带给人间，让每个人都能用到火；这个应用想做的是一样的事：把你的网络像火一样，分享给身边的人。

Prom 是一个开源、免费的安卓客户端：导入订阅、点一下连接、开始上网。界面干净简单，没有复杂的设置，也没有看不懂的词。更完整的产品介绍见 [INTRO.md](INTRO.md)。

### 功能

- **一键连接**：导入订阅后点一下大按钮就连上，节点延迟自动测、自动选最快的。
- **分享给朋友**：连上之后打开「分享」，再打开手机热点，朋友就能和你一起上网。分享入口是开在热点网关上的一个 mixed 代理（HTTP + SOCKS5 同端口 10809，无账密——热点密码就是门槛）。
- **两种加入方式**：朋友也装了 Prom，扫一下分享码就加入（加入前会先确认对方的分享连不连得上）；没装也没关系，照着分享页上的地址和端口，在系统 WiFi 代理设置里填一次就行。
- **主流协议**：vless / vmess / trojan / shadowsocks / hysteria / hysteria2 / tuic / wireguard / anytls 等，由 sing-box 内核提供支持；支持订阅链接、单节点链接、sing-box JSON 配置与扫码导入。
- **节点管理**：节点可长按删除；订阅有独立管理页（刷新 / 删除 / 删除全部），多个订阅按来源合并，互不覆盖。
- **主题配色**：多套成套配色（含深青夜间），在关于页切换。
- **连接自检**：连上后自动分三步验网（底层 DNS → 隧道 DNS → 隧道真实请求），出问题直接在主界面写明卡在哪一步。

### 工作原理

- 内核是 [sing-box](https://github.com/SagerNet/sing-box)（v1.14.8），以 libbox.aar 的形式随仓库提供（arm64-v8a）。
- 自连模式：App 建立 TUN VPN，流量经 sing-box 按你导入的节点出站；DNS 用远程加密 DNS 经隧道解析、本地 DNS 只作引导。
- 分享模式：在同一个核心里额外开一个监听在热点网关地址上的 mixed 入站，朋友的流量借道你当前的隧道出网；分享地址在开启分享的那一刻检测并冻结，关掉分享入口立即停。
- 加入模式：扫码拿到对方的地址和端口后，App 建一条 TUN，唯一出站是对方热点上的 HTTP 代理。
- Prom 只是一个客户端工具，**本身不提供任何节点或网络服务**，请配合你自己的订阅使用。

### 构建

环境：JDK 17 或 21、Android SDK（compileSdk 37）、Gradle 用仓库自带的 wrapper。

```bash
./gradlew :app:assembleDebug
```

- `app/libs/libbox.aar` 已随仓库提供（arm64-v8a 单 ABI），克隆下来即可构建，不必先编内核。
- 想自己重编内核：见 `native-build/build-libbox.sh`（需要 Go、Android NDK 与 sagernet 的 gomobile 分支，脚本会自己拉取 sing-box v1.14.8 源码）。`native-build/sample-*.json` 是各协议的配置形状样例，可用官方 sing-box CLI 的 `check` 命令验证。
- **签名**：debug 构建默认用你本机的调试签名即可。原项目内部使用一把工程内固定的调试密钥以保证升级签名稳定，该密钥不随仓库发布；如需同样的效果，把你自己的 keystore 放进 `keystore/` 并在 `app/build.gradle.kts` 里恢复 `signingConfigs.pinned` 的引用即可。

### 远程配置（可选）

App 支持一份远程 JSON 配置（公告、关于页附加内容、赞助名单，三块各自独立开关，**默认全关**，拉不到配置时按全关处理、界面不留痕迹）。配置地址是 `app/src/main/java/org/freeway/share/core/RemoteConfig.kt` 里的 `CONFIG_URL` 常量——**用之前请换成你自己托管的地址**（建议放在 GitHub 这类独立托管上，不要放在业务服务器上）。

### 作者

Zane · zanecoolcool@gmail.com

### 许可证

GPL-3.0，见 [LICENSE](LICENSE)。内核 sing-box 同为 GPL-3.0 开源软件（SagerNet/sing-box）。

---

## English

**A proxy client that, once you’re connected, lets you bring your friends online with you.**

Prom is named after Prometheus — in Greek mythology he brought fire to humankind, so that everyone could use it. This app wants to do the same kind of thing: take your network and share it, like fire, with the people around you.

Prom is an open-source, free Android client: import a subscription, tap once to connect, and you’re online. The interface is clean and simple — no complicated settings, no jargon. For a fuller product introduction, see [INTRO.md](INTRO.md).

### Features

- **One-tap connect**: after importing a subscription, tap the big button to connect. Node latency is measured automatically and the fastest node is picked for you.
- **Share with friends**: once connected, turn on “Share” and switch on your phone’s hotspot, and your friends can get online together with you. The share entry point is a mixed proxy listening on the hotspot gateway address (HTTP + SOCKS5 on the same port, 10809, with no credentials — the hotspot password is the gate).
- **Two ways to join**: if a friend also has Prom, they scan your share code to join (the app first checks that your share is actually reachable); if they don’t, they can simply copy the address and port from your share page into their system Wi-Fi proxy settings once.
- **Mainstream protocols**: vless / vmess / trojan / shadowsocks / hysteria / hysteria2 / tuic / wireguard / anytls and more, powered by the sing-box core; supports subscription links, single-node links, sing-box JSON configs, and QR-code import.
- **Node management**: long-press a node to delete it; subscriptions have their own management page (refresh / delete / delete all), and multiple subscriptions are merged by source without overwriting each other.
- **Theme colors**: several matched color schemes (including Midnight Teal), switchable on the About page.
- **Connection self-check**: after connecting, the app automatically verifies the network in three steps (underlying DNS → tunnel DNS → a real request through the tunnel) and, if something is wrong, states right on the main screen exactly which step it got stuck on.

### How it works

- The core is [sing-box](https://github.com/SagerNet/sing-box) (v1.14.8), shipped in this repository as libbox.aar (arm64-v8a).
- Self-connect mode: the app establishes a TUN VPN, and traffic exits through the nodes you imported, via sing-box; DNS is resolved through the tunnel with a remote encrypted DNS, with local DNS used only for bootstrapping.
- Share mode: within the same core, an extra mixed inbound listens on the hotspot gateway address, and your friends’ traffic rides out through your current tunnel; the share address is detected and frozen at the moment sharing is turned on, and switching the share entry off stops it immediately.
- Join mode: after scanning a code to get the other person’s address and port, the app builds a TUN whose only outbound is the HTTP proxy on their hotspot.
- Prom is only a client tool — **it provides no nodes or network services itself** — so please use it with your own subscription.

### Building

Requirements: JDK 17 or 21, the Android SDK (compileSdk 37), and Gradle via the wrapper included in the repository.

```bash
./gradlew :app:assembleDebug
```

- `app/libs/libbox.aar` is included in the repository (single arm64-v8a ABI), so you can clone and build right away without compiling the core first.
- To rebuild the core yourself, see `native-build/build-libbox.sh` (requires Go, the Android NDK, and sagernet’s gomobile fork; the script fetches the sing-box v1.14.8 source itself). `native-build/sample-*.json` contains example config shapes for each protocol, which you can validate with the `check` command of the official sing-box CLI.
- **Signing**: for debug builds, your machine’s default debug signature is fine. The original project internally uses a fixed in-project debug key to keep upgrade signatures stable; that key is not published with this repository. For the same effect, place your own keystore in `keystore/` and restore the `signingConfigs.pinned` reference in `app/build.gradle.kts`.

### Remote configuration (optional)

The app supports a remote JSON configuration (announcements, extra About-page content, and a sponsor list — three blocks, each with its own switch, **all off by default**; if the config can’t be fetched, everything is treated as off and nothing shows in the UI). The config URL is the `CONFIG_URL` constant in `app/src/main/java/org/freeway/share/core/RemoteConfig.kt` — **before using it, replace it with an address you host yourself** (prefer independent hosting such as GitHub, not your business servers).

### Author

Zane · zanecoolcool@gmail.com

### License

GPL-3.0, see [LICENSE](LICENSE). The sing-box core is likewise GPL-3.0 open-source software (SagerNet/sing-box).
