# 虚拟 DLNA 接收端（DlnaDmr）

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/xsq223/dlna-dmr-android?label=release)](https://github.com/xsq223/dlna-dmr-android/releases)

一个 Android 应用，在手机上模拟一台可被投屏的 **DLNA/UPnP 接收设备（DMR）**。投屏 App（咪咕视频、BubbleUPnP 等）能像发现真实电视一样搜到它，应用则**捕获投屏链接**、判断公网/内网，便于在远端播放——远端无需加入任何虚拟局域网。

> **English (TL;DR):** An Android app that emulates a DLNA/UPnP MediaRenderer (DMR). Casting apps discover it like a real TV; the app captures the playback URL, classifies it as public or private, and lets you copy it for remote playback — no virtual LAN needed on the remote side. See the [English section](#english) below.

![应用界面](docs/screenshot.jpg)

## 功能特性

- 🔍 **SSDP 发现响应** —— 加入组播组并响应搜索，可被投屏 App 识别为 DLNA 接收设备
- 🎯 **捕获播放地址** —— 接收 `SetAVTransportURI`，提取真实播放链接
- 🏷️ **智能分类** —— 自动判断公网直链 / 内网地址 / 域名，并给出播放建议
- 🔄 **刷新检测** —— 一键探测地址是否仍有效（检测令牌是否过期）
- 🧹 **清空重投** —— 一键清空旧地址，回到等待状态
- 📋 **一键复制** —— 复制地址到剪贴板
- 💪 **稳定保活** —— WakeLock + 电池优化白名单 + 网络变化自动重新广播
- 🎨 **现代 Material 风格界面**

## 工作原理

```
投屏App ──SSDP发现 / SOAP控制──> 本应用(虚拟DMR)
                                     │  收到 SetAVTransportURI
                                     ▼
                              解析出播放地址 URL
                                     │
                       ┌─────────────┴─────────────┐
                       ▼                           ▼
                   公网直链                     内网地址
               复制到远端播放器            提示需 EasyTier/内网穿透
               (VLC/IINA/浏览器)
```

- **SSDP 响应器**：加入组播组 `239.255.255.250:1900`，响应 `M-SEARCH`，并周期发送 `ssdp:alive` 通告。
- **内置 HTTP/SOAP 服务器**（纯自实现，零第三方依赖）：提供设备描述与 SCPD，接收 AVTransport / RenderingControl / ConnectionManager 控制命令；请求体按字节精确读取，兼容含中文的 SOAP。
- **AVTransport 状态机**：响应播放控制与状态查询。
- **URL 分类器**：判断地址可否远端直接播放。

## 使用方法

1. 安装 APK（[从 Release 下载](https://github.com/xsq223/dlna-dmr-android/releases)），打开应用，点「启动虚拟接收端」。
2. 保持应用运行（通知栏常驻）。**投屏时请连接 Wi-Fi**——DLNA 依赖组播发现，移动数据不支持。
3. 在投屏 App 里选择设备「虚拟DLNA接收端」进行投屏。
4. 主界面会显示捕获到的播放地址 + 类型判断：
   - **公网直链**：点「复制地址」，粘贴到远端播放器（VLC / IINA / 浏览器）即可播放。
   - **内网地址**：远端无法直接访问，需 EasyTier / 内网穿透（应用会提示）。
5. 地址过期或想重投时，点「刷新」检测有效性，或点地址栏的「×」清空。

> 注意：只有「推送媒体/投链接」模式才有播放地址；Miracast / AirPlay「镜像投屏」没有地址可捕获。带 DRM 或防盗链的地址第三方播放器可能无法播放。

## 项目结构

```
app/src/main/
├── AndroidManifest.xml
├── assets/                     # 设备描述与 SCPD 模板（运行时填充 IP/端口/UDN）
│   ├── description.xml
│   ├── avtransport.xml
│   ├── renderingcontrol.xml
│   └── connectionmanager.xml
├── java/com/example/dlnadmr/
│   ├── MainActivity.java       # 主界面：启停、显示/复制/刷新/清空 URL
│   ├── DmrService.java         # 前台服务（WakeLock、网络监听保活）
│   ├── SsdpResponder.java      # SSDP 发现响应
│   ├── UpnpHttpServer.java     # 轻量 HTTP/SOAP 服务器（按字节读 body）
│   ├── SoapHandler.java        # SOAP 动作处理
│   ├── DeviceDescription.java  # 设备描述模板填充
│   ├── AvTransportState.java   # 播放状态机
│   ├── UrlClassifier.java      # URL 公网/内网分类
│   ├── NetworkUtils.java       # 本机 IP/网卡选择
│   └── AppLog.java             # 日志
└── res/                        # 布局、主题、图标、drawable
```

## 构建说明

- 技术栈：Java + 平台原生 API，**零第三方依赖**（SSDP/HTTP/SOAP 全部自实现）。
- `compileSdk 34`，`minSdk 23`，`targetSdk 34`，AGP 8.2.2 / Gradle 8.5 / JDK 17。
- 常规环境（x86_64 Linux / macOS / Windows + Android Studio）直接 `gradle assembleDebug` 即可。

### 在 arm64（如手机 Termux/proot）上构建

Android SDK 的 `aapt2` / `zipalign` 是 x86_64 二进制，arm64 上无法直接运行。可通过 **qemu 用户态模拟** 解决：

1. 安装 `qemu-user-static` 及 amd64 运行库（`libc6:amd64`、`libgcc-s1:amd64`）。
2. 编译一个 arm64「垫片」可执行文件，内部 `exec qemu-x86_64-static <真aapt2>`。
3. AGP 要求自定义 aapt2 路径**必须以 `aapt2` 结尾**，因此垫片放在 `…/aapt2-qemu/aapt2`。
4. `gradle.properties` 里设 `android.aapt2FromMavenOverride=<垫片路径>`。
5. `zipalign` 就地替换为 qemu 包装脚本。

## 许可证

[MIT](LICENSE) © 2026 xsq223

## English

**DlnaDmr** turns your Android phone into a virtual DLNA/UPnP MediaRenderer (DMR). When you cast from a video app (e.g., Migu Video, BubbleUPnP), the app appears as a casting target; once you play something, the app captures the underlying playback URL, tells you whether it's publicly reachable or a private/LAN address, and lets you copy it.

- **Public URL** → paste it into any player (VLC, IINA, browser) on the remote device. No virtual LAN needed.
- **Private/LAN URL** → you'll need EasyTier / a tunnel to reach it from outside.

**Casting requires Wi-Fi** (DLNA uses SSDP multicast, which mobile data doesn't support). A Wi-Fi connection without internet access works fine, since the casting happens on-device.

Download the latest APK from the [Releases page](https://github.com/xsq223/dlna-dmr-android/releases).