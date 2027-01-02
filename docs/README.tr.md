# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Samsung Game Booster içinde ölçülen CPU ve GPU kullanımını ve oyun bellek tüketimini gösteren, GPU, CPU ve NPU performans kontrolleri ekleyen Vector modülü.

En güncel kararlı sürümü [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest) üzerinden yükleyip güncelleyebilirsiniz.

## Kurulum ve Gereksinimler

1. Android 16 (API 36) veya üzeri çalışan bir Galaxy cihazına (`arm64-v8a`) imzalı kararlı APK’yı yükleyin.
2. libxposed API 102 destekli bir Vector sürümünde modülü etkinleştirin.
3. Kullanmak istediğiniz özelliklere göre aşağıdaki kapsamları seçin; modül, seçilen her uygulamanın süreci bir sonraki açılışında yüklenir.

| Özellik | Vector kapsamı |
| --- | --- |
| Sistem monitörü ve oyun içi ayarlar | **Game Booster** |
| GOS GPU, CPU ve NPU sınırlarını okuma ve kaldırma | **Game Optimizing Service** |
| SDHMS GPU, CPU ve NPU sıcaklık kontrolü ve istenen tavanlar | **Samsung Device Health Manager** |

- Zaten yüklü uygulamalar için Vector sıcak güncellemesi desteklenir.
- Yalnızca Game Booster’ı yeniden başlatmak için uygulamadaki **Game Booster’ı yeniden yükle** seçeneğini kullanın (root gerekir).
- DexKit 2.3.1 kanca hedeflerini dinamik olarak çözer ve kalıcı önbellekte saklar; model veya derleme listesine bağlı kalmadan yalnızca doğrulanamayan özellikleri atlar.

Sistem monitörü ve performans kontrolleri Android 16 / One UI 8 ve sonrasında kullanılabilir. Özellikler ve oyun içi ayar kısayolları cihaz sürücülerine ve Game Booster, GOS ve SDHMS sürümlerine bağlıdır. Sürüm APK’sı Android 17’yi (`targetSdk` 37) hedefler; R8 küçültme, yalnızca `arm64-v8a` ve 10 dil desteği ile hafifletilmiş ve oyun dışındayken sıfır boşta IPC ile güç tasarrufu sağlayacak şekilde optimize edilmiştir.

## Çökme Koruması (CrashGuard)

SDHMS, GOS veya Game Booster açılışın hemen ardından art arda çökerse CrashGuard yalnızca etkilenen uygulamanın kancalarını otomatik duraklatır. Modül, uygulama veya işletim sistemi güncellendiğinde otomatik sıfırlanır; **Çökme koruması** kartından elle de sıfırlanabilir.

## Ayarları Açma

| Nerede | Nasıl |
| --- | --- |
| Galaxy Game Monitor uygulaması | Monitör düzenini düzenleyin veya **Performans kontrolü**ne dokunun |
| Oyun içinde | **Game Booster ayarları → Sistem monitörü** veya **Performans kontrolü** |
| Tam Game Booster ayarları | Üstteki **Monitör** düğmesine dokunun |

## Görünüm ve Lisanslar

- Material 3 tasarımı kullanır; desteklenen cihazlarda **Material You** anahtarıyla duvar kağıdına uyumlu dinamik renkler ve standart mavi tema arasında anında geçiş yapılabilir.
- **Açık kaynak lisansları** ekranında uygulama ve kütüphane lisanslarını tam ekran arayabilir ve kopyalayabilirsiniz.

## Desteklenen Diller

Uygulama aşağıdaki 10 dili tam olarak destekler. Android 13 ve sonrasında Android’in uygulama başına dil ayarlarından (**Ayarlar → Uygulamalar → Galaxy Game Monitor → Dil**) uygulama dilini bağımsız olarak değiştirebilirsiniz.

- İngilizce (`en`)
- Japonca (`ja`)
- Korece (`ko`)
- Basitleştirilmiş Çince (`zh-CN`)
- Geleneksel Çince (`zh-TW`)
- Rusça (`ru`)
- Portekizce (Brezilya) (`pt-BR`)
- Endonezce (`id`)
- Türkçe (`tr`)
- İspanyolca (`es`)

## Sistem Monitörü

- FPS, CPU/GPU kullanımı, GPU saat hızı, sistem ve oyun belleği, pil düzeyi, sıcaklık ve güç metriklerini ayrı ayrı seçebilirsiniz (Adreno, Xclipse ve Mali desteklenir).
- **BAT W** pil voltajı ve akımından hesaplanan gücü gösterir (artı: deşarj, eksi: şarj).
- Öğe sırasını, satır başına öğe sayısını (1–9, varsayılan 4) ve CPU/GPU için tepe saat hızına göre gösterimi ayarlayabilirsiniz.
- **Ekran görüntüsü ve kayıtlarda göster** seçeneğini kapatarak monitörü ekranda tutarken yakalamalardan gizleyebilirsiniz.
- Oyun belleği (PSS, GiB) için root izni gerekir.

## Performans Kontrolü

| Ayar veya değer | İşlevi |
| --- | --- |
| **GOS GPU / CPU / NPU sınırlarını kaldır** | Oyun sırasında GOS’un GPU/CPU saat ve NPU durum tavan isteklerini ayrı ayrı filtreler. |
| **Oyunlarda SDHMS sıcaklık kontrolünü koru** | GPU, CPU ve NPU için ayrı ayarlanır; ilgili GOS kaldırma açıldığında otomatik etkinleşir ve elle kapatılabilir. |
| **GPU / CPU / NPU sınırları** | GOS ve SDHMS isteklerini etkin/paylaşılan sınırla birlikte gösterir. |
| **GMU hedef FPS** | Desteklenen Adreno cihazlarda sistem varsayılanı, 60 FPS veya 120 FPS seçilebilir (root gerekir). |

- SDHMS sınır istekleri yenilenmeyi durdurduktan 30 saniye sonra sona erer. Root izniyle, SDHMS bağlandığında sonlanmış SDHMS veya GOS süreçlerinin bıraktığı frekans sınırları da temizlenir.

## Geliştirme ve Lisans

Derleme ve iç yapı için [geliştirici kılavuzuna (İngilizce)](development.en.md) ([Japonca](development.md)) bakın. Hataları [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues) üzerinden bildirin.

[MIT License](../LICENSE) ile yayınlanmıştır. Resmî bir Samsung uygulaması değildir.

[OneUI Mods uygulama kataloğu](https://github.com/OneUI-Mods)

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
