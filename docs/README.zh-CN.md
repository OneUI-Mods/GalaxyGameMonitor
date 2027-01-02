# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

在三星游戏助推器（Game Booster）中显示实测 CPU/GPU 使用率与游戏内存占用，并提供 GPU/CPU/NPU 性能控制的 Vector 模块。

最新稳定版可通过 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest) 安装和更新。

## 安装与系统要求

1. 在运行 Android 16（API 36）及以上的 64 位 ARM（`arm64-v8a`）Galaxy 设备上安装稳定版已签名 APK。
2. 在支持 libxposed API 102 的 Vector 中启用模块。
3. 根据所需功能勾选对应作用域；首次加载将在目标进程下次启动时生效。

| 所需功能 | Vector 作用域 |
| --- | --- |
| 系统监控与游戏内设置 | **Game Booster** |
| 读取并解除 GOS 的 GPU/CPU/NPU 上限 | **Game Optimizing Service** |
| SDHMS 的 GPU/CPU/NPU 温控与请求上限显示 | **Samsung Device Health Manager** |

- 已加载的目标支持 Vector 热更新。
- 单独重启游戏助推器可在应用内点击**重载游戏助推器**（需要 root）。
- 使用 DexKit 2.3.1 动态解析各功能 Hook 目标并持久化缓存，不依赖固定机型或固件；无法确认结构的个别功能会自动跳过。

Android 16 / One UI 8 及以上版本支持系统监控和性能控制。可用功能和游戏内设置快捷入口取决于设备驱动以及 Game Booster、GOS 和 SDHMS 的版本。正式版 APK 以 Android 17（`targetSdk` 37）为目标构建，仅包含 `arm64-v8a` 与 10 种支持语言，启用 R8 压缩并在无游戏运行时实现零空闲 IPC 省电优化。

## 崩溃保护（CrashGuard）

当 SDHMS、GOS 或 Game Booster 启动后反复崩溃时，CrashGuard 仅自动暂停受影响应用的 Hook。更新模块、目标应用或系统时会自动重置，也可在应用内**崩溃保护 → 重置保护状态**手动重置。

## 打开设置

| 入口 | 方式 |
| --- | --- |
| Galaxy Game Monitor 应用 | 调整监控项布局，或点击**性能控制** |
| 游戏中 | **Game Booster 设置 → 系统监控** 或 **性能控制** |
| Game Booster 全屏设置 | 点击顶部的**显示项目** |

## 外观与许可证

- 采用 Material 3 设计，支持在支持的设备上通过 **Material You** 开关即时切换壁纸动态取色与标准蓝色主题。
- **开源许可证**全屏展示本应用与第三方库许可证，支持检索和复制文本。

## 支持语言

应用完整支持以下 10 种语言。在 Android 13 及以上系统中，还可通过系统“应用语言”设置（设置 → 应用 → Galaxy Game Monitor → 语言）单独指定本应用语言。

- 英语（`en`）
- 日语（`ja`）
- 韩语（`ko`）
- 简体中文（`zh-CN`）
- 繁体中文（`zh-TW`）
- 俄语（`ru`）
- 葡萄牙语（巴西）（`pt-BR`）
- 印度尼西亚语（`id`）
- 土耳其语（`tr`）
- 西班牙语（`es`）

## 系统监控

- 可单独勾选显示 FPS、CPU/GPU 使用率、GPU 频率、系统与游戏内存、电池电量/温度/功率（支持 Adreno、Xclipse、Mali，可用项因机型而异）。
- **BAT W** 由电池电压与电流计算得出，正值表示放电、负值表示充电，插电时同样反映进出电池的净功率。
- 支持自定义排序、每行显示项数（1–9，默认 4）以及 CPU/GPU 相对最高频率基准显示。
- 关闭**在截屏和录屏中显示**可在屏幕保留监控的同时将其从拍摄画面中隐藏。
- 显示游戏内存占用（PSS，GiB）需要授予 Galaxy Game Monitor root 权限。

## 性能控制

| 设置或读数 | 说明 |
| --- | --- |
| **解除 GOS GPU / CPU / NPU 上限** | 分别过滤游戏期间 GOS 发出的 GPU 频率、CPU 频率与 NPU 状态上限请求。 |
| **游戏中保持 SDHMS 常规温控** | 可按 GPU/CPU/NPU 独立设置；启用对应 GOS 解除时自动开启，亦可手动关闭。 |
| **GPU / CPU / NPU 上限显示** | 分别展示 GOS 与 SDHMS 请求上限及实际生效/共享上限（NPU 为当前限制级别）。 |
| **GMU 目标 FPS** | 在支持的 Adreno 设备上可选择系统默认、60 FPS 或 120 FPS（需要 root）。 |

- SDHMS 维持上限期间会持续续期请求，停止更新 30 秒后过期。具备 root 权限时，SDHMS 连接会自动清理已退出 SDHMS/GOS 进程残留的频率上限。

## 开发者信息与许可证

构建与架构详情请参阅[开发者指南（英语）](development.en.md)或[日语版](development.md)。问题反馈请提交至 [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues)。

本应用基于 [MIT 许可证](../LICENSE) 发布，并非三星官方应用。

[OneUI Mods 应用目录](https://github.com/OneUI-Mods)

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
