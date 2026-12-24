<div align="center">

<img src="docs/assets/icon.png" alt="Ícone do FluxDL" width="160" height="160">

# FluxDL

**Gerenciador de downloads para Android, sem anúncios — HTTP segmentado, torrent, vídeo HLS/DASH e navegador com bloqueador, numa lista única.**

[![Licença: GPL-3.0-only](https://img.shields.io/badge/licen%C3%A7a-GPL--3.0--only-blue.svg)](LICENSE)
[![Plataforma: Android](https://img.shields.io/badge/plataforma-Android%207%2B-3DDC84.svg)](#instalação)
[![Sem anúncios](https://img.shields.io/badge/an%C3%BAncios-nenhum-success.svg)](#privacidade-e-segurança)
[![F-Droid: em preparação](https://img.shields.io/badge/F--Droid-em%20prepara%C3%A7%C3%A3o-yellow.svg)](#instalação)
[![Build APK](https://github.com/Deivid-p-Apps/fluxdl/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Deivid-p-Apps/fluxdl/actions/workflows/build-apk.yml)

</div>

[Instalação](#instalação) · [Funcionalidades](#funcionalidades) · [Como compilar](#como-compilar) · [Arquitetura](#arquitetura) · [Privacidade e segurança](#privacidade-e-segurança) · [Licença](#licença)

O **FluxDL** é um gerenciador de downloads *open source* para Android:
baixa arquivos HTTP/HTTPS com várias conexões, torrents por magnet,
infohash ou arquivo `.torrent`, e vídeo transmitido em partes
(HLS/.m3u8 e DASH/.mpd) — tudo na **mesma lista**, com o mesmo card e o
mesmo fluxo de adicionar. Traz um navegador interno com bloqueador de
anúncios e detecção de links de mídia para baixar direto da página.
Interface em **Kotlin + Jetpack Compose (Material 3)**, motores em
**Rust** ligados por **UniFFI**. Sem anúncios, sem conta, sem
telemetria.

> **EN summary:** FluxDL is an open-source, ad-free download manager
> for Android — segmented HTTP downloads, BitTorrent (magnet/.torrent),
> HLS/DASH video downloads and a built-in browser with an ad blocker,
> all in a single list. Kotlin/Jetpack Compose UI, Rust engines via
> UniFFI. GPL-3.0-only; F-Droid submission in preparation (not published yet).

<!--
Screenshots: ainda não há capturas reais versionadas neste repositório.
Quando houver capturas reais do app rodando (nunca mockups), salve em
docs/assets/ e descomente a seção abaixo.

## Capturas de tela

| Downloads | Navegador | Detalhes |
|---|---|---|
| ![Lista de downloads](docs/assets/screenshot-downloads.png) | ![Navegador](docs/assets/screenshot-navegador.png) | ![Detalhes](docs/assets/screenshot-detalhes.png) |
-->

## Funcionalidades

### Downloads HTTP segmentados

- Download segmentado de 1 a 32 conexões com **roubo de trabalho**: a
  conexão rápida pega os segmentos restantes em vez de esperar a lenta.
- **Pausar e retomar** — inclusive depois de fechar o app ou reiniciar
  o aparelho. Antes de retomar, o motor valida `Range`, `ETag` e
  `Last-Modified`; se o servidor não suporta retomada, avisa e usa 1
  conexão.
- Fila com **prioridade**, limite de downloads simultâneos e limite de
  velocidade **global e por item**.
- Repetição automática com espera exponencial; **atualizar um link
  expirado sem perder o progresso**.
- Arquivos grandes (> 4 GB), checagem de espaço livre e **verificação
  opcional de SHA-256**.
- Redirects, cookies, cabeçalhos personalizados, autenticação via
  cabeçalhos e **proxy**.
- Segundo plano de verdade: *User-Initiated Data Transfer jobs* no
  Android 14+ e foreground service (`dataSync`) nas versões anteriores,
  com notificação de progresso e ações pausar/retomar/cancelar.
- Arquivos salvos em `Download/FluxDL` via **MediaStore** (Android
  10+) ou pasta SAF escolhida.
- Links pelo **menu Compartilhar**, por **links abertos no navegador**
  e pela **área de transferência** (com o app aberto) — sempre com
  confirmação, nunca baixa sozinho.
- Opções: somente no Wi-Fi, agendamento e retomada após reiniciar.

### Torrent (magnet e .torrent)

Motor separado do HTTP por dentro (a interface é a lista única), com
**librqbit 8.0.0** embutida no crate Rust:

- Magnet, infohash ou arquivo `.torrent`, com **prévia e seleção de
  arquivos** antes de baixar.
- Progresso, peers, velocidades, pausar/retomar/excluir, **seed** ao
  concluir e limites de velocidade.
- **Teto de seed** (Configurações → Torrents): parar de semear ao
  atingir uma **razão** upload/download e/ou um **tempo** semeando
  nesta abertura do app (a biblioteca não guarda tempo de seed
  entre aberturas — declarado na tela). O upload da razão é
  **acumulado entre pausas, retomadas e aberturas**: o contador do
  motor zera a cada episódio, o FluxDL soma por diferença e
  persiste. É um **piso** (subconta declarada): o upload entre a
  última leitura do contador e uma pausa/morte súbita pode não
  entrar, então o teto pode parar um pouco depois do valor.
  Pausa automática com o
  motivo visível no card/detalhe e persistido; retomar à mão um
  seed parado pelo teto volta a semear com isenção até o teto
  mudar (retomar download pausado não isenta o seed futuro).
- **Fila de simultâneos** (Configurações → Torrents): teto de
  torrents baixando ao mesmo tempo; excedente espera com motivo
  visível ("Na fila") e entra sozinho quando um concluir ou
  pausar. Semear não ocupa vaga, diminuir o teto não pausa quem
  já está baixando e retomar à mão fura a fila. Promoção que
  falhar (ou morte do processo no meio) não perde a espera: quem
  espera continua na fila com o motivo e tenta de novo no ciclo
  seguinte. Interação com a automação: promoção não fura
  janela/bateria e a automação não retoma quem a fila/teto segura;
  o widget não fura a fila ao retomar tudo e "pausar tudo" segura
  a fila (quem esperava vira pausa manual, sem promoção).
- **Detalhe completo do torrent**: árvore de pastas/arquivos com
  selecionar/deselecionar e aplicar (inclusive depois de adicionar),
  status, trackers e peers com os dados reais que o motor expõe —
  limite declarado quando a biblioteca não expõe o dado.
- Sessão persistida (JSON + fastresume) em pasta interna; arquivos em
  `Android/data/.../files/Download/Torrent`.
- A prévia só busca metadados após toque explícito, e a tela avisa
  sempre que **o IP do aparelho fica visível** para peers, trackers e
  DHT (é assim que BitTorrent funciona).

Limites declarados hoje: BitTorrent v1, TCP+DHT+trackers (**sem
uTP/LSD**; UPnP desligado), link http(s) de `.torrent` não é aceito
(abra o arquivo, teto de 16 MiB), torrent não segue o "somente Wi-Fi"
nem o proxy dos downloads comuns e dois torrents com o mesmo nome de
arquivo na pasta Torrent podem colidir. **Limite de velocidade ao
vivo não existe**: na librqbit 8.0.0, sem a feature `http-api`, o
ajuste de sessão (`Limits::set_download_bps/set_upload_bps`) é
interno do crate (`Session.ratelimits` é `pub(crate)`, sem método
público) e o limite por torrent é copiado ao adicionar. A feature
`http-api` não é habilitada porque exigiria rodar um servidor HTTP
local dentro do app só para isso. Por isso mudar o limite vale
para torrents novos e para a próxima abertura (mínimo 16 KiB/s),
sem fingir ajuste ao vivo. **Mover concluídos para pasta escolhida
(SAF) também não**: a biblioteca guarda o caminho de cada torrent na
sessão/fastresume e não expõe mover; mover por fora quebraria a
retomada e o seed, então os arquivos ficam na pasta do app
(declarado nas Configurações).

### Vídeo HLS e DASH

- **HLS (.m3u8)**: escolha a qualidade (resolução/bitrate) na folha de
  vídeos do navegador ou colando o link; o FluxDL baixa os segmentos —
  com chave AES-128 pública quando a playlist declara, init fMP4 e
  byte-range — e junta num arquivo tocável. Item da lista única, com
  progresso por segmentos/bytes, pausar/retomar e retomada após morte
  do processo (segmentos prontos não rebaixam).
- **DASH (.mpd)**: mesmo motor de segmentos; baixa init+segmentos fMP4
  de vídeo e áudio e junta num MP4 único via MediaMuxer do Android
  quando os codecs são os típicos (H.264/H.265 + AAC).

Decisão de formato honesta (nunca fingir MP4): o arquivo final é o
formato real dos pedaços, declarado no download — segmentos TS viram
`.ts` concatenado (abre em VLC/MX Player), fMP4 vira `.mp4`
fragmentado, AAC/MP3 puros viram `.aac`/`.mp3`. Se o mux do DASH
falhar no aparelho ou os codecs não forem juntáveis, a entrega é em
**dois arquivos declarados no item** (vídeo + áudio ao lado), nunca
vídeo mudo sem aviso.

Limites declarados: transmissão ao vivo, DRM
(SAMPLE-AES/FairPlay/Widevine/ContentProtection) e trilha WebM são
recusados com explicação; legendas separadas não são baixadas; 1
conexão por vídeo HLS (até 2 ao mesmo tempo), sem o limite de
velocidade/agendamento do motor HTTP; com proxy ligado, HLS/DASH
recusam/pausam em vez de vazar fora do proxy (ligar o proxy no meio
pausa antes do próximo pedaço; o pedido já em voo pode terminar).

### Navegador com bloqueador de anúncios

- Guias, histórico, favoritos, página inicial interna com atalhos e
  **guia anônima** (não grava histórico, não é restaurada, bloqueia
  captura/recentes com `FLAG_SECURE` — os limites reais do Android são
  declarados na própria tela, sem promessa de "sem dados guardados").
- **Bloqueador de anúncios** com listas de filtros instaláveis
  (formato EasyList/hosts), salvas no aparelho e funcionando offline.
- **Detecção de links de mídia e arquivos** na página, com prévia de
  vídeo e download em um toque — incluindo HLS/DASH.
- **Coletor de página** (menu do navegador → "Coletar arquivos da
  página", ou colando o endereço de outra página na própria folha):
  lista o que a página já expõe — imagens, vídeos, áudios,
  documentos, compactados e outros — com seleção em lote
  (tudo/nenhum/por tipo), filtro por tipo (chip só filtra) e busca.
  Mídia detectada pela rede/vídeos e mídia da página têm prioridade
  nos tetos: mil links comuns não escondem o vídeo. Prévia honesta:
  nome sem token/query, host, tipo e tamanho só quando conhecido de
  verdade; credencial embutida na URL (usuário:senha@) é removida
  antes de listar/baixar. Baixa só no toque, pela fila existente
  (HLS/DASH viram vídeo, não manifesto), com resumo sucesso/falha e
  já-existente sinalizado e fora do lote. Anúncio/tracker/popunder
  conhecidos ficam fora pela mesma decisão do bloqueador;
  login/paywall/DRM não é furado (só o que a página expõe; cookie
  só do host de cada arquivo ao baixar). No endereço colado, a
  busca usa os cookies do navegador só para o host inicial colado
  (como abrir a página já logado; redirect para outro host não leva
  cookie — declarado na folha) e barra rede local pelo nome/IP
  escrito; domínio público que resolve para rede local (DNS
  rebinding) não é detectado, também declarado. Tetos declarados
  na tela: até 200 arquivos listados, varredura de até 1.000
  candidatos e, no endereço colado, HTML de até 2 MiB sem rodar o
  site, com prazo total de 30 s (com proxy ligado, a coleta por
  endereço colado é recusada para não vazar fora do proxy).
- Modo desktop, limpar histórico e dados, abrir em navegador externo.

### Lista única e interface

- Downloads HTTP, torrents, HLS e DASH **na mesma lista**, mesmo
  card/detalhe (seções por tipo), mesmo fluxo de adicionar — tipo é
  detalhe do item (chip/filtro), nunca uma tela separada.
- Busca, filtros por chip (Todos/Ativos/Na fila/Concluídos/Com
  erro/Torrent), ordenação, seleção múltipla mista, gráfico de
  velocidade, categorias, fixados e recentes.
- Tema escuro padrão, modos Sistema/Claro/Escuro, cor de destaque,
  pt-BR, acessibilidade (descrições e alvos grandes).
- **Backup/restauração** em JSON versionado via SAF (configurações,
  favoritos e listas de filtros por endereço; proxy, cookies/sessões,
  histórico e guias ficam fora de propósito), com prévia informada
  antes de aplicar.

### Automação, widget e link expirado

- **Agendamento recorrente** (Configurações → Automação): janela
  diária de horário (pode cruzar a meia-noite, ex.: 00h–06h) no
  horário local do aparelho, integrada ao somente-Wi-Fi e à pausa
  por bateria baixa com limiar configurável (retoma ao carregar).
  Cada download pode seguir as regras, baixar só na janela ou
  baixar a qualquer hora (o somente-Wi-Fi continua valendo). Fora
  das condições o item fica visível como "aguardando
  janela/Wi-Fi/bateria" na mesma lista — nunca some nem falha — e
  pausa manual nunca é desfeita pela automação, "baixar agora"
  ignora janela/bateria mas nunca o somente-Wi-Fi, e download
  novo/link atualizado fora da regra nasce esperando sem baixar
  fora dela. Torrent segue janela/bateria, mas não o
  somente-Wi-Fi. Limite honesto: o Android/fabricante pode atrasar
  a retomada (economia de bateria); sem permissão de alarme exato,
  a volta acontece na borda da janela, ao ligar o carregador ou ao
  abrir o FluxDL (espera só de Wi-Fi, com o processo morto, retoma
  ao abrir o app; torrent ativo na morte do processo pode trocar
  dados por instantes ao restaurar a sessão, até a avaliação
  pausar; agendamento único que vence fora da regra é segurado
  antes do vencimento quando a avaliação o vê, mas se vencer no
  instante em que a regra liga ou o processo volta, pode baixar
  por instantes até a avaliação imediata pausar). Esperar não
  segura serviço em primeiro plano. Modos por download, esperas e
  registros internos de cancelamento têm teto de 512 itens cada:
  acima disso, modos são cortados em ordem alfabética da chave,
  esperas são cortadas sem critério de idade e registros de
  cancelamento descartam os mais antigos (com registro no log) —
  na prática, só com centenas de downloads esperando ao mesmo
  tempo. Se a carga dos vídeos em partes (HLS/DASH) falhar de
  forma transitória ao abrir, a lista de segmentos não é tratada
  como definitiva nessa sessão: esperas órfãs de HLS/DASH não são
  podadas até fechar e reabrir o FluxDL (espera válida não some
  por isso; é o lado seguro).
- **Widget da tela inicial**: resumo agregado (ativos, fila,
  esperando automação, pausados e velocidade total), sem nome de
  arquivo nem link, com Pausar tudo/Retomar tudo (retomar não fura
  a automação nem o somente-Wi-Fi) e toque para abrir o app.
  Atualiza por mudança de estado, sem polling (snapshot de
  progresso tem freio curto antes de computar o resumo); após a
  morte do processo mostra o último resumo real e sobe os motores
  persistidos — o resumo persistido só é sobrescrito quando os
  três motores (HTTP, segmentos e torrent) listam sem erro; se
  algum falhar ao subir, o último resumo real fica guardado em
  vez de ser trocado por um parcial.
- **Link expirado** (HTTP): erro 403/410/assinatura vencida ganha
  "Atualizar link" guiado no card/detalhe. O link novo é conferido
  antes: o progresso só é mantido com prova de mesmo arquivo
  (mesmo tamanho e ETag forte igual ou Last-Modified igual; ETag
  fraco não prova byte a byte); sem prova, o
  FluxDL avisa o risco e oferece recomeçar do zero — nunca mistura
  versões em silêncio. Custo declarado: servidor que só oferece
  ETag fraco e nenhum Last-Modified que confira (ou nenhum
  validador) não permite manter o progresso com segurança — o
  caminho é recomeçar do zero pelo link novo, perdendo o já
  baixado, ou cancelar e manter o download como está.
  Torrent/HLS/DASH não têm atualizar link.

## Instalação

> **Estado honesto:** ainda **não há release pública** nem publicação
> no **F-Droid** (em preparação — metadados Fastlane e receita de
> build em rascunho neste repositório, nada submetido). Por
> enquanto, os APKs são os artefatos gerados pelo GitHub Actions.

1. Abra a aba **Actions** do repositório e a execução mais recente do
   workflow **Build APK** na `main`.
2. Baixe o artefato **`fluxdl-apk-debug-universal`** (o GitHub pede
   login para baixar artefatos), extraia o `app-debug.apk` e instale
   no aparelho.
3. Requisitos: **Android 7.0+** (minSdk 24); APK universal para
   `arm64-v8a`, `armeabi-v7a` e `x86_64`.

O CI também gera o artefato **`fluxdl-apk-release-universal`**
(build `assembleRelease` conferida, com `RELEASE-INFO.txt` e
`SHA256SUMS.txt`). Enquanto a chave de assinatura do dono não
estiver configurada nos secrets do GitHub Actions, esse APK sai
**unsigned** — declarado no nome do arquivo
(`...-release-unsigned.apk`). APK unsigned **não instala em
aparelho nenhum** (o Android recusa sem certificados): ele serve
para o F-Droid assinar, ou para assinar localmente (ex. chave de
debug via `apksigner`) só para teste. Não é uma release pública. Detalhes,
checklist e decisões pendentes em
[`docs/fdroid/README.md`](docs/fdroid/README.md) e
[`docs/versionamento.md`](docs/versionamento.md).

Quando houver releases assinadas (e a publicação no F-Droid), esta
seção passa a apontar para elas.

## Como compilar

A compilação oficial é o **GitHub Actions**
([`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)):
testes e `clippy` do Rust, núcleo compilado para as três ABIs com
`cargo-ndk`, bindings Kotlin do UniFFI
gerados, testes unitários, Android Lint, APK de debug universal e
APK de release universal (assinado só se os secrets de assinatura
existirem; senão unsigned declarado, que não instala em aparelho
nenhum — ver
[`docs/fdroid/README.md`](docs/fdroid/README.md)). O R8/minify da
release está desligado de propósito por enquanto (reflexão `getMsg`
do UniFFI + JNA sem teste minificado em aparelho; justificativa no
mesmo documento).

Para compilar localmente, os requisitos são os mesmos do workflow:

- **JDK 21** (Temurin no CI)
- **Android SDK**: platform `android-37.1`, build-tools `37.0.0`, com
  `ANDROID_HOME` definido (ou `sdk.dir` em `local.properties`)
- **Android NDK r28** (`28.2.13676358`), com `ANDROID_NDK_HOME`
  apontando para ele
- **Rust stable** com os alvos `aarch64-linux-android`,
  `armv7-linux-androideabi` e `x86_64-linux-android`
- **cargo-ndk** (`cargo install cargo-ndk --locked`)

```bash
# 1) Testes do motor Rust
cd rust/fluxdl_core
cargo test --locked
cargo clippy --all-targets --locked

# 2) Compilar o núcleo Rust para as três ABIs
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 --platform 24 \
  -o ../../app/src/main/jniLibs \
  build --release --locked

# 3) Gerar os bindings Kotlin do UniFFI (não são versionados)
cargo run --locked --bin uniffi-bindgen -- generate \
  --library target/aarch64-linux-android/release/libfluxdl_core.so \
  --language kotlin \
  --out-dir ../../app/src/main/java
# O bindgen pode gerar o pacote padrão; o app espera o pacote abaixo
# (mesmo ajuste que o CI faz):
GEN=$(grep -rlE "(data class|class) DownloadSnapshot" \
  ../../app/src/main/java --include="*.kt" | head -n 1)
sed -i "s/^package .*/package com.deividpapps.fluxdl.core/" "$GEN"

# 4) Testes, Lint e APK (na raiz do repositório)
cd ../..
./gradlew :app:clean
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
# APK em app/build/outputs/apk/debug/
# Release (unsigned sem as variáveis de assinatura: não instala em
# aparelho nenhum; F-Droid assina ou assinatura local p/ teste —
# docs/fdroid/README.md):
./gradlew :app:clean
./gradlew :app:assembleRelease
# APK em app/build/outputs/apk/release/
```

## Arquitetura

```
rust/fluxdl_core/     Motor Rust: fila, segmentos, retomada, SQLite,
                      torrent (librqbit), ponte UniFFI
app/src/main/java/    Kotlin/Compose: telas, ViewModel, serviços
                      Android, navegador, motor de segmentos HLS/DASH
app/src/test/         Testes unitários (políticas puras/filtros/formatos)
.github/workflows/    Build do APK no GitHub Actions
```

- **Motores separados por dentro**: HTTP (Rust tokio/reqwest + SQLite),
  torrent (librqbit) e segmentos HLS/DASH (Kotlin) não se misturam; a
  unificação é só na interface. Quem só usa download comum não sobe
  sessão/DHT de torrent.
- O estado dos downloads e de cada segmento vive em **SQLite no lado
  Rust** — a UI só exibe fotografias de progresso (no máximo 4
  atualizações/s por item).
- Regras de decisão ficam em funções puras testáveis em JVM
  (`data/*Policy.kt`), com testes em `app/src/test/`.
- Convenções do projeto em [`AGENTS.md`](AGENTS.md) e tokens visuais em
  [`DESIGN.md`](DESIGN.md).

## Privacidade e segurança

- **Sem anúncios, sem conta, sem telemetria.** O tráfego é o que
  você pede: servidores dos links que manda baixar, páginas que abre
  no navegador interno, listas de filtros que instala e, no torrent,
  peers/trackers/DHT — com o IP visível, avisado na tela.
- **Nunca baixa sozinho**: clipboard, intent, importação e navegador
  só oferecem o fluxo com confirmação.
- **Segredos fora de UI/log/disco**: token de URL, cookie, cabeçalho
  sensível, proxy com senha e magnet com tracker não entram em rótulo,
  histórico ou mensagem. Favoritos guardam endereço canônico e
  sanitizado (sem parâmetro sensível, usuário/senha ou fragmento).
- **Backup sem segredos**: proxy, cookies/sessões, histórico e guias
  ficam fora do arquivo de backup de propósito.
- Downgrade HTTPS→HTTP é recusado nos motores HLS/DASH; no motor
  HTTP, redirect que cai para HTTP segue sem credenciais, cookies e
  cabeçalhos sensíveis. Certificado inválido cancela o carregamento
  no navegador.

## Contribuição

Issues e pull requests são bem-vindos. Antes de contribuir:

- Leia [`AGENTS.md`](AGENTS.md) (regras do projeto: lista única,
  motores separados, erro humano em PT-BR, segredos nunca em
  UI/log/disco) e [`DESIGN.md`](DESIGN.md) (tokens visuais).
- Mudança pequena e verificável por ciclo, com testes:
  `cargo test` + `cargo clippy --all-targets` no Rust e
  `./gradlew :app:testDebugUnitTest` + `./gradlew :app:lintDebug` no
  Kotlin. O CI precisa estar verde (build limpo gerando o artefato).
- Não prometa na interface o que o app não faz: limites reais são
  declarados na tela e neste README.

## Licença

Copyright (C) 2026 Deivid-p-Apps.

O FluxDL é software livre sob a **GNU General Public License, versão
3 apenas (GPL-3.0-only)** — texto completo em [`LICENSE`](LICENSE). Dependências
de terceiros e suas licenças (Apache-2.0/MIT na maioria; UniFFI em
MPL-2.0 e JNA dual LGPL/Apache, com as ressalvas) estão em
[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md).

---

Desenvolvido por Deivid-p-Apps.
