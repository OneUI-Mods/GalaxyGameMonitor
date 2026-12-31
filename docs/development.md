[English](development.en.md) · [利用ガイド](../README.md)

# 開発

Android SDK 37.2とJDK 21で `./gradlew :app:testDebugUnitTest :app:lintRelease` を実行します。署名済みAPKは `.signing/release.properties` に `storeFile`、`storePassword`、`keyAlias`、`keyPassword` を置き、`./gradlew :app:assembleRelease` で生成します。

モニター表示フックの適用範囲はゲームブースターです。AdrenoではKGSLの `gpubusy` の時間比を使います。XclipseとMaliではSamsungの `gpu_busy`、または対応するGPUデバイスが公開する使用率を使います。

CPUは `/proc/stat` のコア別カウンターを2回読み、稼働時間と全時間の差分を合計します。読めない端末では、Androidのハードウェアサービスが公開するカウンターを試します。最大クロック換算では、周波数別の滞在時間とカーネルのコア性能重みも使います。滞在時間を読めない場合は現在のクロック、換算に必要な値がそろわない場合は稼働時間ベースの値を使います。使用率を計測できない項目はGOSの値を維持します。

GOS上限の取得と解除にはGOS（`com.samsung.android.game.gos`）のスコープが必要です。フックはSamsungの周波数サービスに向かうGOSの要求から `GPUMaxFreq` を取得し、解除中は要求から除きます。Game Booster側はSamsungのゲーム分類からゲーム中かを確認してGMUを制御します。GMUのrootヘルパーが書き込むのはKGSLの `dcvs_tunables/target_fps` です。ゲーム中にファームウェア側の実効値を確認し、ゲーム終了時や接続終了時に元の設定値を復元します。

## Samsung 端末の互換性

Android 16（API 36）から、GOS の周波数サービスの引数と SDHMS のフック対象を実行時に検証します。GMU は KGSL の `gmu/dcvs_tunables/target_fps` と `gmu/dcvs/dcvs_tunables_cur` を両方確認できる場合だけ表示します。片方でも欠けると保存済みの目標 FPS は無効になり、GMU の root ヘルパーも起動しません。Samsung 共通の `/sys/kernel/gpu/gpu_max_clock` は共有上限として扱います。

### HYPER-HAL の静的確認

7 組の arm64 バイナリを NDK の `llvm-objdump -d -C` と `llvm-readelf -dWsC` で確認しました。表の数値は各 ELF 内の仮想アドレス（16 進数）です。アプリはこれらのアドレスを使用しません。

| 標本 | NDK の transaction 2 での readInt32（PID / slot） | サービスの EnqueueMsg 呼び出し | 管理ライブラリ | release(int, int) 先頭 | ID 計算の madd |
| --- | --- | --- | --- | --- | --- |
| s26u-koo-bzl5 | 86b8 / 86c8 | 45d8 | libSamsungHyper.so | 400a0 | 40118 |
| s26-ultra-bzk6 | 86b8 / 86c8 | 45d8 | libSamsungHyper.so | 400a0 | 40118 |
| s26-exynos2600-bzl5 | 8280 / 8290 | 4574 | libSamsungHyper.so | 405d0 | 40648 |
| s26-a16 | 86b8 / 86c8 | 45d8 | libSamsungHyper.so | 3fe38 | 3feb0 |
| s25 | 8298 / 82ac | 45b0 | libSamsungHyper.so | 40ed8 | 40f50 |
| fold8u | 86b8 / 86c8 | 45d8 | libSamsungHyper.so | 400a0 | 40118 |
| a55-exynos-a16 | 10414 / 10428 | 1053c | libhyper.so | 50830 | 508a8 |

- 全標本が `vendor.samsung.hardware.hyper-V2-ndk.so` を使用します。`AIBinder_Class_define` に渡される受信関数で transaction 2 の分岐を追うと、2 回の `AParcel_readInt32` の結果が順に w1 と w2 に入り、仮想関数表の +0x38 が呼ばれます。A55 はジャンプテーブルの 2 番目（0x10174 + 0xa4 × 4）から 0x10404 に分岐します。送信側の `BpSehHyPer::release` でも同じ順序と番号を確認しました。
- サービスはこの 2 値を順にキューへ入れ、`HyPerManager_ProcessCB` が `RequestManager::release(int, int)` に渡します。`s = pid + slot` とすると取得時も個別解放時も `REQID = s × (s + 1) / 2 + slot` です。S25 と A55 では符号補正の命令列が異なります。負の slot は PID 単位の全件解放になるため禁止し、乗算が符号付き 32 ビットの範囲を超える場合も中止します。単一引数の `release(int)` はこの経路では使いません。
- 実行時はサービスの所有 PID を確認し、HyPerDump の平文または Base64 から先頭の現行要求表だけを解析します。対象は終了済みの SDHMS / GOS による無期限の要求です。全候補の ID を逆算・再計算してから、実プロセスのメモリマップで V2 と管理ライブラリを確認し、`getInterfaceVersion`（16777215）が 2 の場合だけ解放へ進みます。
- 解放直前にも SDHMS と HAL の PID、サービスの所有 PID、旧 PID の不在を確認します。再ダンプで HAL の PID が変わった場合や、期限・所有者を問わず同じ ID が残った場合は成功としません。静的確認では各端末の実際の root 権限、SELinux によるアクセス可否、キュー反映までは検証できません。
