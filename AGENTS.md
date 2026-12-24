# FluxDL — regras do projeto (para qualquer IA/dev)

Gerenciador de downloads Android sem anúncios: Kotlin + Compose
(Material 3) e motor Rust via UniFFI. Leia também `DESIGN.md`
(tokens visuais) e o `README.md` (o que já funciona e limites).

## Processo

- Ciclo Criador + Crítico rigoroso: nada é aprovado abaixo de
  **9,5/10** (precisão, qualidade técnica, robustez, eficiência,
  requisitos). Crítico não facilita nota; falha vira correção.
- **CI verde antes de merge** na `main` (`.github/workflows/build-apk.yml`:
  testes Rust + clippy, testes unitários Kotlin com `clean` antes,
  Lint, APK universal). Verde com cache mascarando erro não conta:
  o build que vale é o limpo que gerou o artefato.
- Mudança pequena e verificável por ciclo; merge do ciclo concluído
  e branch apagada. Não inventar métrica, screenshot ou resultado:
  o que não compilou/testou é declarado como tal.

## Produto (não negociável)

- **Lista única**: downloads HTTP, torrents, HLS e DASH na mesma lista, mesmo
  card, mesmo detalhe (seções condicionais por tipo), mesmo fluxo
  de adicionar. Tipo é detalhe do item (chip/filtro), nunca uma
  tela separada. Navegação principal é o drawer (Downloads,
  Navegador, Importar/Exportar, Configurações, categorias).
- **Motores separados por dentro**: HTTP (Rust tokio/reqwest,
  SQLite), torrent (librqbit) e segmentos HLS/DASH (Kotlin,
  `SegmentRuntime`) não se misturam; unificação é só UI/Kotlin.
  Quem só usa download comum não sobe sessão/DHT torrent.
- **Nunca baixar sozinho**: clipboard, intent, importação e
  navegador só oferecem/abrem o fluxo com confirmação. Prévia de
  torrent busca metadados (expõe IP) só após toque explícito, e o
  aviso de IP fica visível onde torrent é adicionado/detalhado.
- **Erro humano**, com próximo passo quando houver: nunca texto
  cru de exceção, classe, `msg=` ou JSON na tela/log de UI.
  Strings de UI em `strings.xml` (pt-BR em `values/`, inglês em
  `values-en/`, paridade de chaves/placeholders sempre), sem texto
  solto no código. Limite declarado: mensagens que nascem nos
  motores/humanizador fora do `strings.xml` ainda são pt-BR mesmo
  com a interface em inglês (ver README).
- **Segredos nunca em UI/log/disco**: token de URL, cookie, header
  sensível, proxy com senha e magnet com tracker não entram em
  rótulo, histórico, hash persistido ou mensagem. Clipboard
  ignorado guarda só SHA-256 da chave.
- Sem anúncios, sem conta, sem telemetria. Arquivo do usuário só
  é apagado com confirmação nomeando o que sai.

## Código

- Regra de decisão vai para função pura testável em JVM
  (`data/*Policy.kt`, `data/UnifiedDownloads.kt` etc.) com teste
  em `app/src/test/`; tela só exibe e roteia. Teste puro é trava:
  não se convence, se corrige o código ou o teste com motivo.
- Estado derivado (filtro/contagem/ordenação) é calculado no
  ViewModel fora da main thread, nunca na composição a cada tick.
- Acessibilidade nos componentes novos/alterados: alvo ≥ 48dp,
  `contentDescription`/semântica TalkBack, contraste ≥ 4,5:1,
  fonte grande e 320dp sem estourar (FlowRow/ellipsis quando
  precisar). Cor nunca é o único sinal de status.
- Background/notificação: foreground service/job e resumo único
  não podem regredir; torrent ativo (incl. seed) segura o processo,
  sessão quebrada não segura para sempre.
- Não adicionar biblioteca sem uso comprovado; versões conferidas
  no Google Maven/Maven Central.

## Comandos reais

```bash
# CI (GitHub Actions) é quem compila o APK universal; local:
cd rust/fluxdl_core && cargo test && cargo clippy --all-targets
./gradlew :app:clean
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug   # exige bindings UniFFI + jniLibs gerados
```

Bindings Kotlin do UniFFI e `jniLibs` são gerados no CI a partir
do Rust — não são versionados nem editados à mão.
