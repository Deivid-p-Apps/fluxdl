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
- Telas: Início (gráfico de velocidade em matriz de pontos, busca,
  filtros, ordenação, seleção múltipla), Detalhes (mapa das conexões,
  gráfico, URL, pasta, cabeçalhos, hash, log de erros), Novo download
  (folha inferior), menu lateral (categorias, fixados, recentes) e
  Configurações (Aparência, Downloads, Conexões, Armazenamento,
  Notificações, Avançado). Tema escuro padrão (`#151515`/`#2A2A2A`),
  modos Sistema/Claro/Escuro, cor de destaque, pt-BR em `strings.xml`,
  estados vazio/carregando/erro e acessibilidade (descrições e alvos
  grandes).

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
