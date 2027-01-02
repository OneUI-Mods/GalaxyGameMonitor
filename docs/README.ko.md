# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

삼성 게임 부스터에 실제 CPU·GPU 사용량과 게임별 메모리 사용량을 표시하고, GPU·CPU·NPU 성능 제어를 추가하는 Vector 모듈입니다.

최신 안정 버전은 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)에서 설치·업데이트할 수 있습니다.

## 설치 및 지원 환경

1. Android 16(API 36) 이상의 Galaxy 기기(`arm64-v8a`)에 안정 버전 서명 APK를 설치합니다.
2. libxposed API 102를 지원하는 Vector에서 모듈을 활성화합니다.
3. 사용할 기능에 맞춰 아래 적용 범위를 선택합니다. 최초 적용은 각 앱 프로세스가 다음에 시작될 때 반영됩니다.

| 사용할 기능 | Vector 적용 범위 |
| --- | --- |
| 시스템 모니터 및 게임 내 설정 | **Game Booster** |
| GOS의 GPU·CPU·NPU 상한 조회 및 해제 | **Game Optimizing Service** |
| SDHMS의 GPU·CPU·NPU 온도 제어 및 요청 상한 표시 | **Samsung Device Health Manager** |

- 이미 로드된 대상은 Vector 핫 업데이트를 지원합니다.
- 게임 부스터만 다시 시작하려면 앱의 **게임 부스터 다시 로드**를 사용합니다(root 필요).
- DexKit 2.3.1로 대상 앱의 훅 위치를 동적 해석하고 영구 캐시에 저장하므로 기기나 펌웨어에 고정되지 않습니다. 필요한 구조를 찾을 수 없는 기능만 안전하게 건너뜁니다.

Android 16 / One UI 8 이상에서 시스템 모니터와 성능 제어를 사용할 수 있습니다. 사용 가능한 기능과 게임 내 설정 바로가기는 기기 드라이버 및 Game Booster, GOS, SDHMS 버전에 따라 달라집니다. 릴리스 APK는 Android 17(`targetSdk` 37)을 타깃으로 R8 축소, `arm64-v8a` 전용, 10개 언어 최적화 및 유휴 시 IPC 제로화 절전 설계를 적용했습니다.

## 크래시 보호(CrashGuard)

SDHMS, GOS 또는 Game Booster에서 실행 직후 크래시가 반복되면 해당 앱의 훅만 자동으로 중지합니다. 모듈·대상 앱·OS 업데이트 시 자동 초기화되며, 앱의 **크래시 보호 → 보호 상태 초기화**로 수동 초기화할 수도 있습니다.

## 설정 열기

| 위치 | 여는 방법 |
| --- | --- |
| Galaxy Game Monitor 앱 | 모니터 레이아웃 편집 또는 **성능 제어** 탭 |
| 게임 중 | **Game Booster 설정 → 시스템 모니터** 또는 **성능 제어** |
| Game Booster 전체 설정 | 상단의 **표시 항목** |

## 앱 외관 및 라이선스

- Material 3를 채택했으며 지원 기기에서 **Material You** 스위치로 배경화면 연동 다이나믹 컬러와 기본 블루 테마를 즉시 전환할 수 있습니다.
- **오픈소스 라이선스**에서 앱과 라이브러리 라이선스를 전체 화면으로 검색·복사할 수 있습니다.

## 지원 언어

앱은 아래 10개 언어를 모두 지원합니다. Android 13 이상에서는 OS 기본 **앱 언어** 설정(설정 → 애플리케이션 → Galaxy Game Monitor → 언어)으로 앱 언어를 별도 지정할 수 있습니다.

- 영어 (`en`)
- 일본어 (`ja`)
- 한국어 (`ko`)
- 중국어 간체 (`zh-CN`)
- 중국어 번체 (`zh-TW`)
- 러시아어 (`ru`)
- 포르투갈어(브라질) (`pt-BR`)
- 인도네시아어 (`id`)
- 튀르키예어 (`tr`)
- 스페인어 (`es`)

## 시스템 모니터

- FPS, CPU·GPU 사용률, GPU 클럭, 기기·게임 메모리, 배터리 잔량·온도·전력을 개별 표시할 수 있습니다(Adreno·Xclipse·Mali GPU 지원, 표시 항목은 기기별 상이).
- **BAT W**는 배터리 전압과 전류로 계산한 순전력으로 양수는 방전, 음수는 충전을 의미합니다.
- 항목 순서와 한 줄당 항목 수(1~9, 기본 4)를 변경하고 CPU·GPU를 최대 클럭 기준으로 표시할 수 있습니다.
- **스크린샷·화면 녹화에 표시**를 끄면 화면에는 표시하면서 캡처 결과에서는 제외할 수 있습니다.
- 게임 메모리 사용량(PSS, GiB) 표시에는 root 권한이 필요합니다.

## 성능 제어

| 설정·표시 | 동작 |
| --- | --- |
| **GOS GPU·CPU·NPU 상한 해제** | 게임 중 GOS의 GPU·CPU 클럭 및 NPU 상태 상한 요청을 개별 필터링합니다. |
| **게임 중에도 SDHMS 일반 온도 제어 사용** | GPU·CPU·NPU별로 설정할 수 있으며 대응하는 GOS 해제를 켜면 자동 활성화되고 수동으로 끌 수도 있습니다. |
| **GPU·CPU·NPU 상한 표시** | GOS와 SDHMS의 요청 상한 및 실효/공유 상한(NPU는 현재 제한 레벨)을 구분해 표시합니다. |
| **GMU 목표 FPS** | 지원하는 Adreno 기기에서 시스템 기본, 60 FPS, 120 FPS를 선택할 수 있습니다(root 필요). |

- SDHMS 요청 상한은 갱신이 멈추면 30초 후 만료됩니다. root 권한이 있으면 SDHMS 연결 시 종료된 SDHMS·GOS 프로세스가 남긴 주파수 상한도 자동 정리합니다.

## 개발자 정보 및 라이선스

빌드 방법과 내부 구조는 [개발자 가이드(영어)](development.en.md) 또는 [일본어](development.md)를 참고하세요. 오류 제보는 [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues)를 이용해 주세요.

본 앱은 [MIT 라이선스](../LICENSE)로 공개되며 삼성 공식 앱이 아닙니다.

[OneUI Mods 앱 목록](https://github.com/OneUI-Mods)

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
