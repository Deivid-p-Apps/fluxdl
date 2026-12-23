//! FluxDL — motor de downloads segmentados em Rust.
//!
//! A interface Android (Kotlin/Compose) conversa com este núcleo somente
//! pela ponte UniFFI (`ffi`): o estado persistido e os segmentos vivem no
//! SQLite (`db`), e o progresso volta por callback (máx. 4/s por item).

uniffi::setup_scaffolding!();

pub mod db;
pub mod engine;
pub mod ffi;
pub mod model;
pub mod ratelimit;
pub mod target;
pub mod torrent;
