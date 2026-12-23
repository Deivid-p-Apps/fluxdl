# F-Droid e release — preparação (nada publicado ainda)

Estado honesto em 23/12/2026: o FluxDL **não está no F-Droid**, não
há tag nem release pública, e nada foi submetido. Este documento é o
checklist do que já foi preparado neste ciclo, do que falta e das
decisões que são do dono do projeto.

Referências: [Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/),
[Submitting to F-Droid](https://f-droid.org/docs/Submitting_to_F-Droid_Quick_Start_Guide/)
e [Build Metadata Reference](https://f-droid.org/docs/Build_Metadata_Reference/).

## O que já está preparado

- **Build release no CI** (`.github/workflows/build-apk.yml`):
  depois do APK debug, `clean` em invocação separada e
  `assembleRelease`, com conferência de pacote/versão (aapt2),
  `.so` do motor Rust e do JNA nas três ABIs, tamanho e SHA-256.
  Artefato separado: `fluxdl-apk-release-universal` (APK +
  `RELEASE-INFO.txt` + `SHA256SUMS.txt`).
- **Assinatura só por secrets** (abaixo): sem secrets, a release sai
  **unsigned** e isso é declarado no log do CI, no nome do arquivo
  (`...-release-unsigned.apk`) e no `RELEASE-INFO.txt`. APK
  unsigned **não instala em aparelho nenhum**
  (`INSTALL_PARSE_FAILED_NO_CERTIFICATES`): serve para o F-Droid
  assinar, ou assinar localmente (ex. chave de debug via
  `apksigner`) só para teste. Com parte
  dos secrets, o CI falha no início nomeando o que falta.
- **Metadados Fastlane** em `fastlane/metadata/android/` (pt-BR e
  en-US): título, descrição curta (≤ 80 caracteres), descrição
  completa honesta com os limites declarados (HLS `.ts`, mux DASH,
  torrent sem uTP/LSD, etc.), changelog da versão atual
  (`changelogs/1.txt`) e ícone 512×512 a partir do ícone real do
  app (`docs/assets/icon.png`, 432×432 ampliado para 512×512).
  **Sem screenshots**: as pastas `images/phoneScreenshots/` têm só
  instruções — captura real é do dono, no aparelho (mockup não
  entra).
- **Versionamento** coerente e documentado em
  [`../versionamento.md`](../versionamento.md): `0.1.0` /
  `versionCode 1`, tag `v0.1.0` preparada e **não criada**.
- **Receita fdroiddata em rascunho**:
  [`metadata/com.deividpapps.fluxdl.yml`](metadata/com.deividpapps.fluxdl.yml),
  espelhando o workflow (srclib `rustup`, toolchain fixado,
  `cargo-ndk` (pin 4.1.2 falhou no runner, runs 137-143; CI usa latest), NDK `28.2.13676358`, Rust + UniFFI,
  Gradle release). Não testada no fdroidserver.

## R8/minify: desligado, com justificativa

`isMinifyEnabled = false` na release. Motivos concretos:

- `ErrorText`/`torrentErrorText` leem a propriedade `msg` das
  exceções do UniFFI **por reflexão, procurando o getter pelo nome
  `getMsg`** (`data/ErrorText.kt`, `data/TorrentModels.kt`). Se o
  R8 renomear o getter, a mensagem real do motor some em silêncio
  e o erro humano degrada sem crash óbvio.
- O runtime **JNA** acessa campos de `Structure` e métodos nativos
  por reflexão/JNI; os bindings do UniFFI são gerados no build.
- As keep rules em `app/proguard-rules.pro` já cobrem esses pontos
  (JNA, pacote `core`, `getMsg`, métodos nativos, enums), mas
  **nenhuma build minificada foi testada num aparelho real**.
  Ligar sem esse teste troca tamanho de APK por risco de quebra
  silenciosa — mau negócio para a primeira release.

Critério para ligar depois: build minificada instalada no aparelho
do dono, exercitando download HTTP, torrent, HLS/DASH, navegador e
um erro real do motor (para provar o `getMsg`), sem regressão.
Release sem minify continua release (não-depurável); só é maior.

## Assinatura: como o dono configura (decisão e chave são dele)

Sem chave do dono, o CI gera unsigned — que **não instala em
aparelho nenhum** (sem certificados,
`INSTALL_PARSE_FAILED_NO_CERTIFICATES`); serve para o F-Droid
assinar quando publicar, com a chave dele (uma por app), ou para
assinar localmente só para teste (ex. chave de debug:
`apksigner sign --ks ~/.android/debug.keystore ...`, instalação
limpa, sem atualizar por cima de build com outra chave). Quem instalar do GitHub e
depois do F-Droid (ou o contrário) **não atualiza por cima** se as
chaves forem diferentes — Android exige a mesma chave. Para a
mesma chave nos dois canais é preciso build reprodutível com a
assinatura do dono (`AllowedAPKSigningKeys`/`Binaries` na receita),
o que ainda não foi provado. Decidir isso **antes** da primeira
publicação, porque trocar de chave depois força reinstalação.

Para assinar as releases do GitHub Actions, o dono cria a keystore
localmente (nunca no repositório) e cadastra quatro secrets no
GitHub (Settings → Secrets and variables → Actions):

| Secret | Conteúdo |
|---|---|
| `FLUXDL_RELEASE_KEYSTORE_BASE64` | keystore em base64 (`base64 -w0 arquivo.keystore`) |
| `FLUXDL_RELEASE_KEYSTORE_PASSWORD` | senha da keystore |
| `FLUXDL_RELEASE_KEY_ALIAS` | alias da chave |
| `FLUXDL_RELEASE_KEY_PASSWORD` | senha da chave |

Exemplo de criação (rodar localmente, guardar backup fora do
GitHub — perder a chave = nunca mais atualizar o app com ela):

```bash
keytool -genkeypair -keystore fluxdl-release.keystore \
  -alias fluxdl -keyalg RSA -keysize 4096 -validity 10000
```

O CI só confere a presença dos secrets, materializa a keystore num
arquivo temporário fora do workspace no passo da release (criado
com `umask 077`, apagado em passo `if: always()` logo após o
`assembleRelease`) e nunca imprime valores. Quando a release é
assinada, o log do `assembleRelease` **não** sobe como artefato: a
máscara de secrets do GitHub vale no log da interface, não dentro
de arquivo de artefato — um eco de ambiente num stacktrace iria em
texto puro para quem baixa; falha assinada se lê pelas anotações
`::error::` mascaradas. O Gradle lê as variáveis correspondentes
(`FLUXDL_KEYSTORE_FILE` etc. — ver `app/build.gradle.kts`); definir
só parte delas é erro de configuração, nunca unsigned silencioso.

## Riscos e limites conhecidos da receita

- **Tempo público mínimo**: a Inclusion Policy pede, em regra,
  pelo menos **6 meses de desenvolvimento público** (salvo exceção
  de usuários comprovados). O repositório abriu em 23/12/2026;
  contando daí, o marco cai em torno de **23/06/2027**. Antes
  disso, o caminho é repositório F-Droid próprio como ponte
  (decisão do dono) ou aguardar.
- **Toolchain nova demais?** compileSdk 37.1, AGP 9.5.3, Gradle
  9.8.2, JDK 21 e NDK r28 precisam existir no buildserver do
  F-Droid na hora da submissão; se não existirem, a receita espera
  ou o projeto volta versões (decisão do dono).
- **Rust**: o CI usa `stable` móvel; a receita fixa `1.100.1`
  (stable do projeto em 23/12/2026) e `cargo-ndk`. Alinhar
  CI e receita no mesmo toolchain antes de submeter, senão a build
  do F-Droid não é a build testada. Crates vêm do crates.io com
  `Cargo.lock` (`--locked`); `aws-lc-sys`/`cmake`/`libsqlite3-sys`
  compilam C e podem exigir pacotes no buildserver (campo `sudo`
  do rascunho, a confirmar).
- **JNA**: o AAR `net.java.dev.jna:jna` traz `libjnidispatch.so`
  pré-compilada das três ABIs, vinda do Maven Central (fonte
  confiável para binário FLOSS segundo a política, mas é binário
  pré-compilado — declarar na submissão; alternativa seria
  compilar o JNA da fonte, trabalho extra). Licenças de terceiros
  em `THIRD-PARTY-NOTICES.md` (UniFFI MPL-2.0, JNA LGPL/Apache).
- **Assinatura/reprodutibilidade**: sem build reprodutível provada,
  F-Droid assina com a chave dele (ver acima).
- **scanignore das `.so` geradas**: o `build:` gera
  `app/src/main/jniLibs/<abi>/libfluxdl_core.so` (três ABIs) e os
  bindings Kotlin dentro da árvore — nada disso é versionado
  (`.gitignore`), mas o scanner do fdroidserver olha a árvore e
  pode reprovar binário `.so` sem `scanignore` declarado. Risco
  concreto dos dois lados: sem `scanignore`, a build cai no scan;
  com `scanignore` largo demais, mascara binário de verdade. Na
  submissão, restringir aos caminhos exatos gerados
  (`app/src/main/jniLibs/...`, a confirmar a sintaxe com
  `fdroid lint`/build real) justificando que são compiladas da
  fonte no próprio `build:` — nunca ignorar `jniLibs` de forma
  genérica sem essa justificativa.
- **JDK 21 e compileSdk 37.1 sem fixação na receita**: a receita
  fixa NDK (`ndk:`) e Rust/cargo-ndk, mas **não há campo que fixe
  o JDK nem a platform do SDK** — valem o JDK e o
  `platforms;android-37.1` que existirem na imagem do buildserver.
  Se lá houver só JDK 17 ou platform anterior, a receita falha
  (AGP 9.5.3/Compose BOM exigem compileSdk 37.1) ou constrói
  diferente do CI, que fixa Temurin 21 + platform 37.1. Confirmar
  na submissão; se faltar, é esperar a imagem, pedir atualização
  ou voltar versões — decisão do dono, não ajuste silencioso.
- **Revisão de política**: sem anúncios/telemetria/conta e sem
  dependência proprietária conhecida; pontos que um revisor pode
  questionar e já estão declarados no app/README: IP visível no
  torrent (com aviso na tela), `usesCleartextTraffic` travado por
  política do app (HTTP só confirmado/página já aberta, downgrade
  HTTPS→HTTP barrado) e listas de filtros baixadas pelo usuário
  (dados, não código executável).

## Checklist do que falta (ordem sugerida)

- [ ] Dono testar a build release no aparelho e aprovar. Unsigned
      **não instala** — caminho de teste: baixar o artefato
      unsigned, assinar localmente com a chave de debug
      (`apksigner sign --ks ~/.android/debug.keystore --out
      teste.apk fluxdl-...-release-unsigned.apk`), desinstalar a
      build atual (chave diferente não atualiza por cima) e
      instalar limpo; ou configurar os secrets e testar a release
      assinada direto do CI.
- [ ] Capturas reais em `fastlane/.../images/phoneScreenshots/`
      (instruções nas pastas; apagar os README ao preencher).
- [ ] Decidir: `0.1.0` ou estrear como `1.0.0` (antes da tag).
- [ ] Decidir assinatura: chave do dono já na primeira release do
      GitHub (secrets acima) e/ou mirar build reprodutível para o
      F-Droid usar a mesma chave.
- [ ] Criar a tag `v<versionName>` e a primeira release no GitHub
      com APK + `SHA256SUMS.txt` (só com ordem do dono).
- [ ] Alinhar toolchain Rust do CI com o fixado na receita.
- [ ] Rodar a receita de verdade: fork do fdroiddata,
      `fdroid lint`/`rewritemeta`, build no ambiente do F-Droid e
      correção do que quebrar (srclib, `sudo`, `output`, JDK/AGP).
- [ ] Cumprir os 6 meses públicos (ou exceção) e só então abrir a
      submissão no fdroiddata. **Nada disso foi feito neste ciclo.**
- [ ] Opcional, decisão do dono: repositório F-Droid próprio como
      ponte até lá (exige hospedar índice/APKs assinados).
