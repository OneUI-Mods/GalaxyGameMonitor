# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Modul Vector untuk menampilkan penggunaan CPU dan GPU terukur serta memori game di Samsung Game Booster, dan menambahkan kontrol performa GPU, CPU, serta NPU.

Pasang atau perbarui rilis stabil terbaru melalui [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Pemasangan dan Persyaratan

1. Pasang APK stabil bertanda tangan pada perangkat Galaxy (`arm64-v8a`) dengan Android 16 (API 36) atau lebih baru.
2. Aktifkan modul di Vector yang mendukung libxposed API 102.
3. Pilih cakupan sesuai fitur yang diinginkan; modul dimuat pertama kali saat proses aplikasi terkait dimulai kembali.

| Fitur | Cakupan Vector |
| --- | --- |
| Monitor sistem dan pengaturan dalam game | **Game Booster** |
| Baca dan lewati batas GPU, CPU, dan NPU GOS | **Game Optimizing Service** |
| Kontrol suhu dan batas permintaan SDHMS (GPU, CPU, NPU) | **Samsung Device Health Manager** |

- Mendukung hot-update Vector pada aplikasi yang sudah termuat.
- Untuk memuat ulang Game Booster saja, pilih **Muat ulang Game Booster** di aplikasi (memerlukan root).
- DexKit 2.3.1 menyelesaikan target hook secara dinamis dengan cache persisten tanpa daftar model tetap; fitur tanpa struktur yang cocok dilewati secara aman.

Monitor sistem dan kontrol performa tersedia mulai Android 16 / One UI 8. Fitur dan pintasan dalam game bergantung pada driver perangkat serta versi Game Booster, GOS, dan SDHMS. APK rilis menargetkan Android 17 (`targetSdk` 37), menggunakan R8, hanya menyertakan `arm64-v8a` dan 10 bahasa yang didukung, serta meniadakan IPC idle saat tidak bermain game demi efisiensi daya.

## Perlindungan Crash (CrashGuard)

Jika SDHMS, GOS, atau Game Booster terus crash sesaat setelah dibuka, CrashGuard otomatis menjeda hook hanya pada aplikasi terkait. Perlindungan direset otomatis saat modul, aplikasi, atau OS diperbarui, atau secara manual lewat kartu **Perlindungan crash**.

## Membuka Pengaturan

| Lokasi | Cara |
| --- | --- |
| Aplikasi Galaxy Game Monitor | Atur tata letak monitor atau ketuk **Kontrol performa** |
| Di dalam game | **Pengaturan Game Booster → Monitor sistem** atau **Kontrol performa** |
| Pengaturan penuh Game Booster | Ketuk **Monitor** di bagian atas |

## Tampilan dan Lisensi

- Menggunakan Material 3 dengan sakelar **Material You** untuk beralih cepat antara warna dinamis wallpaper dan tema biru standar.
- **Lisensi sumber terbuka** menampilkan daftar layar penuh dengan pencarian dan salin teks lisensi.

## Bahasa yang Didukung

Aplikasi mendukung 10 bahasa berikut secara penuh. Pada Android 13 ke atas, bahasa aplikasi dapat dipilih terpisah dari bahasa sistem melalui **Pengaturan → Aplikasi → Galaxy Game Monitor → Bahasa**.

- Inggris (`en`)
- Jepang (`ja`)
- Korea (`ko`)
- Tionghoa Sederhana (`zh-CN`)
- Tionghoa Tradisional (`zh-TW`)
- Rusia (`ru`)
- Portugis (Brasil) (`pt-BR`)
- Indonesia (`id`)
- Turki (`tr`)
- Spanyol (`es`)

## Monitor Sistem

- Pilih metrik secara terpisah: FPS, penggunaan CPU/GPU, clock GPU, memori sistem dan game, level, suhu, serta daya baterai (mendukung Adreno, Xclipse, dan Mali).
- **BAT W** menampilkan daya dari tegangan dan arus baterai (positif = pengosongan, negatif = pengisian).
- Ubah urutan item, jumlah item per baris (1–9, default 4), serta opsi persentase CPU/GPU relatif terhadap clock puncak.
- Matikan **Tampilkan di tangkapan dan rekaman layar** agar monitor tetap tampil di layar namun tersembunyi di hasil tangkapan.
- Memori game (PSS dalam GiB) memerlukan akses root.

## Kontrol Performa

| Pengaturan atau pembacaan | Fungsi |
| --- | --- |
| **Lewati batas GPU / CPU / NPU GOS** | Memfilter permintaan batas clock GPU/CPU dan status NPU dari GOS selama bermain game secara terpisah. |
| **Pertahankan kontrol suhu SDHMS di game** | Tersedia terpisah untuk GPU, CPU, dan NPU; aktif otomatis saat bypass GOS terkait dinyalakan dan dapat dimatikan manual. |
| **Batas GPU / CPU / NPU** | Menampilkan batas permintaan GOS dan SDHMS bersama batas efektif/bersama. |
| **Target FPS GMU** | Pada perangkat Adreno yang didukung, pilih default sistem, 60 FPS, atau 120 FPS (memerlukan root). |

- Permintaan SDHMS kedaluwarsa 30 detik setelah berhenti diperbarui. Dengan root, aplikasi juga membersihkan sisa batas frekuensi dari proses SDHMS atau GOS yang telah berhenti.

## Pengembangan dan Lisensi

Lihat [panduan pengembang (Inggris)](development.en.md) ([Jepang](development.md)). Laporkan bug melalui [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues).

Dirilis di bawah [MIT License](../LICENSE). Ini bukan aplikasi resmi Samsung.

[Katalog aplikasi OneUI Mods](https://github.com/OneUI-Mods)

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
