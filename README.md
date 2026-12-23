# FluxDL

Gerenciador de downloads para Android, sem anúncios: interface em
**Kotlin + Jetpack Compose (Material 3)** e motor de download em
**Rust (tokio + reqwest/rustls)**, ligados por **UniFFI**. O estado dos
downloads e de cada segmento vive em **SQLite no lado Rust** — a UI só
exibe fotografias de progresso (no máximo 4 atualizações/s por item).

## O que já funciona (Fase 1)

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
- Arquivos grandes (> 4 GB, escritas posicionais em `u64`), checagem de
  espaço livre e **verificação opcional de SHA-256**.
- Redirects, cookies, cabeçalhos personalizados, autenticação via
  cabeçalhos e **proxy**.
- Segundo plano: *User-Initiated Data Transfer jobs* no Android 14+ e
  foreground service (`dataSync`) nas versões anteriores, com
  notificação de progresso e ações pausar/retomar/cancelar.
- Arquivos salvos em `Downloads/FluxDL` via **MediaStore** (Android
  10+) ou pasta SAF escolhida; o descritor de arquivo é entregue ao Rust.
- Links recebidos pelo **menu Compartilhar**, por **links abertos no
  navegador** e pela **área de transferência** (com o app aberto).
- Opções: somente no Wi-Fi, agendamento e retomada após reiniciar.
- Telas: Downloads em **lista única** (HTTP e torrent lado a lado,
  mesmo card/detalhe; gráfico de velocidade em matriz de pontos,
  busca, filtros por chip — Todos/Ativos/Na fila/Concluídos/Com
  erro/Torrent —, ordenação e seleção múltipla mista), Detalhes
  únicos com seções por tipo (segmentos/URL/cabeçalhos/hash no HTTP;
  peers/seed/arquivos/ratio no torrent), Novo download em fluxo
  único (link, magnet, infohash ou arquivo .torrent detectados no
  mesmo campo, prévia de arquivos antes de baixar), menu lateral
  (Downloads, Navegador, importar/exportar, fixados, categorias,
  recentes) e Configurações (Aparência, Downloads, Torrents,
  Navegador, Bloqueador, Conexões, Armazenamento, Notificações,
  Backup e restauração, Sobre). Tema escuro padrão (`#151515`/`#2A2A2A`),
  modos Sistema/Claro/Escuro, cor de destaque, pt-BR em `strings.xml`,
  estados vazio/carregando/erro e acessibilidade (descrições e alvos
  grandes).

## Favoritos, guia anônima e backup

- **Favoritos do navegador**: adicionar a página atual pelo menu,
  gerenciar numa folha (editar nome/endereço, excluir com desfazer
  que sobrevive a fechar a folha/rotação, abrir na guia atual ou em
  nova guia — no teto de guias recusa com aviso, sem sequestrar a
  atual) e atalhos na página inicial interna. Endereço guardado é
  canônico e sanitizado (sem parâmetro sensível, usuário/senha ou
  fragmento; userinfo sem esquema é recusado, nunca vira busca),
  com dedupe canônico e teto de 100. Segredo embutido no caminho
  do endereço não é detectável e fica como salvo (declarado na UI).
- **Guia anônima**: não grava histórico, não é restaurada ao reabrir
  o app, não captura miniatura, bloqueia captura/recentes enquanto
  ativa (FLAG_SECURE) e a WebView roda sem cache de recursos, DOM
  storage, database, cookie de terceiro e preenchimento automático;
  usuário salvo de autenticação HTTP não é pré-preenchido e cópia
  de link é marcada sensível. Fechar a última limpa cache HTTP e
  dados de formulário globais. Limites do Android declarados em
  todos os caminhos de entrada e na home/menu da guia (sem promessa
  de "sem dados guardados"): cookie de primeira parte, alguns dados
  de site (IndexedDB/service worker), cache de rede e credencial
  HTTP lembrada pela plataforma são globais do app — o site pode
  reconhecer a sessão das guias normais; teclado pode guardar o
  digitado, cópia vai pro clipboard do sistema, download entra na
  lista única (notificação pode mostrar o nome) e favorito salvo
  fica salvo. Limpar histórico e dados apaga o que é do app.
