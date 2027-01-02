# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](README.md) · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

Samsung のゲームブースターに CPU・GPU の実測値やゲームのメモリ使用量を表示し、GPU・CPU・NPU のパフォーマンス制御を追加する Vector モジュールです。

最新の安定版は [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest) からインストール・更新できます。

## インストールと対応環境

1. Android 16（API 36）以降の Galaxy（`arm64-v8a`）に、安定版の署名済み APK をインストールします。
2. libxposed API 102 に対応した Vector でモジュールを有効にします。
3. 使いたい機能に合わせて適用範囲を選びます。初回は、追加したアプリのプロセスが次に起動すると反映されます。

| 使いたい機能 | Vector の適用範囲 |
| --- | --- |
| システムモニター・ゲーム内設定 | **Game Booster** |
| GOS の GPU・CPU・NPU 上限の表示・解除 | **Game Optimizing Service** |
| SDHMS の GPU・CPU・NPU 温度制御・要求上限の表示 | **Samsung Device Health Manager** |

- 読み込み済みの対象は Vector でホット更新できます。
- ゲームブースターだけを再起動するには、アプリの **ゲームブースターを再読み込み** を使います（root が必要）。
- DexKit 2.3.1 で対象アプリのフック先を機能ごとに動的に解決し、結果を永続キャッシュに保存します。特定の機種やファームウェアに依存せず、必要な構造を確認できない機能だけ適用を見送ります。

Android 16 / One UI 8 以降でシステムモニターとパフォーマンス制御を利用できます。設定画面の入口や使える機能は、Game Booster・GOS・SDHMS のバージョンと端末のドライバーによって異なります。

リリース APK は Android 17（`targetSdk` 37）を対象にビルドしています。R8 によるコード圧縮とリソース縮小に加え、対応 ABI を `arm64-v8a`、収録言語を対応 10 言語に絞り、不要なメタデータを除外して軽量化しています。また、非プレイ時（アイドル時）の不要な IPC をゼロ化し、ゲームプレイ中のみ最小限の生存通知を行う省電力設計を採用しています。

## クラッシュ保護（CrashGuard）

SDHMS・GOS・Game Booster のいずれかで起動直後のクラッシュが続くと、そのアプリのフックだけを自動で停止します。

モジュール・対象アプリ・OS のいずれかを更新すると、保護状態は自動でリセットされます。Galaxy Game Monitor アプリの **クラッシュ保護** カードで **保護状態をリセット** をタップすると、手動でもリセットできます。リセット後、対象プロセスの次回起動時にフックが再開されます。

## 設定を開く

| 場所 | 開き方 |
| --- | --- |
| Galaxy Game Monitor アプリ | モニターの表示を設定。または **パフォーマンス制御** をタップ |
| ゲーム中 | **Game Booster 設定 → システムモニター** または **パフォーマンス制御** |
| Game Booster の全画面設定 | 上部の **表示項目** |

## アプリの外観とライセンス

- アプリは Material 3 を採用しています。対応端末では、アプリ内の **Material You** スイッチをオンにすると壁紙に合わせた配色（Dynamic Color）、オフにすると標準のブルーテーマにすぐ切り替わります。
- **オープンソースライセンス** を開くと、アプリ本体とオープンソースライブラリをまとめた一覧が全画面で表示されます。名前・ライセンス・ID で検索でき、各ライセンスの本文をコピーできます。

## 対応言語

アプリは以下の全 10 言語に対応しています。Android 13 以降の OS 標準「アプリの言語」設定（設定 → アプリ → Galaxy Game Monitor → 言語）から、端末の言語とは別にアプリ単体の表示言語を切り替えられます。

- 英語（`en`）
- 日本語（`ja`）
- 韓国語（`ko`）
- 簡体字中国語（`zh-CN`）
- 繁体字中国語（`zh-TW`）
- ロシア語（`ru`）
- ポルトガル語（ブラジル）（`pt-BR`）
- インドネシア語（`id`）
- トルコ語（`tr`）
- スペイン語（`es`）

## システムモニター

- FPS、CPU・GPU 使用率、GPU クロック、端末とゲームのメモリ、バッテリー残量・温度・電力を個別に表示できます。GPU は Adreno・Xclipse・Mali に対応し、表示できる計測値は機種によって異なります。
- **BAT W** はバッテリーの電圧と電流から求めた電力です。プラスは放電、マイナスは充電を表します。給電中も、バッテリーに出入りする分を表示します。
- 項目の順番と 1 行あたりの項目数（1〜9、初期値 4）を変更できます。CPU・GPU は最大クロック基準での表示も選べます。
- **スクリーンショット・画面録画に表示** をオフにすると、端末上のモニターは表示したまま撮影結果から除外します。
- ゲームのメモリ使用量（PSS、GiB）の表示には、Galaxy Game Monitor への root 権限が必要です。

## パフォーマンス制御

| 設定・表示 | 動作 |
| --- | --- |
| **GOS の GPU・CPU・NPU 上限を解除** | ゲーム中の GOS による GPU クロック・CPU クロック・NPU 状態の上限要求を、それぞれ個別に除外します。 |
| **ゲーム中も SDHMS の通常温度制御を使う** | GPU・CPU・NPU ごとに設定できます。対応する GOS の上限解除をオンにすると自動で有効になり、手動でオフにもできます。GOS の上限制御に戻すと自動でオフになります。 |
| **GPU・CPU・NPU の上限表示** | GOS と SDHMS の要求上限と、実効／共有上限（NPU は現在制限レベル）を別々に表示します。 |
| **GMU の目標 FPS** | 対応する Adreno 端末で、システム既定・60 FPS・120 FPS を選べます。変更には root 権限が必要です。 |

- SDHMS は GPU・CPU・NPU の各上限を保持している間、要求を更新します。更新が止まると 30 秒で期限切れになります。
- root 権限がある場合は、SDHMS の接続時に、終了済みの SDHMS や GOS プロセスが残した周波数上限も確認して解除します。

## 開発者向け・ライセンス

ビルド手順や内部構成については [開発者向けガイド](docs/development.md)（[English](docs/development.en.md)）を参照してください。不具合は [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues) まで報告してください。

本アプリは [MIT ライセンス](LICENSE) で公開しています。Samsung の公式アプリではありません。

[OneUI Mods のアプリ一覧](https://github.com/OneUI-Mods)

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
