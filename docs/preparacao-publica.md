# Preparação para abertura pública

## Varredura de segredos (23/12/2026)
Método: todos os blobs únicos do histórico git local (116 commits, 617 blobs, ~21 MB, incluindo binários), mensagens de commit, nomes de arquivo, autores e arquivos atuais; padrões de token de provedores, chave privada, JWT, credencial em URL, e-mail real, CPF/telefone, keystore/.env. Resultado: nenhum segredo real; hits foram fixtures de teste com hosts de exemplo. Ressalva: varredura por padrões não é garantia absoluta; antes de virar a chave, conferir o lado GitHub (branches remotas, issues/PRs, logs e artefatos do Actions).

## Descrição proposta do repositório
Gerenciador de downloads Android open source e sem anúncios: HTTP segmentado, torrent magnet/.torrent, vídeo HLS/DASH e navegador com bloqueador de anúncios — tudo numa lista única. Kotlin/Compose + Rust. GPL-3.0-only, F-Droid em preparação.

EN: Open-source, ad-free Android download manager: segmented HTTP downloads, BitTorrent magnet/.torrent, HLS/DASH video and a browser with ad blocker — all in a single list. Kotlin/Compose + Rust. GPL-3.0-only, F-Droid in preparation.

## Topics propostos
android, download-manager, torrent, bittorrent, magnet-link, hls, dash, adblocker, browser, kotlin, jetpack-compose, rust, uniffi, open-source, gpl-3, material3, android-app
(sem `fdroid` até publicar de fato, para não induzir)

## Pendências conhecidas
`Cargo.lock` resolvido (inclui crates de torrent) commitado em 23/12/2026. Preparação de release/F-Droid feita em 23/12/2026 (build release no CI unsigned sem secrets, metadados Fastlane, receita fdroiddata em rascunho): ver `docs/fdroid/README.md`. Restam as decisões/testes do dono, capturas reais, tag/release e os 6 meses públicos — nada publicado/submetido.