- **Backup/restauração** (Configurações): arquivo JSON versionado
  via SAF com configurações, favoritos e listas de filtros por
  endereço (conteúdo baixa só após confirmar a prévia; lista HTTP
  fica pra instalação manual e não ocupa vaga do teto). Proxy,
  cookies/sessões, histórico, guias, pasta SAF e fixados ficam fora
  de propósito; segredo no caminho do endereço de lista/favorito
  viaja como está (declarado). Importar valida schema estrito/
  versão/tetos (arquivo > 1 MB é erro próprio), mostra prévia
  informada (valor atual → valor do backup, nome/domínio das
  listas incl. renomeada, favorito que sai com domínio+caminho
  sem token, favorito renomeado/reordenado) e só aplica na
  confirmação; exportar valida tamanho/roundtrip antes de abrir
  o destino (grande demais recusa sem gravar arquivo morto);
  restauração roda fora da composição com trava
  anti-concorrência, resultado parcial nomeado e feedback que
  sobrevive a sair da tela.

## Como compilar (APK)

A compilação é feita pelo **GitHub Actions**
(`.github/workflows/build-apk.yml`): a cada push na `main` (ou disparo
manual) ele roda os testes e `clippy` do Rust, compila o núcleo para
`arm64-v8a`, `armeabi-v7a` e `x86_64` com `cargo-ndk` (NDK r28),
gera os bindings Kotlin do UniFFI, roda os testes unitários e o
Android Lint e monta o APK de debug **universal**.

> Baixe o artefato **`fluxdl-apk-debug-universal`** na aba *Actions*
> da execução correspondente, extraia o `app-debug.apk` e instale no
> aparelho.

## Estrutura

```
rust/fluxdl_core/     Motor Rust: fila, segmentos, retomada, SQLite, UniFFI
app/src/main/java/    Kotlin/Compose: telas, ViewModel, serviços Android
app/src/test/         Testes unitários da UI (filtros/formatos/categorias)
.github/workflows/    Build do APK no GitHub Actions
```

## Verificações

- Rust: `cargo test` (servidor HTTP local: conclusão segmentada,
  pausa/retomada, servidor sem `Range`, `ETag` alterado, queda de
  conexão com retry, hash divergente) e `cargo clippy --all-targets`.
- Kotlin: `:app:testDebugUnitTest` (ViewModel/filtros) e
  `:app:lintDebug`.

## Pendente (fases seguintes, conforme o plano)

- **Fase 2:** navegador interno com captura de links, player de mídia
  e widget de lista.
- **Fase 3:** torrents/magnet (avaliação de `librqbit`).

## Extras

- Sem bibliotecas sem uso: entram apenas Compose/Material 3,
  activity-compose, lifecycle-compose, core/splashscreen, ícones
  estendidos e JNA (runtime do UniFFI). Versões conferidas no Google
  Maven/Maven Central (Compose BOM 2026.11.01, compileSdk 37).

---

Desenvolvido por Deivid-p-Apps.

## Torrent

