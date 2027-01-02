# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Модуль Vector для отображения реальной нагрузки CPU/GPU и потребления памяти игрой в Samsung Game Booster, а также управления ограничениями производительности GPU, CPU и NPU.

Устанавливайте и обновляйте стабильную версию через [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) или [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Установка и требования

1. Установите подписанный стабильный APK на устройство Galaxy (`arm64-v8a`) с Android 16 (API 36) или выше.
2. Включите модуль в Vector с поддержкой libxposed API 102.
3. Выберите область действия для нужных функций; первая загрузка произойдёт при следующем запуске целевого процесса.

| Функция | Область действия в Vector |
| --- | --- |
| Системный монитор и настройки в игре | **Game Booster** |
| Просмотр и снятие лимитов GOS (GPU, CPU, NPU) | **Game Optimizing Service** |
| Термоконтроль SDHMS и отображение запрашиваемых лимитов GPU, CPU, NPU | **Samsung Device Health Manager** |

- Поддерживается горячее обновление Vector для уже загруженных приложений.
- Перезапустить только Game Booster можно кнопкой **Перезагрузить Game Booster** в приложении (требуется root).
- DexKit 2.3.1 динамически находит цели хуков и сохраняет кэш без привязки к моделям и сборкам; неподтверждённые функции безопасно пропускаются.

Системный монитор и управление производительностью доступны начиная с Android 16 / One UI 8. Набор функций и быстрый доступ к настройкам в игре зависят от драйверов устройства и версий Game Booster, GOS и SDHMS. Релизный APK собран под `targetSdk` 37, включает только `arm64-v8a` и 10 языков, оптимизирован через R8 и устраняет фоновый IPC в режиме простоя вне игр.

## Защита от сбоев (CrashGuard)

При повторяющихся сбоях SDHMS, GOS или Game Booster сразу после запуска CrashGuard автоматически приостанавливает хуки только для проблемного приложения. Защита сбрасывается при обновлении модуля, приложения или ОС, а также вручную в карточке **Защита от сбоев**.

## Открытие настроек

| Где | Как |
| --- | --- |
| Приложение Galaxy Game Monitor | Настройка макета монитора или кнопка **Управление производительностью** |
| В игре | **Настройки Game Booster → Системный монитор** или **Управление производительностью** |
| Полные настройки Game Booster | Кнопка **Монитор** вверху |

## Оформление и лицензии

- Интерфейс Material 3 с мгновенным переключением **Material You** (динамические цвета обоев) и стандартной синей темы.
- Полноэкранный раздел **Открытые лицензии** с поиском и копированием текстов лицензий приложения и библиотек.

## Поддерживаемые языки

Приложение поддерживает все 10 языков. На Android 13 и выше язык приложения можно задать отдельно от языка системы в настройках Android (**Настройки → Приложения → Galaxy Game Monitor → Язык**).

- Английский (`en`)
- Японский (`ja`)
- Корейский (`ko`)
- Китайский упрощённый (`zh-CN`)
- Китайский традиционный (`zh-TW`)
- Русский (`ru`)
- Португальский (Бразилия) (`pt-BR`)
- Индонезийский (`id`)
- Турецкий (`tr`)
- Испанский (`es`)

## Системный монитор

- Отдельный выбор метрик: FPS, загрузка CPU и GPU, частота GPU, память системы и игры, заряд, температура и мощность батареи (поддерживаются Adreno, Xclipse и Mali).
- **BAT W** показывает мощность по напряжению и току батареи (плюс — разряд, минус — заряд).
- Настройка порядка элементов, числа столбцов (1–9, по умолчанию 4) и режима оценки CPU/GPU относительно максимальной частоты.
- Переключатель **Показывать на скриншотах и записях экрана** позволяет скрывать монитор с захватов, оставляя его видимым на экране.
- Для отображения памяти игры (PSS, GiB) требуются root-права.

## Управление производительностью

| Параметр или показание | Действие |
| --- | --- |
| **Снять лимиты GOS для GPU / CPU / NPU** | Раздельно фильтрует запросы GOS на ограничение частот GPU/CPU и состояния NPU во время игр. |
| **Сохранять обычный термоконтроль SDHMS в играх** | Настраивается отдельно для GPU, CPU и NPU; включается автоматически при снятии соответствующего лимита GOS и может быть отключено вручную. |
| **Лимиты GPU / CPU / NPU** | Показывает запрошенные лимиты GOS и SDHMS рядом с фактическим/общим пределом. |
| **Целевой FPS GMU** | На поддерживаемых устройствах Adreno позволяет выбрать системное значение, 60 FPS или 120 FPS (требуется root). |

- Запросы SDHMS истекают через 30 секунд после прекращения обновлений. При наличии root при подключении SDHMS очищаются зависшие лимиты частот от завершённых процессов SDHMS и GOS.

## Разработка и лицензия

См. [руководство разработчика (на английском)](development.en.md) ([на японском](development.md)). Сообщайте об ошибках в [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues).

Распространяется под [MIT License](../LICENSE). Это не официальное приложение Samsung.

[Каталог приложений OneUI Mods](https://github.com/OneUI-Mods)

## Поддержать разработку

Если этот проект вам полезен, вы можете поддержать мою работу через [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Поддержать разработку](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
