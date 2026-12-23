# Avisos de terceiros (THIRD-PARTY NOTICES)

Copyright (C) 2026 Deivid-p-Apps. O FluxDL é distribuído sob GPL-3.0-only.

O FluxDL é distribuído sob a **GNU General Public License, versão 3
(GPL-3.0-only)** — texto completo em [`LICENSE`](LICENSE). Este arquivo lista
as dependências principais declaradas nos manifests do repositório
(`app/build.gradle.kts`, `build.gradle.kts` e
`rust/fluxdl_core/Cargo.toml`/`Cargo.lock`) e a licença de cada uma.
Nenhuma delas impede a distribuição do conjunto sob GPL-3.0; as
exceções e escolhas estão declaradas abaixo, sem esconder nada.

> Escopo honesto: esta é a lista das dependências **principais/diretas**.
> O grafo transitivo completo (centenas de crates e artefatos AndroidX)
> é resolvido pelo Cargo/Gradle a partir dos manifests; antes de uma
> release binária pública, gere o inventário completo a partir do
> build (ex.: `cargo about`/`cargo license` e o relatório de licenças
> do Gradle) e confira item a item. As versões abaixo conferem com os
> manifests e com o `Cargo.lock` versionado (inclui os crates de
> torrent).

## Android / Kotlin (`app/build.gradle.kts`)

| Dependência | Versão declarada | Licença | Compatível com GPL-3.0? |
|---|---|---|---|
| Jetpack Compose (BOM; ui, ui-graphics, foundation, material3, material-icons-extended) | BOM 2026.11.01 | Apache-2.0 | Sim |
| AndroidX core-ktx | 1.20.0 | Apache-2.0 | Sim |
| AndroidX core-splashscreen | 1.2.0 | Apache-2.0 | Sim |
| AndroidX activity-compose | 1.13.0 | Apache-2.0 | Sim |
| AndroidX lifecycle-runtime-compose / lifecycle-viewmodel-compose | 2.11.1 | Apache-2.0 | Sim |
| JNA (`net.java.dev.jna:jna`, runtime do UniFFI) | 5.19.1 | **LGPL-2.1-or-later OU Apache-2.0** (dual, à escolha de quem redistribui) | Sim — para a combinação com o FluxDL vale a opção **Apache-2.0** |
| JUnit | 4.13.2 | EPL-1.0 | Somente testes (`testImplementation`); não vai no APK |

Ferramentas de build (não são código do app): Android Gradle Plugin
9.5.3 e Kotlin 2.5.0 (Apache-2.0), Gradle 9.8.2 via wrapper
(Apache-2.0).

## Rust (`rust/fluxdl_core/Cargo.toml`)

| Crate | Versão | Licença | Compatível com GPL-3.0? |
|---|---|---|---|
| librqbit (torrent) | =8.0.0 | Apache-2.0 | Sim |
| librqbit-core / -dht / -peer-protocol / -tracker-comms / -bencode | =4.1.0 / =5.2.0 / =4.2.0 / =2.1.0 / =3.0.1 | Apache-2.0 | Sim |
| UniFFI (uniffi, uniffi_core, uniffi_bindgen, uniffi_macros) | 0.29.5 (lock) | **MPL-2.0** | Sim, com a ressalva abaixo |
| tokio | 1.55.0 (lock) | MIT | Sim |
| reqwest (rustls) | 0.12.28 (lock) | MIT OR Apache-2.0 | Sim |
| futures-util | 0.3.34 (lock) | MIT OR Apache-2.0 | Sim |
| rusqlite + libsqlite3-sys (`bundled`) | 0.44.0 / 0.41.0 (lock) | MIT; o SQLite embutido é **domínio público** | Sim |
| serde / serde_json | 1.0.230 / 1.0.157 (lock) | MIT OR Apache-2.0 | Sim |
| sha2 | 0.11.3 (lock) | MIT OR Apache-2.0 | Sim |
| libc | 0.2.192 (lock) | MIT OR Apache-2.0 | Sim |

### Ressalva UniFFI (MPL-2.0)

O UniFFI é MPL-2.0, copyleft **por arquivo**. A MPL-2.0 é compatível
com a GPL-3.0 pelo mecanismo de *Secondary Licenses* (seções 1.12 e
3.3 da MPL-2.0), desde que o código MPL não esteja marcado como
"Incompatible With Secondary Licenses" — o UniFFI usa o cabeçalho
padrão da MPL-2.0, sem essa marcação. Na prática: os arquivos do
UniFFI continuam disponíveis sob MPL-2.0, e o trabalho combinado
(FluxDL) é distribuído sob GPL-3.0. Os bindings Kotlin gerados pelo
UniFFI durante o build são gerados, não versionados neste repositório.

### Ressalva JNA (dual LGPL/Apache)

O JNA é dual: LGPL-2.1-or-later **ou** Apache-2.0, à escolha de quem
redistribui (declarado no POM publicado no Maven Central). Para a
combinação com o FluxDL sob GPL-3.0, a opção exercida é a Apache-2.0.