Motor separado do HTTP por dentro (a interface é a lista única),
com **librqbit 8.0.0** (Apache-2.0,
https://github.com/ikatson/rqbit) embutida no crate Rust: magnet,
infohash ou arquivo `.torrent`, prévia com seleção de arquivos,
progresso/peers/velocidades, pausar/retomar/excluir, seed ao concluir
e limites de velocidade. Sessão persistida (JSON + fastresume) em
pasta interna; arquivos em `Android/data/.../files/Download/Torrent`.
Limites declarados deste ciclo: BitTorrent v1, TCP+DHT+trackers (sem
uTP/LSD — a linha 9.x da lib arrasta aws-lc/cmake para o Android;
UPnP desligado, sem listener se a porta estiver ocupada), link
http(s) de .torrent não é aceito (a lib baixaria o metadado sem teto;
abra o arquivo, teto de 16 MiB), limites de velocidade valem para
torrents novos e mudar o limite não afeta já adicionados até a próxima abertura
(mínimo 16 KiB/s), torrent não segue o "somente Wi-Fi" nem o proxy
dos downloads comuns, semear continua até pausar (sem teto de razão/
tempo), adicionar pausado ainda resolve metadados via peers, e dois
torrents com o mesmo nome de arquivo na pasta Torrent podem colidir.
No torrent, o IP do aparelho fica visível para peers, trackers e
DHT; a tela avisa isso sempre e a prévia só busca metadados após
toque explícito.

**Aviso — torrent privado não é respeitado:** a librqbit 8.0.0
ignora a flag `private` do metainfo; DHT e PEX continuam ligados
mesmo em torrent privado (não há opção pública por torrent para
desligar). O detalhe mostra esse aviso quando o torrent é
privado. Não use o FluxDL para torrent de tracker privado se a
descoberta por DHT/PEX for um problema.

Detalhe do torrent (mesma tela única): status com baixado/
restante/ETA sobre os arquivos **selecionados** (rótulo muda para
"(total)" quando não há seleção conhecida), velocidades, enviado,
razão, tempo ativo/semeando medido nesta sessão do app; árvore de
arquivos/pastas com checkbox tri-state, expandir/recolher, busca
sem acento, filtro concluídos/pendentes, progresso por arquivo,
selecionar todos/nenhum, aplicar seleção sem pausar e abrir
arquivo concluído (teto de 2.000 linhas renderizadas, declarado
na tela); trackers mascarados como `esquema://host[:porta]`
(caminho/query/userinfo, que podem conter passkey, nunca são
exibidos nem guardados; host com underscore é exibido, host
IDN/Unicode não é mascarável com segurança e entra na
contagem declarada de não exibidos, junto com o que passar
do teto de 64 trackers exibidos — lista vazia só significa
"nenhum tracker" quando nada foi omitido; registro antigo
ou cortado é declarado como lista possivelmente incompleta)
e estado de DHT/PEX/LSD — os trackers
exibidos espelham a fonte que a biblioteca recebeu (arquivo
`.torrent` ⇒ só o announce dele; magnet ⇒ só os `tr=`), e
re-adicionar um torrent já existente não troca esse registro;
peers só como totais (ativos/conectando/fila/mortos/vistos) e só
com o torrent ativo — pausado/inicializando mostra "—", nunca
zero inventado; partes verificadas/total, tamanho da parte e
gráfico de **proporção** (o mapa parte a parte não é exposto pela
biblioteca, então a posição de cada parte não é mostrada).
Seeders/leechers separados, disponibilidade, peers individuais,
estado por tracker e prioridade por arquivo também não são
expostos pela librqbit 8.0.0 e são declarados como limite na
tela, nunca estimados.

## Vídeo HLS e DASH

Vídeo transmitido em partes (HLS/.m3u8) baixa de verdade: na folha de
vídeos do navegador (ou colando o link), escolha a qualidade
(resolução/bitrate) e o FluxDL baixa os segmentos — com chave AES-128
pública quando a playlist declara, init fMP4 e byte-range — e junta
num arquivo tocável. É item da lista única (mesmo card/detalhe, chip
HLS), com progresso por segmentos/bytes, pausar/retomar/cancelar/
excluir, background/notificação compartilhados e retomada após morte
do processo (segmentos prontos não rebaixam).

Decisão de formato (honesta, nunca fingir MP4): o arquivo final é o
formato real dos pedaços, declarado no download — segmentos TS viram
`.ts` concatenado (abre em VLC/MX Player; o player padrão nem sempre
abre), fMP4 (EXT-X-MAP) vira `.mp4` fragmentado, AAC/MP3 puros viram
`.aac`/`.mp3`. Remux TS→MP4 via MediaExtractor/MediaMuxer foi
descartado neste ciclo: depende do codec (H.264/AAC ok, HEVC/AC-3
falham por aparelho), exige reescrever timestamps/B-frames e, sem
aparelho para provar, entregaria MP4 quebrado com nome bonito;
biblioteca de mux (ffmpeg) é pesada e de licença incompatível com o
rumo F-Droid.

Limites declarados: transmissão ao vivo (sem fim declarado), DRM
(SAMPLE-AES/FairPlay/Widevine) e qualidade com áudio em trilha
separada são recusados com explicação; legendas separadas não são
baixadas; na importação em lote o .m3u8 baixa na melhor qualidade sem
áudio separado; 1 conexão por vídeo HLS (até 2 ao mesmo tempo), sem o
limite de velocidade/agendamento do motor HTTP; com proxy ligado nas
Configurações o HLS recusa/pausa em vez de vazar fora do proxy
(ressalva: ligar o proxy no meio pausa antes do próximo pedaço, mas
o pedido já em voo naquele instante pode terminar fora do proxy).
Vídeo DASH (.mpd) também baixa de verdade, no mesmo motor de
segmentos do HLS: na folha de vídeos do navegador, colando o link,
pelo clipboard ou na importação (melhor qualidade), escolha a
qualidade (resolução/bitrate/codecs) e o FluxDL baixa init+segmentos
fMP4 de vídeo e áudio (SegmentTemplate com $Number$/$Time$/
$RepresentationID$/$Bandwidth$, SegmentTimeline, SegmentList,
SegmentBase/arquivo único, BaseURL em cascata) e junta vídeo+áudio
num MP4 único via MediaMuxer do Android quando os codecs são os
típicos (H.264/H.265 + AAC). É item da lista única (chip DASH), com
a mesma política de segurança do HLS (redirect https→http
recusado no manifesto e nos pedaços, anti-SSRF, cookie só por
origem, token fora de UI/log), progresso
por segmentos/bytes, pausar/retomar/cancelar/excluir,
background/notificação e retomada após morte do processo.

Limites declarados do DASH: o mux via MediaMuxer **não foi provado
em aparelho neste ciclo** — se ele falhar no aparelho, ou se os
codecs em MP4 não forem juntáveis pelo Android (VP9/AV1/Opus/AC-3
em `video/mp4`/`audio/mp4`), a entrega é em **dois arquivos
declarados no item** (vídeo `.mp4` + áudio `-audio.m4a` ao lado),
nunca vídeo mudo sem aviso; só vídeo entrega o MP4 fragmentado e
só áudio entrega `.m4a`. Trilha **WebM é recusada** com explicação
(não vira dois arquivos). Transmissão ao vivo (type=dynamic), DRM
(ContentProtection em vídeo/áudio; só em legenda não derruba o
vídeo), manifesto com vários Periods, SegmentTemplate/SegmentList
sem `initialization` e pedaço/arquivo único (SegmentBase) acima de
**1 GiB** são recusados com explicação; legendas não são baixadas;
de vários idiomas de áudio baixa o principal (Role main, senão o
primeiro), declarado na folha de qualidade e no rótulo; BaseURL ou
segmento `http` a partir de manifesto `https` é recusado, e
redirect https→http de manifesto/pedaço também é recusado (sem
downgrade de conteúdo; vale p/ HLS pelo mesmo motor); tetos de
manifesto/segmentos (por trilha e **global, somando todas as
qualidades** — o áudio principal é reservado antes do vídeo, então
manifesto com qualidades demais oferece as maiores que cabem no
teto **com áudio**, e a folha avisa quantas menores foram
cortadas)/duração (declarada e calculada) recusam com explicação,
nunca truncam em silêncio; a montagem pré-checa espaço livre
(pico de ~2× os pedaços em qualquer entrega, contando a cópia p/
o destino no mesmo volume; espaço livre desconhecido/0 não pula
a checagem) e apaga temporários ao consumir.
