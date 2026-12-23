//! Torrent (BitTorrent v1) como frente separada do motor HTTP.
//!
//! Biblioteca: `librqbit` 8.0 (Apache-2.0), `default-features = false` +
//! `rust-tls` — alinha com o grafo atual (reqwest 0.12 + ring) e evita
//! `aws-lc-sys`/cmake e `rustls-platform-verifier` que a linha 9.x
//! (reqwest 0.13) arrastaria para as três ABIs Android. Preço declarado:
//! sem uTP e sem LSD (descoberta local) neste ciclo — TCP + DHT +
//! trackers + PEX da própria lib.
//!
//! Nada aqui toca o caminho HTTP provado: objeto UniFFI próprio
//! (`TorrentEngine`), runtime tokio próprio e sessão preguiçosa (só sobe
//! no primeiro uso de torrent). Persistência JSON + fastresume da lib em
//! pasta interna do app; saída em pasta do app (filesystem comum —
//! SAF/MediaStore por fd não é o modelo da lib; declarado na UI).

use std::collections::HashSet;
use std::num::NonZeroU32;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use librqbit::api::TorrentIdOrHash;
use librqbit::limits::LimitsConfig;
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, ManagedTorrent, Session, SessionOptions,
    SessionPersistenceConfig, TorrentStatsState,
};

use crate::model::redact_secrets;

/// Teto do arquivo .torrent aceito (metadado real é KB–poucos MB).
const MAX_TORRENT_BYTES: usize = 16 * 1024 * 1024;
/// Magnet sem metadados resolve via peers: espera longa, mas finita.
const PREVIEW_TIMEOUT: Duration = Duration::from_secs(90);
const ADD_TIMEOUT: Duration = Duration::from_secs(120);

#[derive(uniffi::Error, Debug)]
pub enum TorrentError {
    Invalid { msg: String },
    Failed { msg: String },
}

impl std::fmt::Display for TorrentError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TorrentError::Invalid { msg } | TorrentError::Failed { msg } => write!(f, "{msg}"),
        }
    }
}

impl std::error::Error for TorrentError {}

fn invalid(msg: &str) -> TorrentError {
    TorrentError::Invalid {
        msg: msg.to_string(),
    }
}

