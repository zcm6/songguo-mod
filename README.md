# 松果 SONG 专属版（songguo-mod）

> [!IMPORTANT]
> **本项目是 [SongTuT666/Songguo-SONG](https://github.com/SongTuT666/Songguo-SONG)（松果 SONG）的个人魔改版（Fork / Mod）**，并非上游官方发布。
> 界面、播放核心、多音源与沉浸舞台等绝大部分能力均来自上游项目，本仓库在其基础上增加了「专属音源账号」「多源无损下载」「可共存安装」「独立更新渠道」等个人向功能，并持续同步上游版本。
> 原版相关问题请优先前往 [上游仓库](https://github.com/SongTuT666/Songguo-SONG) 反馈；魔改功能相关问题请在 [本仓库 Issues](https://github.com/zcm6/songguo-mod/issues) 反馈。

基于 Kotlin、Jetpack Compose、Backdrop 实时液态玻璃与 Media3 构建的 Android 原生多音源音乐播放器，支持 Android 8.0（API 26）及以上系统。

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)](#下载与安装)
[![Release](https://img.shields.io/badge/Release-v1.0.38--mod1-FF6B4A.svg)](https://github.com/zcm6/songguo-mod/releases)
[![Upstream](https://img.shields.io/badge/Upstream-Songguo--SONG%20v1.0.38-8A6CFF.svg)](https://github.com/SongTuT666/Songguo-SONG)

---

## 重要声明与收费防骗提示

使用或研究本仓库代码前，请先阅读以下说明：

1. **仅供学习与技术交流**：本仓库及程序为个人开源魔改项目，仅用于学习与技术交流，不是任何音乐平台的官方客户端，也不隶属于任何音乐平台或公司，同样不代表上游作者立场。
2. **不提供音频资源**：本项目不存储、不提供、不分发任何音频文件或曲库资源。
3. **不破解会员与付费限制**：本软件不内置任何破解会员、绕过付费、DRM 解密或盗版下载功能。播放、下载、歌单、收藏与歌词均依赖**你本人的平台账号权益**或本地音频文件，下载会严格拦截 30 秒试听片段与加密 / DRM 音频流。请遵守各平台的服务条款与版权规则，下载内容仅限个人学习与欣赏。
4. **全部数据仅存本机**：账号会话（含专属音源账号，经 Android Keystore 加密）、聆听记录、歌单收藏与个人设置均仅保存在本地设备，本项目不搭建任何收集用户数据的远程服务器，源码与安装包中不含任何私有账号凭据。
5. **免费开源 · 防骗提示**：本项目与上游项目均基于 GNU GPL-3.0 协议完全免费开源，**没有任何付费版、VIP 破解版、激活码或付费群**。任何收费售卖、打包倒卖、付费解锁或假借本项目名义收费的行为均非本人所为，请勿上当受骗。

---

## 魔改功能（相对上游新增）

以下功能为本仓库独有，上游原版不包含：

### 🔑 专属音源账号（播放与个人数据解耦）

- 在「设置 → 专属音源与下载」中可分别登录 **专属网易云 / 专属 QQ 音乐 / 专属汽水音乐** 账号，三行总览卡统一管理。
- 专属账号**仅负责在线播放直链解析、音质切换、下载与沉浸舞台音频分析**；日推、歌单、红心、评论、听歌记录等个人数据仍 100% 走你的主账号，互不串号。
- 支持扫码登录（网易云可保存 / 分享二维码，QQ 支持 QQ / 微信双码）与手动 Cookie 导入，支持刷新与退出；凭据经 Android Keystore AES-GCM 独立加密存储，不会进入备份文件。
- 开启后播放页音质选择依据专属账号的会员权益判定，不再被非会员主账号锁灰；相邻曲目预缓冲与沉浸舞台预分析与原版体验一致。

### 💾 多源 ECHO 规范无损下载

- 支持 **网易云音乐 / QQ 音乐 / 汽水音乐** 单曲、歌单、歌手、专辑及长按多选批量下载，全站 7 处下载入口统一可用。
- **零重编码封包**：音频帧逐字节直拷，仅重写元数据——FLAC 写入 Vorbis Comment + 单张 PICTURE 封面，MP3 写入 ID3v2.3 + APIC，M4A 写入 MP4 `ilst` 标签与 `covr` 封面（自动修正 `stco` / `co64` 偏移，拒绝 DRM / 分片 MP4）。
- **封面标准化**：最长边 ≤ 500px 的非渐进式基线 RGB JPEG，兼容各类 HiFi 播放器；文件名统一为 `歌名 - 歌手.扩展名`。
- 下载时可自由选择目标音质（按音源分别记忆默认档位，缺档自动顺延至最高可用音质），内置便携 HiFi（如雪漫天 ECHO）音质推荐标注；混合来源批量下载会自动映射音质并提示跳过不支持的曲目。
- 默认保存到公开目录 `Music/松果SONG/`，也可通过系统 SAF 自由选择任意文件夹（含 OTG / TF 卡）；仅在存在同名文件时才询问覆盖 / 跳过。
- 并发 3 路、前台服务通知进度，息屏 / 切后台不中断；内置下载管理页，可追踪已删除或被覆盖的文件。

### 📦 共存安装与独立更新渠道

- 包名为 `com.songguomusic.app.mod`，桌面名「松果SONG 专属版」，可与上游原版**同时安装、互不覆盖**。
- 应用内更新指向本仓库 [GitHub Releases](https://github.com/zcm6/songguo-mod/releases)，兼容 `-modN` 版本号并校验本仓库签名证书；备用下载为 [蓝奏云](https://lanzouw.com/b01jtmjx0f)（提取码 `ljhzcm999`，应用内点击自动复制）。
- 发版通过 GitHub Actions 在推送 `v*` Tag 时自动构建、跑单测、签名并发布 Release。

### 🎛️ 其他调整

- 设置页开关样式保留 v1.0.36 主题配色。
- 在同步上游的同时对双播放器、音频焦点、中断续播、音质切换、分页加载等做了额外的稳定性加固与单元测试覆盖。

---

## 继承自上游的主要功能

以下功能来自上游 [Songguo-SONG](https://github.com/SongTuT666/Songguo-SONG)，本仓库完整保留并持续同步（当前同步至 **v1.0.38**）：

- **实时液态玻璃界面**：底栏、迷你播放条、搜索胶囊、顶栏圆钮与歌曲菜单均采用实时折射玻璃效果，适配高刷屏滑动。
- **多音源播放**：网易云音乐、QQ 音乐、酷狗、波点、汽水音乐与本地音乐等；支持 A/B 交叉淡入淡出、AutoMix 过渡风格与三档刷新率设置。
- **四页导航 + 单账号切换圆钮**：主页、音乐库、藏馆、设置四页左右滑切；切换浏览音源不会打断当前播放。
- **智能混音（实验性）**：支持本地音乐和网易云音乐，可在「设置 → 播放与搜索 → 音乐过渡」中选择「智能」，效果因曲目而异。
- **每日推荐 3D CD 唱片架**：左右滑动翻阅 3D 专辑唱片，上滑查看歌曲列表。
- **歌单封面拼图背景**：歌单、榜单与歌手页顶部呈现封面拼图波浪入场；支持歌单内搜索与定位当前播放。
- **沉浸舞台与逐字歌词**：由本地 PCM 音频驱动粒子舞台与 120Hz 平滑逐字歌词。
- **时光藏馆**：10 周封面日历墙与聆听曲线，可查看任意一天的曲目并切换「分钟 / 首数」统计。
- **开放插件管理**：可按 MyGo 云音乐插件规范自行导入插件（本仓库与安装包**不内置**任何第三方插件）。
- **本地加密备份与恢复**、**首次分页面操作引导**等。

---

## 下载与安装

前往本仓库 [Releases](https://github.com/zcm6/songguo-mod/releases) 页面下载最新安装包（当前版本 `v1.0.38-mod1`，最低要求 Android 8.0 / API 26），或使用上文的蓝奏云备用地址。

- 本魔改版使用独立签名与独立包名，**不能覆盖安装上游原版，也不会被上游更新覆盖**，两者可以共存。
- 公开安装包不含任何私有账号凭据、不预装第三方插件、不含广告或统计 SDK。
- 想使用上游原版，请前往 [Songguo-SONG Releases](https://github.com/SongTuT666/Songguo-SONG/releases)。

---

## 本地构建

本仓库为标准 Android Gradle 工程（JDK 21、AGP 9.x、Kotlin 2.x），无需私有配置即可编译 Debug 包：

```bash
# 在仓库根目录创建 local.properties 指定本地 Android SDK 路径（或用 Android Studio 打开自动生成）
# sdk.dir=/path/to/Android/Sdk

# 运行单元测试（M4A 标签相关测试需要系统 PATH 中有 ffmpeg）
./gradlew :app:testDebugUnitTest

# 编译 Debug 安装包
./gradlew :app:assembleDebug
```

如需自行签名构建 Release 包，可在本地创建 `.private/signing/keystore.properties`（已被 `.gitignore` 忽略，请勿提交）：

```properties
storeFile=your-release.keystore
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

随后运行 `./gradlew :app:assembleRelease`。

> [!NOTE]
> 自行签名的安装包与本仓库 Release 签名不同，应用内更新会因证书校验不一致而拒绝安装，请自行管理更新。

---

## 与上游的关系

- **上游项目**：[SongTuT666/Songguo-SONG](https://github.com/SongTuT666/Songguo-SONG)，感谢原作者的开源与付出。
- **版本号规则**：`<上游版本>-mod<N>`，例如 `1.0.38-mod1` 表示基于上游 v1.0.38 的第 1 个魔改版本。
- **同步方式**：定期合并上游新版本，在保留全部魔改功能的前提下吸收上游的新功能与修复。
- 本仓库的魔改代码同样以 GPL-3.0 开源，欢迎上游或其他开发者参考与取用。

---

## 开源引用与致谢

完整第三方许可与声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)：

- **原版松果 SONG**：[SongTuT666/Songguo-SONG](https://github.com/SongTuT666/Songguo-SONG)（GPL-3.0），本项目的全部基础。
- **沉浸页视觉与逐字歌词**：引用并适配自 **[Mineradio](https://github.com/XxHuberrr/Mineradio)**（GPL-3.0-only），保留完整上游声明与许可证（见 `app/src/main/assets/emily/licenses/`）。
- **插件管理体系**：引用并兼容 **MyGo 云音乐** 插件规范与运行时接口，由上游提供独立 Android 宿主实现；本仓库与公开包不捆绑任何第三方平台插件。
- **实时液态玻璃**：基于 [Kyant0/Backdrop](https://github.com/Kyant0/AndroidLiquidGlass) 与 `Shapes`（Apache-2.0）。
- **基础组件**：AndroidX Media3 (ExoPlayer)、Jetpack Compose、Coil 3、OkHttp、Retrofit、Room、Hilt、DataStore、Three.js (MIT)、music-tempo (MIT)、ZXing、OpenCC4J 等。

---

## 开源协议

本项目继承上游，基于 **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)** 开源发布。

任何基于本项目的修改、二次封装或分发（含换皮、重新打包）均须遵守 GPL-3.0 协议：必须同样以 GPL-3.0 协议公开修改后的完整源码，并保留上游与本仓库的原始版权声明及全部第三方归属说明，禁止违背 GPL-3.0 义务闭源售卖。
