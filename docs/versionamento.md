# Versionamento do FluxDL

Fonte única da versão: `app/build.gradle.kts`
(`versionCode`/`versionName` em `defaultConfig`). O crate Rust
(`rust/fluxdl_core/Cargo.toml`) acompanha o mesmo `versionName`,
mas quem manda para o Android/F-Droid é o Gradle.

## Estado atual

- `versionName = "0.1.0"`, `versionCode = 1` — coerentes entre si e
  com o Cargo (`0.1.0`). É a primeira versão pública preparada;
  ainda **não** há tag nem release publicada.
- Se o dono quiser estrear como `1.0.0`, a troca é antes da primeira
  tag (depois dela, `versionCode` nunca volta).

## Esquema

- `versionName`: SemVer `MAIOR.MENOR.CORREÇÃO`.
  - MAIOR: mudança incompatível (ex.: formato de backup/estado que
    versões antigas não leem, remoção de funcionalidade).
  - MENOR: funcionalidade nova compatível.
  - CORREÇÃO: só correções.
  - Pré-lançamento, se um dia houver, com sufixo (`0.2.0-beta.1`);
    o F-Droid ordena por `versionCode`, não pelo nome.
- `versionCode`: inteiro **monotônico, +1 a cada release pública**,
  nunca reutilizado nem diminuído (o Android recusa atualização com
  código menor/igual em vários fluxos, e o F-Droid usa o código como
  identidade da build). Não codifica o SemVer de propósito: esquema
  simples evita colisão quando um hotfix sai fora de ordem.
  - Builds de CI/debug entre releases **não** sobem o código; só a
    release pública sobe. Quem instala artefato de CI por cima do
    outro está fora do fluxo de atualização suportado.
- APK universal único (arm64-v8a + armeabi-v7a + x86_64): um só
  `versionCode` para todas as ABIs, sem split por arquitetura.
  Se um dia houver splits, o esquema muda antes (código por ABI) e
  este documento é atualizado no mesmo ciclo.

## Checklist de release (quando o dono decidir publicar)

1. Subir `versionName`/`versionCode` no `app/build.gradle.kts`
   (e o `version` do Cargo, para acompanhar).
2. Escrever o changelog da versão em
   `fastlane/metadata/android/pt-BR/changelogs/<versionCode>.txt`
   e `en-US/changelogs/<versionCode>.txt` (curto, honesto, sem
   prometer o que não entrou).
3. CI verde na `main` com o artefato
   `fluxdl-apk-release-universal` conferido (tamanho, ABIs,
   assinatura — ver `.github/workflows/build-apk.yml`).
4. Criar a tag `v<versionName>` (ex.: `v0.1.0`) apontando para o
   commit da release. **A tag ainda não foi criada** — a receita do
   F-Droid (`docs/fdroid/`) já referencia `v0.1.0` como rascunho.
5. Publicar a release no GitHub com o APK assinado e o
   `SHA256SUMS.txt` do artefato, se a assinatura do dono estiver
   configurada (secrets — ver `docs/fdroid/README.md`).
6. Atualizar a receita do F-Droid com a nova versão/commit quando
   ela for submetida (AutoUpdateMode/UpdateCheckMode só depois da
   primeira publicação, decisão do dono).

## O que não fazer

- Não reutilizar `versionCode` de uma release já distribuída, mesmo
  que ela seja retirada.
- Não mudar `applicationId` (`com.deividpapps.fluxdl`): é a
  identidade do app no Android e no F-Droid; trocar = app novo,
  sem caminho de atualização.
- Não publicar APK assinado com chave diferente esperando
  atualização por cima: Android exige a mesma chave (ver assinatura
  em `docs/fdroid/README.md`).
