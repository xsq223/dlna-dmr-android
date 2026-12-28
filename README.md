# 虚拟 DLNA 接收端（DlnaDmr）

一个 Android 应用，在手机上模拟一台 **DLNA/UPnP MediaRenderer（DMR）接收端**。
投屏 App 能像发现真实电视一样搜到它并完成「推送媒体」，应用则**捕获投屏链接**、
判断该链接是公网可播还是内网地址，并支持一键复制——配合远端播放器即可实现
跨网投屏，无需远端加入任何虚拟局域网。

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

- **SSDP 响应器**：加入组播组 `239.255.255.250:1900`，响应 `M-SEARCH`，并周期发送
  `ssdp:alive` 通告，让投屏 App 能搜到本机。
- **内置 HTTP/SOAP 服务器**（纯自实现，零第三方依赖）：提供 `description.xml`、
  各服务 SCPD，并接收 `AVTransport` / `RenderingControl` / `ConnectionManager`
  的 SOAP 控制命令。
- **AVTransport 状态机**：响应 `SetAVTransportURI` / `Play` / `Pause` / `Stop` /
  `GetPositionInfo` / `GetTransportInfo` 等，维护播放状态。
- **URL 分类器**：判断捕获的地址是公网 IP / 内网 IP / 域名，给出可否远端播放的提示。
- **前台服务**：保活后台运行，通知栏常驻。

## 使用方法

1. 安装 APK，打开应用，点「启动虚拟接收端」。
2. 保持应用在前台/后台运行（通知栏常驻）。
3. 在投屏 App（如 B 站、腾讯/爱奇艺的「TV 投屏」、BubbleUPnP 等）里选择设备
   「虚拟DLNA接收端」进行投屏。
4. 应用主界面会显示捕获到的播放地址 + 类型判断，点「复制地址」即可粘贴到
   远端播放器。

> 注意：只有「推送媒体/投链接」模式才有播放地址；Miracast/AirPlay「镜像投屏」
> 没有地址可捕获。带 DRM 或防盗链的地址第三方播放器可能无法播放。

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
│   ├── MainActivity.java       # 主界面：启停、显示/复制 URL
│   ├── DmrService.java         # 前台服务
│   ├── SsdpResponder.java      # SSDP 发现响应
│   ├── UpnpHttpServer.java     # 轻量 HTTP/SOAP 服务器
│   ├── SoapHandler.java        # SOAP 动作处理
│   ├── DeviceDescription.java  # 设备描述模板填充
│   ├── AvTransportState.java   # 播放状态机
│   ├── UrlClassifier.java      # URL 公网/内网分类
│   ├── NetworkUtils.java       # 本机 IP/网卡选择
│   └── AppLog.java             # 日志
└── res/                        # 布局、主题、图标
```

## 构建说明

- 技术栈：Java + 平台原生 API，**零第三方依赖**（SSDP/HTTP/SOAP 全部自实现）。
- `compileSdk 34`，`minSdk 23`，`targetSdk 34`，AGP 8.2.2 / Gradle 8.5 / JDK 17。
- 常规环境（x86_64 Linux / macOS / Windows + Android Studio）直接
  `gradle assembleDebug` 即可。

### 在 arm64（如手机 Termux/proot）上构建的注意点

Android SDK 的 `aapt2` / `zipalign` 是 x86_64 二进制，arm64 上无法直接运行。本次构建
通过 **qemu 用户态模拟** 解决：

1. 安装 `qemu-user-static` 及 amd64 运行库（`libc6:amd64`、`libgcc-s1:amd64`）。
2. 编译一个 arm64 的「垫片」可执行文件，内部 `exec qemu-x86_64-static <真aapt2>`。
3. AGP 要求自定义 aapt2 路径**必须以 `aapt2` 结尾**（`endsWith(FN_AAPT2)` 校验），
   因此垫片放在 `…/aapt2-qemu/aapt2`。
4. `gradle.properties` 里设 `android.aapt2FromMavenOverride=<垫片路径>`。
5. `zipalign` 就地替换为 qemu 包装脚本。

复现该环境见构建脚本/笔记；正常 x86_64 机器无需这些步骤。