# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](README.md) · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

Show measured CPU and GPU usage and per-game memory in Samsung Game Booster, and configure GPU, CPU, and NPU performance controls with a Vector module.

Install or update the latest stable release through [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Install and requirements

1. Install the signed APK for the stable release on a Galaxy device (`arm64-v8a`) running Android 16 (API 36) or later.
2. Enable the module in a version of Vector that supports libxposed API 102.
3. Select the scope for each feature you want to use. The module first loads in each scoped app the next time its process starts.

| Feature | Vector scope |
| --- | --- |
| System monitor and in-game settings | **Game Booster** |
| Read and bypass GOS GPU, CPU, and NPU caps | **Game Optimizing Service** |
| SDHMS GPU, CPU, and NPU temperature control and requested ceilings | **Samsung Device Health Manager** |

- Vector can hot-update apps where the module is already loaded.
- To restart Game Booster on its own, select **Reload Game Booster** in Galaxy Game Monitor (requires root).
- DexKit 2.3.1 dynamically resolves hook targets for each feature in each app and stores the results in a persistent cache. This works across device models and firmware builds. Only features whose required structure cannot be identified are skipped.

The system monitor and performance controls are available from Android 16 / One UI 8. The available settings and in-game shortcuts depend on the device drivers and the installed versions of Game Booster, GOS, and SDHMS.

The release APK targets Android 17 (`targetSdk` 37). R8 shrinks code and resources, excludes unnecessary metadata, limits ABI to `arm64-v8a`, and includes only the 10 supported locales to keep the APK lightweight. Runtime communication is also power-optimized: idle IPC is eliminated when no game is running, using lightweight session keep-alive notifications only during active gameplay.

## Crash protection (CrashGuard)

If SDHMS, GOS, or Game Booster repeatedly crashes just after startup, CrashGuard automatically pauses hooks only for the affected app.

Protection resets automatically when you update the module, the affected app, or the OS. To reset it manually, tap **Reset crash protection** on the **Crash protection** card in Galaxy Game Monitor. After a reset, hooks resume the next time the affected process starts.

## Open settings

| Where | How |
| --- | --- |
| Galaxy Game Monitor app | Edit the monitor layout or tap **Performance control** |
| In a game | **Game Booster settings → System monitor** or **Performance control** |
| Full Game Booster settings | Tap **Monitor** at the top |

## App appearance and licenses

- The app uses Material 3. On supported devices, use the **Material You** switch in the app to change colors instantly. Turn it on to match your wallpaper with Dynamic Color or off to use the default blue theme.
- Open **Open-source licenses** to see the app and its open-source libraries in a single full-screen list. Search by name, license, or ID and copy the text of any license.

## Supported languages

The app supports all 10 languages below. On Android 13 and later, you can also set the app language independently of the system language via Android’s per-app language settings (**Settings → Apps → Galaxy Game Monitor → Language**).

- English (`en`)
- Japanese (`ja`)
- Korean (`ko`)
- Simplified Chinese (`zh-CN`)
- Traditional Chinese (`zh-TW`)
- Russian (`ru`)
- Portuguese (Brazil) (`pt-BR`)
- Indonesian (`id`)
- Turkish (`tr`)
- Spanish (`es`)

## System monitor

- Choose which metrics to show. Available metrics include FPS, CPU and GPU usage, GPU clock, system and game memory, and battery level, temperature, and power. GPU support includes Adreno, Xclipse, and Mali. Available readings vary by device.
- **BAT W** shows power computed from battery voltage and current. Positive values indicate discharge and negative values indicate charging. While plugged in, this reading covers power flowing into or out of the battery.
- Reorder items and choose 1–9 items per row (four by default). CPU and GPU usage can also be shown relative to peak clock speed.
- Turn off **Show in screenshots and screen recordings** to keep the monitor visible on the device and hide it from captures.
- Game memory (PSS, in GiB) requires root access for Galaxy Game Monitor.

## Performance control

| Setting or reading | What it does |
| --- | --- |
| **Bypass GOS GPU / CPU / NPU caps** | Individually filters GOS GPU clock, CPU clock, and NPU state ceiling requests during games. |
| **Keep SDHMS temperature control in games** | Available separately for GPU, CPU, and NPU. Turns on automatically when you enable the corresponding GOS bypass, and can be turned off manually. Restoring the GOS cap also turns this setting off. |
| **GPU / CPU / NPU limits** | Shows GOS and SDHMS requested limits alongside the effective or shared limit (and current NPU limit level). |
| **GPU governor target** | On supported Adreno devices, choose System default, 60 FPS, or 120 FPS. Changing the target requires root access. |

- SDHMS renews each GPU, CPU, and NPU ceiling request while it holds the limit. Each request expires 30 seconds after the last renewal.
- With root access, Galaxy Game Monitor checks for and clears frequency caps left by terminated SDHMS or GOS processes when SDHMS connects.

## Development and license

For build instructions and internals, see the [developer guide](docs/development.en.md) ([日本語](docs/development.md)). Report bugs via [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues).

Released under the [MIT License](LICENSE). This is not an official Samsung app.

[OneUI Mods app catalog](https://github.com/OneUI-Mods)

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
