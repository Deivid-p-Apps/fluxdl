# FluxDL — design system (tokens reais)

Fonte única: `app/src/main/java/com/deividpapps/fluxdl/ui/Theme.kt`
(`FluxTheme`). Este arquivo só documenta o que já existe — mudar
visual é mudar o `Theme.kt`/componentes, não chutar cor nova na
tela. Estilo atual é para preservar: escuro grafite por padrão,
accent pastel, cartões arredondados com borda fina.

## Cores

Accent (escolhível em Configurações → Aparência), pastel nos dois
temas; `primary` do claro é a versão escurecida (contraste ≥ 4,5:1
sobre branco):

| Accent | Pastel (escuro `primary`) | Claro `primary` |
|---|---|---|
| VERDE (padrão) | `#66BB8A` | `#166534` |
| AZUL | `#7AA8FF` | `#1D4ED8` |
| ROXO | `#B18CFF` | `#6D28D9` |
| ÂMBAR | `#FFC46B` | `#92400E` |

- `onPrimary` escuro `#101410`; claro branco. Check sobre swatch
  pastel é sempre `#101410` (`AccentSwatchCheckColor`).
- Secundário = `lerp(accent, #7A8AA6, 0.55)`; terciário =
  `lerp(accent, #FFB020, 0.55)` (ou `#2DD4BF` se accent âmbar).
  Containers e `on*Container` são `lerp` de verdade (não cor fixa):
  escuro `*Container = lerp(#151515, papel, 0.38)` e
  `on*Container = lerp(branco, papel, 0.30)`; claro
  `*Container = lerp(branco, papel pastel, 0.34)` e
  `on*Container = lerp(preto, papel pastel, 0.45)` — no claro o
  container usa o pastel, não o `primary` escurecido. Valores
  resultantes no accent padrão VERDE (secundário `#71A099`,
  terciário `#BAB550`):

  | Papel | Escuro container / on | Claro container / on |
  |---|---|---|
  | primary | `#345441` / `#D1EBDC` | `#CBE8D7` / `#2E543E` |
  | secondary | `#384A47` / `#D4E3E1` | `#CFDFDC` / `#334845` |
  | tertiary | `#54522B` / `#EAE9CA` | `#E8E6C3` / `#545124` |

  Nos outros accents vale a mesma fórmula sobre o pastel da tabela
  acima (ex.: `onPrimaryContainer` escuro AZUL `#D7E5FF`, ROXO
  `#E8DCFF`, ÂMBAR `#FFEDD3`; claro `#374C73`, `#503F73`,
  `#735830`).
- Todos os papéis do Material 3 são definidos nos dois esquemas a
  partir do accent — nenhum roxo baseline vazando em sheet/chip/badge.

Escuro (padrão): fundo `#151515`, surface `#1E1E1E`,
surfaceVariant `#2A2A2A`, onSurface `#F2F2F2`,
onSurfaceVariant `#BDBDBD`, outline `#4A4A4A`,
outlineVariant `#333333`, erro `#FF8A80` / container `#5F1F1F`,
containers `#101010`–`#2E2E2E` (lowest→highest).

Claro: fundo `#F6F6F6`, surface branco, surfaceVariant `#E9E9E9`,
onSurface `#171717`, onSurfaceVariant `#555555`,
outline `#9A9A9A`, outlineVariant `#D8D8D8`,
erro `#BA1A1A` / container `#FFDAD4`,
containers branco–`#E6E6E6`.

Modos: Sistema / Claro / Escuro (`themeMode`), accent salvo por
nome (`VERDE`/`AZUL`/`ROXO`/`AMBAR`).

## Forma, tipografia, espaço

- Raios (`Shapes`): extraSmall 8dp, small 12dp, medium 16dp,
  large 20dp (cards, FAB, snackbar), extraLarge 28dp (busca),
  largeIncreased 24dp, extraLargeIncreased 32dp,
  extraExtraLarge 40dp (M3 Expressive). Chip de status/tipo é
  pill (50%).
- M3 Expressive: só `MotionScheme.expressive()` (springs) via
  `MaterialExpressiveTheme`, com cores/tipografia/raios próprios
  acima. Sem paleta baseline expressiva, sem forma decorativa
  (MaterialShapes) e sem componente novo neste ciclo — visual
  aprovado preservado, movimento mais vivo onde já animava.
- Screenshot tests do design system: Roborazzi em
  `DesignSystemScreenshotTest` (claro/escuro/320dp/fonte grande),
  goldens em `app/src/test/snapshots/images/`, verify no CI.
- Tipografia (fonte do sistema): headlineMedium 28/36 SemiBold,
  headlineSmall 24/32 SemiBold, titleLarge 22/28 SemiBold,
  titleMedium 16/24 SemiBold, titleSmall 14/20 SemiBold,
  bodyLarge 16/24, bodyMedium 14/20, bodySmall 12/16,
  labelLarge 14/20 Medium, labelMedium 12/16 Medium,
  labelSmall 11/16 Medium.
- Ritmo recorrente: margem de tela 16dp, padding de card 16dp
  (14dp em aviso), espaço entre cards 12dp, seções com
  `SectionCard`, divisores `outlineVariant` 1dp.
- Alvo de toque ≥ 48dp (ação primária do card 48dp, botões de
  ação 52dp, linhas de arquivo/configuração ≥ 48dp).

## Componentes (reusar, não recriar)

Em `ui/Components.kt`: `StatusChip` (ícone + cor por status, os
dois tipos), `TorrentKindChip` (tipo como detalhe discreto),
`CategoryBadge`/`IconTile`, `SegmentedProgress` (barra pill com
marcas de segmento no HTTP; mesma barra sem marcas no torrent),
`DotSpeedGraph`/`SpeedLineGraph`, `SectionCard`, `InfoRow`,
`NoticeBanner` (INFO/SUCCESS/ERROR), `EmptyState`,
`SectionHeader`, `SettingsRow`, `DeleteFileCheckboxRow`.

Anatomia do card único (lista): badge de categoria 44dp, nome
titleSmall SemiBold (2 linhas), meta bodySmall, ação primária
tonal 48dp por estado, menu ⋮, progresso, chip de status (+ chip
Torrent quando torrent), percentual à direita. Selecionado =
`primaryContainer` + borda `primary` 2dp; normal =
`surfaceContainerHigh` + borda `outlineVariant` 1dp.

Barra inferior do navegador: cartão flutuante com a anatomia do
`SectionCard` (`surfaceContainerHigh`, borda `outlineVariant` 1dp,
raio `large`, sombra 6dp, margem lateral 8dp pra manter 6 itens
>= 48dp em 320dp). Downloads é o destino principal (pill
`primaryContainer`/`onPrimaryContainer`, rótulo SemiBold); demais
ícone `onSurface` + rótulo `onSurfaceVariant`; desabilitado
`onSurfaceVariant` a 38%. Badge de guias em `primary`/`onPrimary`
(contador) e ponto de pendência em `error`/`onError`.

Estados vazios/carregando/erro são únicos e honestos: vazio com
ação principal, loading sem esconder item já conhecido, erro em
banner humano — nunca spinner eterno nem 0% mentiroso (total
desconhecido = barra indeterminada).
