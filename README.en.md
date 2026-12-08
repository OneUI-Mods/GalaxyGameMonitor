[日本語](README.md) · [Development](docs/development.en.md)

# Galaxy Game Monitor

Show measured CPU and GPU usage and per-game memory in Samsung Game Booster, and configure GPU, CPU, and NPU performance controls.

[Download the latest release](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)

## Install

1. Install the signed APK from the release page on a Galaxy running Android 16 or later.
2. Enable the module in Vector or another framework that supports libxposed API 102.
3. Select the scope for each feature you want to use. The module first loads in each scoped app the next time its process starts.

| Feature | Vector scope |
| --- | --- |
| System monitor and in-game settings | **Game Booster** |
| Read and bypass GOS GPU, CPU, and NPU caps | **Game Optimizing Service** |
| SDHMS GPU, CPU, and NPU temperature control and requested ceilings | **Samsung Device Health Manager** |

- Vector can hot-update apps where the module is already loaded.
- To restart Game Booster on its own, select **Reload Game Booster** in Galaxy Game Monitor (requires root).
- Each feature dynamically resolves its targets per app and caches the results for reuse, rather than locking to specific device models or firmware builds. Features whose required structure cannot be matched safely skip applying.

Android 16 / One UI 8 supports the system monitor. Change the displayed items in the Galaxy Game Monitor app or the full-screen Game Booster settings. Performance controls and the in-game settings shortcut are available on Android 17 or later.

## Open settings

| Where | How |
| --- | --- |
| Galaxy Game Monitor app | Edit the monitor layout or tap **Performance control** |
| In a game | **Game Booster settings → System monitor** or **Performance control** |
| Full Game Booster settings | Tap **Monitor** at the top |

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
