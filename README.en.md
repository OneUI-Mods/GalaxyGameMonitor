[日本語](README.md) · [Development](docs/development.en.md)

# Galaxy Game Monitor

Show measured CPU and GPU usage and per-game memory in Samsung Game Booster, and configure GPU, CPU, and NPU performance controls.

Install or update the stable release through [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Install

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
- DexKit dynamically resolves hook targets for each feature in each app and stores the results in a persistent cache. This works across device models and firmware builds. Only features whose required structure cannot be identified are skipped.

Android 16 / One UI 8 supports the system monitor. Change the displayed items in the Galaxy Game Monitor app or the full-screen Game Booster settings. Performance controls and the in-game settings shortcut are available on Android 17 or later.

The v0.4.47 release APK targets Android 17 (`targetSdk` 37). R8 shrinks the code and resources to reduce the APK size. The APK supports only `arm64-v8a` and includes language resources only for Japanese and English.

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
