# Galaxy Game Monitor

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGameMonitor/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGameMonitor/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGameMonitor?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 8+](https://img.shields.io/badge/One_UI-8%2B-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Módulo Vector que exibe o uso real de CPU e GPU e a memória do jogo no Samsung Game Booster, além de adicionar controles de desempenho de GPU, CPU e NPU.

Instale ou atualize a versão estável mais recente pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou em [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGameMonitor/releases/latest).

## Instalação e requisitos

1. Instale o APK estável assinado em um dispositivo Galaxy (`arm64-v8a`) com Android 16 (API 36) ou superior.
2. Ative o módulo em uma versão do Vector compatível com libxposed API 102.
3. Selecione o escopo para cada recurso desejado; o módulo é carregado na próxima inicialização de cada processo.

| Recurso | Escopo no Vector |
| --- | --- |
| Monitor do sistema e ajustes no jogo | **Game Booster** |
| Ler e remover limites de GPU, CPU e NPU do GOS | **Game Optimizing Service** |
| Controle térmico e limites solicitados do SDHMS (GPU, CPU, NPU) | **Samsung Device Health Manager** |

- Compatível com hot-update do Vector em apps já carregados.
- Para reiniciar apenas o Game Booster, use **Recarregar Game Booster** no app (requer root).
- O DexKit 2.3.1 resolve alvos dinamicamente e salva em cache persistente, sem depender de modelos ou firmwares fixos; recursos cuja estrutura não for encontrada são ignorados com segurança.

O monitor do sistema e os controles de desempenho estão disponíveis a partir do Android 16 / One UI 8. Os recursos e os atalhos no jogo dependem dos drivers do dispositivo e das versões do Game Booster, do GOS e do SDHMS. O APK de lançamento tem como alvo o Android 17 (`targetSdk` 37), usa R8, inclui apenas `arm64-v8a` e os 10 idiomas suportados, e elimina IPC ocioso fora de jogos para economizar energia.

## Proteção contra travamentos (CrashGuard)

Se SDHMS, GOS ou Game Booster travar repetidamente logo após iniciar, o CrashGuard pausa os hooks apenas do app afetado. A proteção é redefinida automaticamente ao atualizar o módulo, o app ou o sistema, ou manualmente pelo cartão **Proteção contra travamentos**.

## Abrir configurações

| Onde | Como |
| --- | --- |
| App Galaxy Game Monitor | Editar layout do monitor ou tocar em **Controle de desempenho** |
| No jogo | **Configurações do Game Booster → Monitor do sistema** ou **Controle de desempenho** |
| Configurações completas do Game Booster | Toque em **Monitor** no topo |

## Aparência e licenças

- Usa Material 3 com alternância imediata entre **Material You** (cores dinâmicas do papel de parede) e o tema azul padrão.
- Em **Licenças de código aberto**, pesquise e copie em tela cheia as licenças do app e das bibliotecas.

## Idiomas suportados

O aplicativo oferece suporte completo aos 10 idiomas abaixo. No Android 13 e superior, você também pode definir o idioma individualmente em **Configurações → Aplicativos → Galaxy Game Monitor → Idioma**.

- Inglês (`en`)
- Japonês (`ja`)
- Coreano (`ko`)
- Chinês simplificado (`zh-CN`)
- Chinês tradicional (`zh-TW`)
- Russo (`ru`)
- Português (Brasil) (`pt-BR`)
- Indonésio (`id`)
- Turco (`tr`)
- Espanhol (`es`)

## Monitor do sistema

- Escolha métricas individuais: FPS, uso de CPU e GPU, clock da GPU, memória do sistema e do jogo, nível, temperatura e potência da bateria (compatível com Adreno, Xclipse e Mali).
- **BAT W** exibe a potência calculada por tensão e corrente da bateria (positivo = descarga, negativo = carga).
- Reordene itens, defina de 1 a 9 itens por linha (padrão 4) e opcionalmente exiba CPU/GPU em relação ao clock máximo.
- Desative **Mostrar em capturas e gravações de tela** para manter o monitor visível na tela sem aparecer em capturas.
- A memória do jogo (PSS em GiB) requer acesso root.

## Controle de desempenho

| Configuração ou leitura | Comportamento |
| --- | --- |
| **Remover limites de GPU / CPU / NPU do GOS** | Filtra individualmente solicitações de limite do GOS durante jogos. |
| **Manter controle térmico padrão do SDHMS em jogos** | Configurável por GPU, CPU e NPU; ativa-se automaticamente ao remover o limite correspondente do GOS e pode ser desativado manualmente. |
| **Limites de GPU / CPU / NPU** | Mostra limites solicitados pelo GOS e SDHMS junto ao limite efetivo/compartilhado. |
| **FPS alvo do GMU** | Em dispositivos Adreno compatíveis, escolha padrão do sistema, 60 FPS ou 120 FPS (requer root). |

- Solicitações do SDHMS expiram 30 segundos após pararem de ser renovadas. Com acesso root, o app também limpa limites de frequência deixados por processos encerrados do SDHMS ou GOS.

## Desenvolvimento e licença

Consulte o [guia de desenvolvimento (inglês)](development.en.md) ([japonês](development.md)). Relate problemas em [Issues](https://github.com/OneUI-Mods/GalaxyGameMonitor/issues).

Distribuído sob a [MIT License](../LICENSE). Este não é um aplicativo oficial da Samsung.

[Catálogo de aplicativos OneUI Mods](https://github.com/OneUI-Mods)

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
