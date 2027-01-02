# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

在三星遊戲加速器（Game Booster）中顯示實測 CPU／GPU 使用率與遊戲記憶體用量，並新增 GPU／CPU／NPU 效能控制的 Vector 模組。

最新穩定版可從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest) 安裝與更新。

## 安裝與系統需求

1. 於 Android 16（API 36）以上的 64 位元 ARM（`arm64-v8a`）Galaxy 裝置安裝穩定版已簽章 APK。
2. 於支援 libxposed API 102 的 Vector 中啟用模組。
3. 依需求勾選對應的作用範圍；首次載入將於目標程序下次啟動時生效。

| 使用功能 | Vector 作用範圍 |
| --- | --- |
| 系統監控與遊戲內設定 | **Game Booster** |
| 檢視並解除 GOS 的 GPU／CPU／NPU 上限 | **Game Optimizing Service** |
| SDHMS 的 GPU／CPU／NPU 溫控與請求上限顯示 | **Samsung Device Health Manager** |

- 已載入的目標支援 Vector 熱更新。
- 單獨重啟遊戲加速器可使用應用程式內的**重新載入遊戲加速器**（需要 root）。
- 透過 DexKit 2.3.1 動態解析各功能 Hook 目標並持久快取，不綁定特定機型或韌體；無法確認結構的功能會自動略過。

Android 16 / One UI 8 以上版本支援系統監控與效能控制。可用功能及遊戲內設定捷徑依裝置驅動程式和 Game Booster、GOS、SDHMS 版本而異。正式版 APK 以 Android 17（`targetSdk` 37）建置，僅保留 `arm64-v8a` 與 10 種語言、套用 R8 壓縮，並在非遊玩時實現零閒置 IPC 省電最佳化。

## 崩潰保護（CrashGuard）

當 SDHMS、GOS 或 Game Booster 啟動後反覆崩潰時，CrashGuard 僅會自動暫停受影響應用程式的 Hook。更新模組、目標應用程式或系統時自動重設，亦可於應用程式內的**崩潰保護 → 重設保護狀態**手動重設。

## 開啟設定

| 位置 | 方式 |
| --- | --- |
| Galaxy Game Monitor 應用程式 | 編輯監控項目配置，或點擊**效能控制** |
| 遊戲中 | **Game Booster 設定 → 系統監控** 或 **效能控制** |
| Game Booster 全螢幕設定 | 點擊頂部的**顯示項目** |

## 外觀與授權

- 採用 Material 3 設計，於支援裝置上可透過 **Material You** 開關即時切換桌布動態配色與標準藍色主題。
- **開源授權**提供全螢幕清單，可搜尋並複製本應用程式與第三方函式庫授權文字。

## 支援語言

本應用程式完整支援以下 10 種語言。在 Android 13 以上系統中，亦可透過系統原生的「應用程式語言」設定（設定 → 應用程式 → Galaxy Game Monitor → 語言）單獨指定顯示語言。

- 英文（`en`）
- 日文（`ja`）
- 韓文（`ko`）
- 簡體中文（`zh-CN`）
- 繁體中文（`zh-TW`）
- 俄文（`ru`）
- 葡萄牙文（巴西）（`pt-BR`）
- 印尼文（`id`）
- 土耳其文（`tr`）
- 西班牙文（`es`）

## 系統監控

- 可個別選擇顯示 FPS、CPU／GPU 使用率、GPU 時脈、系統與遊戲記憶體、電池電量／溫度／功率（支援 Adreno、Xclipse、Mali，可用項目依裝置而異）。
- **BAT W** 依電池電壓與電流計算淨功率，正值為放電、負值為充電，充電時同樣反映進出電池的淨功率。
- 可調整排序、每列項目數（1–9，預設 4）以及 CPU／GPU 依最高時脈基準顯示。
- 關閉**於截圖與螢幕錄影中顯示**可在螢幕上維持顯示並從擷取畫面中隱藏。
- 顯示遊戲記憶體用量（PSS，GiB）需要授予 Galaxy Game Monitor root 權限。

## 效能控制

| 設定或數值 | 說明 |
| --- | --- |
| **解除 GOS GPU / CPU / NPU 上限** | 分別過濾遊戲期間 GOS 的 GPU 時脈、CPU 時脈與 NPU 狀態上限請求。 |
| **遊戲中維持 SDHMS 一般溫控** | 可依 GPU／CPU／NPU 分別設定；開啟對應 GOS 解除時自動啟用，也可手動關閉。 |
| **GPU / CPU / NPU 上限顯示** | 分別呈現 GOS 與 SDHMS 請求上限及實際生效／共用上限（NPU 顯示目前限制等級）。 |
| **GMU 目標 FPS** | 於支援的 Adreno 裝置可選系統預設、60 FPS 或 120 FPS（需要 root）。 |

- SDHMS 維持上限期間會持續更新請求，停止更新 30 秒後過期。具備 root 權限時，SDHMS 連線會自動清除已結束 SDHMS／GOS 程序殘留的頻率上限。

## 開發者資訊與授權

建置與內部說明請見[開發者指南（英文）](development.en.md)或[日文版](development.md)。回報問題請至 [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues)。

本應用程式依 [MIT 授權](../LICENSE) 釋出，並非三星官方應用程式。

[OneUI Mods 應用程式目錄](https://github.com/OneUI-Mods)

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