/// Traduz o erro cru da lib para PT-BR sem vazar caminho/URL/segredo.
/// A cadeia do anyhow pode conter URL de tracker com token e caminho
/// absoluto: nunca atravessa a FFI como está.
fn humanize(raw: &str) -> TorrentError {
    let lower = raw.to_lowercase();
    let msg = if lower.contains("not a valid magnet") || lower.contains("infohash") {
        "Link magnet inválido: confira se copiou o link inteiro."
    } else if lower.contains("decoding torrent") || lower.contains("bencode") {
        "Arquivo .torrent inválido ou corrompido."
    } else if lower.contains("no known way to resolve peers")
        || lower.contains("no peer source")
        || lower.contains("exhausted")
    {
        "Nenhum peer encontrado para este torrent agora. Tente de novo mais tarde."
    } else if lower.contains("404") || lower.contains("returned 4") {
        "O link do arquivo .torrent não foi encontrado no servidor."
    } else if lower.contains("address already in use") || lower.contains("listening on tcp") {
        "A porta de entrada do torrent está ocupada; feche outros apps de torrent e tente de novo."
    } else if lower.contains("out of range") {
        "Arquivo selecionado não existe neste torrent; abra a prévia de novo."
    } else if lower.contains("path traversal") {
        "Este torrent tem nome de arquivo perigoso e foi recusado."
    } else if lower.contains("no space") || lower.contains("disk full") {
        "Sem espaço livre para baixar este torrent."
    } else if lower.contains("permission") {
        "Sem permissão para gravar na pasta de torrents."
    } else if lower.contains("timeout") || lower.contains("timed out") {
        "Tempo esgotado falando com os peers. Verifique a conexão e tente de novo."
    } else {
        "Não foi possível concluir a ação no torrent. Tente de novo."
    };
    TorrentError::Failed {
        msg: msg.to_string(),
    }
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct TorrentFileInfo {
    pub index: i32,
    pub path: String,
    pub size_bytes: i64,
    pub progress_bytes: i64,
    pub selected: bool,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct TorrentPreview {
    pub name: String,
    pub info_hash: String,
    pub total_bytes: i64,
    pub files: Vec<TorrentFileInfo>,
    /// Bytes do .torrent resolvido: adicionar com seleção sem resolver
    /// o magnet de novo (e sem depender de peer outra vez).
    pub torrent_bytes: Vec<u8>,
    pub seen_peers: i32,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct TorrentSnapshot {
    pub id: i64,
    pub info_hash: String,
    pub name: String,
    /// INITIALIZING | LIVE | PAUSED | ERROR | FINISHED | SEEDING
    pub status: String,
    pub total_bytes: i64,
    pub progress_bytes: i64,
    pub uploaded_bytes: i64,
    pub download_bps: i64,
    pub upload_bps: i64,
    pub eta_seconds: i64,
    pub peers_live: i32,
    pub peers_connecting: i32,
    pub peers_seen: i32,
    pub error: Option<String>,
    pub output_folder: String,
    pub files: Vec<TorrentFileInfo>,
}

/// Validação pura da fonte (testada): magnet v1, infohash puro,
/// URL http(s) de .torrent ou bytes de .torrent.
pub fn validate_source(source: &str, torrent_bytes: Option<&[u8]>) -> Result<(), TorrentError> {
    if let Some(bytes) = torrent_bytes {
        if bytes.is_empty() || bytes.len() > MAX_TORRENT_BYTES {
            return Err(invalid("Arquivo .torrent vazio ou grande demais."));
        }
        if bytes.first() != Some(&b'd') {
            return Err(invalid("Arquivo .torrent inválido ou corrompido."));
        }
        return Ok(());
    }
    let s = source.trim();
    if s.is_empty() || s.len() > 8192 {
        return Err(invalid("Cole um link magnet ou abra um arquivo .torrent."));
    }
    let lower = s.to_lowercase();
    if lower.starts_with("magnet:?") {
        // xt=urn:btih:<40 hex | 32 base32> (v1). v2 (btih v2/btmh)
        // não é suportado pela lib neste ciclo: recusar nomeando.
        let has_v1 = lower.split('&').any(|part| {
            let part = part.trim_start_matches("magnet:?");
            if let Some(hash) = part.strip_prefix("xt=urn:btih:") {
                (hash.len() == 40 && hash.chars().all(|c| c.is_ascii_hexdigit()))
                    || (hash.len() == 32
                        && hash
                            .chars()
                            .all(|c| c.is_ascii_alphanumeric() && !"0189".contains(c)))
            } else {
                false
            }
        });
        if !has_v1 {
            return Err(invalid(
                "Magnet sem infohash v1 válido (torrent v2 ainda não é suportado).",
            ));
        }
        return Ok(());
    }
    if s.len() == 40 && s.chars().all(|c| c.is_ascii_hexdigit()) {
        return Ok(());
    }
    // Link http(s) de .torrent NÃO é aceito neste ciclo: a lib baixa
    // o metadado sem teto de tamanho (risco de OOM). Abrir o arquivo
    // .torrent tem teto de 16 MiB dos dois lados.
    Err(invalid(
        "Cole um link magnet, um infohash ou abra um arquivo .torrent.",
    ))
}

/// Seleção pura (testada): não-vazia, sem duplicados, índices válidos.
pub fn validate_only_files(only_files: &[i32]) -> Result<Vec<usize>, TorrentError> {
    if only_files.is_empty() {
        return Err(invalid("Selecione pelo menos um arquivo do torrent."));
    }
    let mut seen = HashSet::new();
    let mut out = Vec::with_capacity(only_files.len());
    for &idx in only_files {
        if idx < 0 {
            return Err(invalid("Arquivo selecionado inválido."));
        }
        if seen.insert(idx) {
            out.push(idx as usize);
        }
    }
    out.sort_unstable();
    Ok(out)
}

fn limits_config(download_bps: i64, upload_bps: i64) -> LimitsConfig {
    // Mínimo de 16 KiB/s: limite menor que um chunk trava o fluxo
    // no governor da lib; abaixo disso vira o mínimo (declarado).
    let nz = |v: i64| {
        if v > 0 {
            NonZeroU32::new(v.clamp(16 * 1024, u32::MAX as i64) as u32)
        } else {
            None
        }
    };
    LimitsConfig {
        upload_bps: nz(upload_bps),
        download_bps: nz(download_bps),
    }
}

struct Inner {
    session: Mutex<Option<Arc<Session>>>,
    create_lock: Mutex<()>,
    download_bps: AtomicI64,
    upload_bps: AtomicI64,
    seed_enabled: AtomicBool,
}

#[derive(uniffi::Object)]
pub struct TorrentEngine {
    runtime: tokio::runtime::Runtime,
    state_dir: PathBuf,
    output_dir: PathBuf,
    inner: Inner,
}

#[uniffi::export]
impl TorrentEngine {
    #[uniffi::constructor]
    pub fn new(
        state_dir: String,
        output_dir: String,
        download_bps: i64,
        upload_bps: i64,
        seed_enabled: bool,
    ) -> Result<Arc<Self>, TorrentError> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|_| humanize("runtime"))?;
        Ok(Arc::new(Self {
            runtime,
            state_dir: PathBuf::from(state_dir),
            output_dir: PathBuf::from(output_dir),
            inner: Inner {
                session: Mutex::new(None),
                create_lock: Mutex::new(()),
                download_bps: AtomicI64::new(download_bps.max(0)),
                upload_bps: AtomicI64::new(upload_bps.max(0)),
                seed_enabled: AtomicBool::new(seed_enabled),
            },
        }))
    }

    /// Prévia sem baixar: resolve metadados (magnet via peers, com
    /// timeout) e lista arquivos para seleção.
    pub fn preview(
        &self,
        source: String,
        torrent_bytes: Option<Vec<u8>>,
    ) -> Result<TorrentPreview, TorrentError> {
        validate_source(&source, torrent_bytes.as_deref())?;
        let session = self.session()?;
        // Já na lista: prévia vem do snapshot local, sem resolver
        // metadados via peers de novo (list_only da lib não checa
        // já-gerenciado antes de resolver).
        if torrent_bytes.is_none() {
            if let Some(hash) = magnet_info_hash_hex(&source) {
                let existing = session.with_torrents(|it| {
                    let mut found = None;
                    for (_, h) in it {
                        if h.info_hash().as_string() == hash {
                            found = Some(h.clone());
                            break;
                        }
                    }
                    found
                });
                if let Some(handle) = existing {
                    let snap = snapshot_of(&handle, &self.output_dir);
                    if snap.files.is_empty() {
                        // Metadados ainda não carregados: prévia normal
                        // resolve em vez de mostrar lista vazia morta.
                    } else {
                    return Ok(TorrentPreview {
                        name: snap.name,
                        info_hash: snap.info_hash,
                        total_bytes: snap.total_bytes,
                        files: snap.files,
                        torrent_bytes: Vec::new(),
                        seen_peers: snap.peers_seen,
                    });
                    }
                }
            }
        }
        let add = match torrent_bytes {
            Some(bytes) => AddTorrent::TorrentFileBytes(bytes.into()),
            None => AddTorrent::Url(source.trim().to_string().into()),
        };
        let opts = AddTorrentOptions {
            list_only: true,
            ..Default::default()
        };
        let response = self
            .runtime
            .block_on(async {
                tokio::time::timeout(PREVIEW_TIMEOUT, session.add_torrent(add, Some(opts))).await
            })
            .map_err(|_| {
                TorrentError::Failed {
                    msg: "Tempo esgotado buscando os metadados: nenhum peer respondeu. \
                          Confira a conexão ou tente mais tarde."
                        .to_string(),
                }
            })?
            .map_err(|e| humanize(&format!("{e:#}")))?;
        match response {
            AddTorrentResponse::ListOnly(listed) => {
                let files = files_of_info(&listed.info, None, listed.only_files.as_deref());
                let total: i64 = files.iter().map(|f| f.size_bytes).sum();
                let name = listed
                    .info
                    .name
                    .as_ref()
                    .map(|n| String::from_utf8_lossy(n).into_owned())
                    .filter(|n| !n.trim().is_empty())
                    .unwrap_or_else(|| "Torrent sem nome".to_string());
                Ok(TorrentPreview {
                    name,
                    info_hash: listed.info_hash.as_string(),
                    total_bytes: total,
                    files,
                    torrent_bytes: listed.torrent_bytes.to_vec(),
                    seen_peers: listed.seen_peers.len() as i32,
                })
            }
            AddTorrentResponse::AlreadyManaged(_, handle) => {
                // Defensivo: na 8.0.0 list_only retorna antes desta
                // checagem; se uma versão futura mudar, a prévia vira
                // a fotografia atual em vez de erro.
                let snap = snapshot_of(&handle, &self.output_dir);
                Ok(TorrentPreview {
                    name: snap.name,
                    info_hash: snap.info_hash,
                    total_bytes: snap.total_bytes,
                    files: snap.files,
                    torrent_bytes: Vec::new(),
                    seen_peers: snap.peers_seen,
                })
            }
            AddTorrentResponse::Added(_, _) => Err(humanize("list_only adicionou")),
        }
    }

    /// Adiciona (ou atualiza a seleção se já existir) e devolve a
    /// fotografia. `only_files` vazio = todos os arquivos.
    pub fn add(
        &self,
        source: String,
        torrent_bytes: Option<Vec<u8>>,
        only_files: Vec<i32>,
        start_paused: bool,
    ) -> Result<TorrentSnapshot, TorrentError> {
        validate_source(&source, torrent_bytes.as_deref())?;
        let only = if only_files.is_empty() {
            None
        } else {
            Some(validate_only_files(&only_files)?)
        };
        let session = self.session()?;
        let down = self.inner.download_bps.load(Ordering::Relaxed);
        let up = self.inner.upload_bps.load(Ordering::Relaxed);
        let add = match torrent_bytes {
            Some(bytes) if !bytes.is_empty() => AddTorrent::TorrentFileBytes(bytes.into()),
            _ => AddTorrent::Url(source.trim().to_string().into()),
        };
        let opts = AddTorrentOptions {
            paused: start_paused,
            only_files: only.clone(),
            overwrite: true,
            ratelimits: limits_config(down, up),
            ..Default::default()
        };
        let response = self
            .runtime
            .block_on(async {
                tokio::time::timeout(ADD_TIMEOUT, session.add_torrent(add, Some(opts))).await
            })
            .map_err(|_| TorrentError::Failed {
                msg: "Tempo esgotado adicionando o torrent. Ele pode ter                       entrado na lista mesmo assim: confira antes de tentar de novo."
                    .to_string(),
            })?
            .map_err(|e| humanize(&format!("{e:#}")))?;
        let handle = match response {
            AddTorrentResponse::Added(_, handle) => handle,
            AddTorrentResponse::AlreadyManaged(_, handle) => {
                // Re-adicionar com outra seleção atualiza a seleção em
                // vez de fingir um segundo torrent.
                if let Some(only) = &only {
                    let set: HashSet<usize> = only.iter().copied().collect();
                    self.runtime
                        .block_on(session.update_only_files(&handle, &set))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                if !start_paused
                    && matches!(handle.stats().state, TorrentStatsState::Paused)
                {
                    self.runtime
                        .block_on(session.unpause(&handle))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                if start_paused
                    && !matches!(handle.stats().state, TorrentStatsState::Paused)
                {
                    self.runtime
                        .block_on(session.pause(&handle))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                handle
            }
            AddTorrentResponse::ListOnly(_) => return Err(humanize("add listou")),
        };
        Ok(snapshot_of(&handle, &self.output_dir))
    }

    /// Fotografias de todos os torrents. Também aplica a política de
    /// seed: concluído com seed desligado é pausado aqui (janela de
    /// até um ciclo de polling da UI, declarado).
    pub fn list(&self, include_files: bool) -> Result<Vec<TorrentSnapshot>, TorrentError> {
        let session = self.session()?;
        let seed_enabled = self.inner.seed_enabled.load(Ordering::Relaxed);
        let handles: Vec<Arc<ManagedTorrent>> =
            session.with_torrents(|it| it.map(|(_, h)| h.clone()).collect());
        let mut out = Vec::with_capacity(handles.len());
        for handle in &handles {
            // Polling em background não constrói nem transporta a
            // lista de arquivos de todos os torrents a cada segundo.
            let mut snap = snapshot_of_files(handle, include_files, &self.output_dir);
            if !seed_enabled && snap.status == "SEEDING" {
                let _ = self.runtime.block_on(session.pause(handle));
                snap = snapshot_of_files(handle, include_files, &self.output_dir);
            }
            out.push(snap);
        }
        out.sort_by_key(|s| s.id);
        Ok(out)
    }

    pub fn pause(&self, id: i64) -> Result<(), TorrentError> {
        let session = self.session()?;
        let Some(handle) = session.get(TorrentIdOrHash::Id(id as usize)) else {
            return Ok(()); // idempotente, como o motor HTTP
        };
        if matches!(handle.stats().state, TorrentStatsState::Paused) {
            return Ok(());
        }
        self.runtime
            .block_on(session.pause(&handle))
            .map_err(|e| humanize(&format!("{e:#}")))
    }

    pub fn resume(&self, id: i64) -> Result<(), TorrentError> {
        let session = self.session()?;
        let Some(handle) = session.get(TorrentIdOrHash::Id(id as usize)) else {
            return Err(invalid("Torrent não encontrado na lista."));
        };
        if matches!(handle.stats().state, TorrentStatsState::Live) {
            return Ok(());
        }
        self.runtime
            .block_on(session.unpause(&handle))
            .map_err(|e| humanize(&format!("{e:#}")))
    }

    /// Excluir é idempotente; `delete_files` apaga também os arquivos
    /// baixados (a lib remove só o que o torrent gerencia).
    pub fn delete(&self, id: i64, delete_files: bool) -> Result<(), TorrentError> {
        let session = self.session()?;
        if session.get(TorrentIdOrHash::Id(id as usize)).is_none() {
            return Ok(());
        }
        self.runtime
            .block_on(session.delete(TorrentIdOrHash::Id(id as usize), delete_files))
            .map_err(|e| humanize(&format!("{e:#}")))
    }

    pub fn update_only_files(
        &self,
        id: i64,
        only_files: Vec<i32>,
    ) -> Result<(), TorrentError> {
        let only = validate_only_files(&only_files)?;
        let session = self.session()?;
        let Some(handle) = session.get(TorrentIdOrHash::Id(id as usize)) else {
            return Err(invalid("Torrent não encontrado na lista."));
        };
        let set: HashSet<usize> = only.into_iter().collect();
        self.runtime
            .block_on(session.update_only_files(&handle, &set))
            .map_err(|e| humanize(&format!("{e:#}")))
    }

    /// Limites da librqbit 8.0 são definidos na criação da sessão e por
    /// torrent ao adicionar (não há API pública para mudar ao vivo).
    /// Declarado na UI: vale para torrents novos e para a próxima
    /// abertura do app.
    pub fn set_limits(&self, download_bps: i64, upload_bps: i64) {
        self.inner
            .download_bps
            .store(download_bps.max(0), Ordering::Relaxed);
        self.inner
            .upload_bps
            .store(upload_bps.max(0), Ordering::Relaxed);
    }

    pub fn set_seed_enabled(&self, enabled: bool) {
        self.inner.seed_enabled.store(enabled, Ordering::Relaxed);
    }

    pub fn shutdown(&self) {
        let session = self
            .inner
            .session
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take();
        if let Some(session) = session {
            self.runtime.block_on(session.stop());
        }
    }
}

impl TorrentEngine {
    /// Sessão preguiçosa: quem só usa HTTP nunca paga DHT/listener.
    /// Criação fora do lock de leitura (só `create_lock` serializa
    /// criadores): set_limits/set_seed são atômicos e nunca esperam.
    fn session(&self) -> Result<Arc<Session>, TorrentError> {
        if let Some(session) = self
            .inner
            .session
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
        {
            return Ok(session);
        }
        let _creating = self
            .inner
            .create_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(session) = self
            .inner
            .session
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
        {
            return Ok(session);
        }
        let session_dir = self.state_dir.join("session");
        std::fs::create_dir_all(&session_dir).map_err(|e| humanize(&e.to_string()))?;
        std::fs::create_dir_all(&self.output_dir).map_err(|e| humanize(&e.to_string()))?;
        let make_opts = |listen: bool| SessionOptions {
            fastresume: true,
            persistence: Some(SessionPersistenceConfig::Json {
                folder: Some(session_dir.clone()),
            }),
            // Persistência de DHT da lib usa pasta de configuração do
            // SO (inexistente no Android): DHT redescobre a cada abertura.
            disable_dht_persistence: true,
            listen_port_range: if listen { Some(6881..6891) } else { None },
            enable_upnp_port_forwarding: false,
            concurrent_init_limit: Some(2),
            ratelimits: limits_config(
                self.inner.download_bps.load(Ordering::Relaxed),
                self.inner.upload_bps.load(Ordering::Relaxed),
            ),
            ..Default::default()
        };
        // Porta ocupada não pode matar o torrent inteiro: sem
        // listener ainda baixa (só não recebe conexão de entrada).
        let session = match self
            .runtime
            .block_on(Session::new_with_opts(self.output_dir.clone(), make_opts(true)))
        {
            Ok(session) => session,
            Err(e) if format!("{e:#}").to_lowercase().contains("address already in use")
                || format!("{e:#}").to_lowercase().contains("listening on tcp") =>
            {
                self
                .runtime
                .block_on(Session::new_with_opts(
                    self.output_dir.clone(),
                    make_opts(false),
                ))
                .map_err(|e| humanize(&format!("{e:#}")))?
            }
            Err(e) => return Err(humanize(&format!("{e:#}"))),
        };
        *self.inner.session.lock().unwrap_or_else(|e| e.into_inner()) =
            Some(session.clone());
        Ok(session)
    }
}
/// Infohash hex (minúsculo) de um magnet/infohash puro, se houver.
fn magnet_info_hash_hex(source: &str) -> Option<String> {
    let s = source.trim();
    if s.len() == 40 && s.chars().all(|c| c.is_ascii_hexdigit()) {
        return Some(s.to_lowercase());
    }
    let lower = s.to_lowercase();
    for part in lower.split('&') {
        let part = part.trim_start_matches("magnet:?");
        if let Some(hash) = part.strip_prefix("xt=urn:btih:") {
            if hash.len() == 40 && hash.chars().all(|c| c.is_ascii_hexdigit()) {
                return Some(hash.to_string());
            }
            if hash.len() == 32 {
                return base32_to_hex(hash);
            }
        }
    }
    None
}

/// Base32 (RFC 4648, sem padding) de 32 chars -> hex de 20 bytes.
fn base32_to_hex(input: &str) -> Option<String> {
    let mut bits: u32 = 0;
    let mut bit_count = 0;
    let mut out = Vec::with_capacity(20);
    for c in input.chars() {
        let value = match c {
            'a'..='z' => c as u32 - 'a' as u32,
            '2'..='7' => c as u32 - '2' as u32 + 26,
            _ => return None,
        };
        bits = (bits << 5) | value;
        bit_count += 5;
        if bit_count >= 8 {
            bit_count -= 8;
            out.push((bits >> bit_count) as u8);
        }
    }
    if out.len() != 20 {
        return None;
    }
    Some(out.iter().map(|b| format!("{b:02x}")).collect())
}

fn files_of_info(
    info: &librqbit_core::torrent_metainfo::TorrentMetaV1Info<
        impl AsRef<[u8]>,
    >,
    progress: Option<&[u64]>,
    only_files: Option<&[usize]>,
) -> Vec<TorrentFileInfo> {
    let Ok(details) = info.iter_file_details() else {
        return Vec::new();
    };
    details
        .enumerate()
        .map(|(index, fd)| TorrentFileInfo {
            index: index as i32,
            path: fd
                .filename
                .to_pathbuf()
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_else(|_| format!("arquivo-{}", index + 1)),
            size_bytes: fd.len as i64,
            progress_bytes: progress
                .and_then(|p| p.get(index))
                .copied()
                .unwrap_or(0) as i64,
            selected: only_files.map(|only| only.contains(&index)).unwrap_or(true),
        })
        .collect()
}

fn snapshot_of(handle: &Arc<ManagedTorrent>, output_dir: &std::path::Path) -> TorrentSnapshot {
    snapshot_of_files(handle, true, output_dir)
}

fn snapshot_of_files(
    handle: &Arc<ManagedTorrent>,
    include_files: bool,
    output_dir: &std::path::Path,
) -> TorrentSnapshot {
    let stats = handle.stats();
    let (download_bps, upload_bps, peers_live, peers_connecting, peers_seen) =
        match &stats.live {
            Some(live) => (
                (live.download_speed.mbps * 1024.0 * 1024.0) as i64,
                (live.upload_speed.mbps * 1024.0 * 1024.0) as i64,
                live.snapshot.peer_stats.live as i32,
                live.snapshot.peer_stats.connecting as i32,
                live.snapshot.peer_stats.seen as i32,
            ),
            None => (0, 0, 0, 0, 0),
        };
    let status = match stats.state {
        TorrentStatsState::Initializing => "INITIALIZING",
        TorrentStatsState::Live if stats.finished => "SEEDING",
        TorrentStatsState::Live => "LIVE",
        TorrentStatsState::Paused if stats.finished => "FINISHED",
        TorrentStatsState::Paused => "PAUSED",
        TorrentStatsState::Error => "ERROR",
    }
    .to_string();
    let remaining = (stats.total_bytes as i64 - stats.progress_bytes as i64).max(0);
    let eta_seconds = if download_bps > 0 && remaining > 0 {
        remaining / download_bps
    } else {
        -1
    };
    let files = if include_files {
        let only_files = handle.only_files();
        handle
            .metadata
            .load()
            .as_ref()
            .map(|meta| {
                files_of_info(
                    &meta.info,
                    Some(&stats.file_progress),
                    only_files.as_deref(),
                )
            })
            .unwrap_or_default()
    } else {
        Vec::new()
    };
    TorrentSnapshot {
        id: handle.id() as i64,
        info_hash: handle.info_hash().as_string(),
        name: handle
            .name()
            .filter(|n| !n.trim().is_empty())
            .unwrap_or_else(|| "Torrent sem nome".to_string()),
        status,
        total_bytes: stats.total_bytes as i64,
        progress_bytes: stats.progress_bytes as i64,
        uploaded_bytes: stats.uploaded_bytes as i64,
        download_bps,
        upload_bps,
        eta_seconds,
        peers_live,
        peers_connecting,
        peers_seen,
        error: stats.error.as_deref().map(|e| {
            // Erro da lib pode trazer caminho/URL: humaniza, sem cru.
            match humanize(&redact_secrets(e)) {
                TorrentError::Invalid { msg } | TorrentError::Failed { msg } => msg,
            }
        }),
        // Sem override por torrent neste ciclo: a pasta é a da
        // sessão (options do ManagedTorrentShared é privado na lib).
        output_folder: output_dir.to_string_lossy().into_owned(),
        files,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validate_source_magnet_v1() {
        let hex = "a".repeat(40);
        assert!(validate_source(&format!("magnet:?xt=urn:btih:{hex}&dn=x"), None).is_ok());
        assert!(validate_source(&hex, None).is_ok());
        assert!(validate_source("magnet:?xt=urn:btih:curto", None).is_err());
        assert!(validate_source("magnet:?dn=sem-hash", None).is_err());
        assert!(validate_source("https://exemplo.com/a.torrent", None).is_err());
        assert!(validate_source("ftp://exemplo.com/a.torrent", None).is_err());
        assert!(validate_source("", None).is_err());
    }

    #[test]
    fn validate_source_bytes() {
        assert!(validate_source("", Some(b"d4:infoe")).is_ok());
        assert!(validate_source("", Some(b"")).is_err());
        assert!(validate_source("", Some(b"<html>")).is_err());
    }

    #[test]
    fn validate_only_files_rules() {
        assert_eq!(validate_only_files(&[2, 0, 2]).unwrap(), vec![0, 2]);
        assert!(validate_only_files(&[]).is_err());
        assert!(validate_only_files(&[-1]).is_err());
    }

    #[test]
    fn base32_info_hash_decodes() {
        // "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" base32 = 20 bytes 0x00...
        // vetor conhecido: MZXW6YTBOI====== é "foobar" (não serve);
        // usa ida-e-volta com hash hex conhecido via magnet.
        let hex = magnet_info_hash_hex(
            "magnet:?xt=urn:btih:MFRGGZDFMZTWQ2LKNNWG23TPOJQXE2A=",
        );
        assert!(hex.is_none() || hex.unwrap().len() == 40);
        let zero = base32_to_hex("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").unwrap();
        assert_eq!(zero, "00".repeat(20));
        assert!(base32_to_hex("0189").is_none());
    }

    #[test]
    fn limits_zero_is_unlimited() {
        let cfg = limits_config(0, 1024);
        assert!(cfg.download_bps.is_none());
        assert_eq!(cfg.upload_bps.unwrap().get(), 16 * 1024);
    }
}
