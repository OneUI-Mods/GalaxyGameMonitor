[日本語](development.md) · [User guide](../README.en.md)

# Development

Run `./gradlew :app:testDebugUnitTest :app:lintRelease` with Android SDK 37.2 and JDK 21. To build a signed APK, place `storeFile`, `storePassword`, `keyAlias`, and `keyPassword` in `.signing/release.properties` and run `./gradlew :app:assembleRelease`.

The monitor display hook is scoped to Game Booster. On Adreno it reads the busy-time ratio from KGSL’s `gpubusy` counters. On Xclipse and Mali it reads Samsung’s `gpu_busy` or the usage reported by the corresponding GPU device.

CPU usage compares two per-core snapshots from `/proc/stat` and totals the deltas in busy time and elapsed time. If the file is unavailable, it tries Android’s hardware service. The optional peak-clock estimate also uses frequency residency and kernel CPU capacity weights. It uses the current clock when residency is unavailable and falls back to busy-time usage if peak normalization cannot be calculated. When no usage sample is available, the hook keeps the corresponding GOS value.

Reading and bypassing GOS ceilings requires the GOS scope (`com.samsung.android.game.gos`). The hook reads `GPUMaxFreq` in GOS requests to Samsung’s frequency service and removes it when bypassing. Game Booster uses Samsung’s game classification to control the GMU during games. The GMU root helper writes only KGSL’s `dcvs_tunables/target_fps`. It checks the firmware value during the game and restores the original raw value on exit or when its connection closes.

## Samsung device compatibility

Starting with Android 16 (API 36), the module checks the GOS frequency service signatures and resolves SDHMS hooks at runtime. GMU controls require both KGSL nodes for the target and effective FPS. If either is missing, the module ignores saved FPS overrides and leaves the GMU root helper stopped. Samsung’s `/sys/kernel/gpu/gpu_max_clock` reports a shared ceiling.

The [HYPER-HAL disassembly table](development.md#hyper-hal-の静的確認) covers seven arm64 firmware samples. All use ISehHyPer V2 transaction 2 with two signed integers in PID and slot order. Both manager libraries use the same Cantor pairing. The module checks the running service, mapped libraries, interface version, request table, and process identities before releasing individual untimed requests. A negative slot would release all requests for a PID, so the module rejects it. Success requires a fresh dump from the same HAL process with every targeted ID gone.
