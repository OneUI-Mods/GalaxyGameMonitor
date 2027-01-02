# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Módulo de Vector que muestra el uso real de CPU y GPU y la memoria del juego en Samsung Game Booster, y añade controles de rendimiento de GPU, CPU y NPU.

Instala o actualiza la última versión estable mediante [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Instalación y requisitos

1. Instala el APK estable firmado en un dispositivo Galaxy (`arm64-v8a`) con Android 16 (API 36) o superior.
2. Activa el módulo en una versión de Vector compatible con libxposed API 102.
3. Selecciona el alcance de cada función que quieras usar; el módulo se cargará la próxima vez que inicie el proceso de cada app.

| Función | Alcance en Vector |
| --- | --- |
| Monitor del sistema y ajustes en el juego | **Game Booster** |
| Leer y omitir límites de GPU, CPU y NPU de GOS | **Game Optimizing Service** |
| Control térmico de SDHMS y techos solicitados (GPU, CPU, NPU) | **Samsung Device Health Manager** |

- Compatible con actualización en caliente de Vector en apps ya cargadas.
- Para reiniciar solo Game Booster, selecciona **Recargar Game Booster** en la app (requiere root).
- DexKit 2.3.1 resuelve dinámicamente los objetivos de hook y los guarda en caché persistente sin listas fijas de modelos o compilaciones; las funciones cuya estructura no se identifique se omiten de forma segura.

El monitor del sistema y los controles de rendimiento están disponibles desde Android 16 / One UI 8. Las funciones y los accesos directos en el juego dependen de los controladores y de las versiones de Game Booster, GOS y SDHMS. El APK de lanzamiento apunta a Android 17 (`targetSdk` 37), utiliza R8, incluye solo `arm64-v8a` y los 10 idiomas admitidos, y elimina el IPC en reposo cuando no hay ningún juego activo.

## Protección contra fallos (CrashGuard)

Si SDHMS, GOS o Game Booster falla repetidamente justo tras iniciar, CrashGuard pausa automáticamente los hooks solo para la app afectada. Se restablece automáticamente al actualizar el módulo, la app o el sistema, o manualmente desde la tarjeta **Protección contra fallos**.

## Abrir ajustes

| Dónde | Cómo |
| --- | --- |
| App Galaxy Game Monitor | Editar el diseño del monitor o pulsar **Control de rendimiento** |
| En un juego | **Ajustes de Game Booster → Monitor del sistema** o **Control de rendimiento** |
| Ajustes completos de Game Booster | Pulsar **Monitor** arriba |

## Apariencia y licencias

- Utiliza Material 3 con cambio instantáneo mediante **Material You** entre colores dinámicos del fondo de pantalla y el tema azul predeterminado.
- En **Licencias de código abierto**, consulta, busca y copia a pantalla completa las licencias de la app y sus bibliotecas.

## Idiomas compatibles

La aplicación admite por completo los 10 idiomas siguientes. En Android 13 y posteriores, también puedes elegir el idioma de la aplicación de forma independiente en **Ajustes → Aplicaciones → Galaxy Game Monitor → Idioma**.

- Inglés (`en`)
- Japonés (`ja`)
- Coreano (`ko`)
- Chino simplificado (`zh-CN`)
- Chino tradicional (`zh-TW`)
- Ruso (`ru`)
- Portugués (Brasil) (`pt-BR`)
- Indonesio (`id`)
- Turco (`tr`)
- Español (`es`)

## Monitor del sistema

- Elige qué métricas mostrar: FPS, uso de CPU y GPU, frecuencia de GPU, memoria del sistema y del juego, nivel, temperatura y potencia de la batería (compatible con Adreno, Xclipse y Mali).
- **BAT W** muestra la potencia calculada con el voltaje y la corriente de la batería (positivo = descarga, negativo = carga).
- Reordena elementos, elige de 1 a 9 elementos por fila (4 por defecto) y muestra opcionalmente CPU/GPU respecto a la frecuencia máxima.
- Desactiva **Mostrar en capturas y grabaciones de pantalla** para ver el monitor en pantalla y ocultarlo de las capturas.
- La memoria del juego (PSS en GiB) requiere acceso root.

## Control de rendimiento

| Ajuste o lectura | Qué hace |
| --- | --- |
| **Omitir límites de GPU / CPU / NPU de GOS** | Filtra individualmente las solicitudes de límite de reloj GPU/CPU y estado NPU de GOS durante juegos. |
| **Mantener control térmico de SDHMS en juegos** | Configurable por GPU, CPU y NPU; se activa automáticamente al omitir el límite correspondiente de GOS y puede desactivarse manualmente. |
| **Límites de GPU / CPU / NPU** | Muestra los límites solicitados por GOS y SDHMS junto con el límite efectivo o compartido. |
| **FPS objetivo de GMU** | En dispositivos Adreno compatibles, elige predeterminado del sistema, 60 FPS o 120 FPS (requiere root). |

- Las solicitudes de SDHMS caducan 30 segundos después de dejar de renovarse. Con acceso root, al conectarse SDHMS se limpian también los límites de frecuencia dejados por procesos finalizados de SDHMS o GOS.

## Desarrollo y licencia

Consulta la [guía de desarrollo (inglés)](development.en.md) ([japonés](development.md)). Informa de errores en [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues).

Publicado bajo [MIT License](../LICENSE). No es una aplicación oficial de Samsung.

[Catálogo de aplicaciones OneUI Mods](https://github.com/OneUI-Mods)

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
