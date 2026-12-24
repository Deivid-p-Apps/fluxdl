//! Torrent (BitTorrent v1) como frente separada do motor HTTP.
//!
//! Biblioteca: `librqbit` 8.0 (Apache-2.0), `default-features = false` +
//! `rust-tls` — alinha com o grafo atual (reqwest 0.12 + ring) e evita
//! `aws-lc-sys`/cmake e `rustls-platform-verifier` que a linha 9.x
//! (reqwest 0.13) arrastaria para as três ABIs Android. Preço declarado:
//! sem uTP e sem LSD (descoberta local) neste ciclo — TCP + DHT +
//! trackers + PEX da própria lib.
//!
//! AVISO private: a librqbit 8.0.0 IGNORA a flag `private` do
//! metainfo — DHT e PEX são incondicionais na sessão e não há
//! opção pública por torrent para desligá-los. Torrent privado
//! aqui NÃO tem a proteção do tracker privado: a UI/README
//! declaram isso; nenhum texto pode dizer o contrário.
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
    Invalid { code: String, msg: String },
    Failed { code: String, msg: String },
}

impl std::fmt::Display for TorrentError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TorrentError::Invalid { msg, .. } | TorrentError::Failed { msg, .. } => write!(f, "{msg}"),
        }
    }
}

impl std::error::Error for TorrentError {}

fn invalid(msg: &str) -> TorrentError {
    TorrentError::Invalid {
        code: "invalid".to_string(),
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
        code: "failed".to_string(),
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
    /// Estimativa grosseira sobre o restante TOTAL (piso).
    /// A UI não exibe este valor: o ETA exibido é único e
    /// calculado no Kotlin sobre o escopo selecionado.
    pub eta_seconds: i64,
    pub peers_live: i32,
    pub peers_connecting: i32,
    pub peers_seen: i32,
    pub peers_queued: i32,
    pub peers_dead: i32,
    /// Peças verificadas (só com o torrent vivo; -1 = a lib não
    /// expõe fora do estado live — nunca estimado por bytes).
    pub checked_pieces: i64,
    /// Bytes buscados na rede nesta sessão da lib (-1 fora do live).
    pub fetched_bytes: i64,
    /// Do metainfo capturado na prévia/add (0 = desconhecido, ex.:
    /// torrent restaurado de versão anterior sem o registro).
    pub piece_length_bytes: i64,
    pub total_pieces: i64,
    /// Trackers como esquema://host[:porta] (caminho/query/userinfo
    /// podem carregar passkey: nunca atravessam para UI/disco).
    /// None = desconhecido (poll leve ou torrent sem registro);
    /// Some(vazio) = a fonte atual declarou nenhum tracker —
    /// distinguir os dois impede o merge de ressuscitar tracker
    /// apagado. Estado por tracker a lib não expõe.
    pub trackers: Option<Vec<String>>,
    /// Trackers declarados que NÃO aparecem na lista: >= 0 é
    /// "pelo menos N" omitidos (host não mascarável com
    /// segurança, ex.: IDN, ou lista cortada no teto de 64);
    /// -1 = desconhecido (poll leve/sem registro, acompanha
    /// trackers=None); -2 = lista pode estar incompleta sem
    /// contagem (registro legado ou exame cortado). Lista
    /// vazia com hidden != 0 NUNCA é "nenhum tracker".
    pub trackers_hidden: i32,
    /// -1 desconhecido, 0 não, 1 sim (private=1 do metainfo).
    /// ATENÇÃO: a lib ignora essa flag — DHT/PEX continuam
    /// ligados mesmo com 1; o campo serve para a UI AVISAR.
    pub private_torrent: i32,
    /// Preenchidos pela camada Kotlin (tempo medido na sessão do
    /// app; a lib não expõe tempo ativo/seeding). -1 aqui.
    pub active_seconds: i64,
    pub seeding_seconds: i64,
    pub error: Option<String>,
    pub output_folder: String,
    pub files: Vec<TorrentFileInfo>,
}

/// Normalização única da fonte (testada), aplicada uma vez na
/// entrada de preview/add e defensivamente nas funções puras:
/// apara espaços ao redor e baixa o scheme `magnet:?`
/// (case-insensitive). Sem isso, `MAGNET:?tr=…&xt=…` passava na
/// validação mas a librqbit recusava (`starts_with("magnet:")`
/// minúsculo) e o `tr=` inicial se perdia no strip do prefixo
/// em `magnet_trackers` (tracker some sem contar omitido).
/// O restante é preservado byte a byte: chaves/valores são
/// case-sensitive e o hash base32 precisa ficar maiúsculo.
pub fn normalize_source(source: &str) -> String {
    let s = source.trim();
    match s.get(..8) {
        Some(prefix) if prefix.eq_ignore_ascii_case("magnet:?") => {
            format!("magnet:?{}", &s[8..])
        }
        _ => s.to_string(),
    }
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
    let s = normalize_source(source);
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

/// Metadados de detalhe que a API pública da librqbit 8.0.0 não
/// expõe de um torrent já adicionado (trackers ficam em campo
/// privado do `ManagedTorrentShared`; tamanho da peça só no
/// metainfo). Capturados da fonte que o usuário forneceu (magnet
/// `tr=` / announce do .torrent) na prévia/add e guardados num
/// sidecar nosso, já mascarados. Torrent restaurado sem registro:
/// vazio/0 e a UI declara desconhecido — nunca inventado.
#[derive(Clone, Debug, Default, serde::Serialize, serde::Deserialize)]
struct TorrentDetailMeta {
    trackers: Vec<String>,
    /// Omitidos da lista (ver TorrentSnapshot::trackers_hidden).
    /// Ausente = sidecar legado, que descartava não-mascarável
    /// em silêncio: -2 (incompleto), nunca 0 fingindo completo.
    #[serde(default = "default_trackers_hidden")]
    trackers_hidden: i32,
    piece_length_bytes: i64,
    #[serde(default)]
    private_torrent: Option<bool>,
}

fn default_trackers_hidden() -> i32 {
    -2
}

/// Teto de registros do sidecar (órfão não cresce para sempre).
const MAX_DETAIL_ENTRIES: usize = 512;

const MAX_TRACKERS: usize = 64;

/// Teto de leitura do sidecar ANTES do parse: arquivo crafted de
/// GBs nunca é lido/parseado inteiro (512 registros legítimos
/// cabem com folga). Acima disso, detalhe vira desconhecido.
const MAX_DETAIL_BYTES: usize = 16 * 1024 * 1024;

/// Teto do piece length aceito (real: KiBs–dezenas de MiB).
/// Valor crafted perto de i64::MAX transbordava total_pieces.
const MAX_PIECE_LENGTH_BYTES: i64 = 256 * 1024 * 1024;

/// Saturação u64 -> i64 (cast direto virava negativo em crafted).
fn sat_i64(v: u64) -> i64 {
    v.min(i64::MAX as u64) as i64
}

/// Saturação usize -> i32 para contagens de peers/arquivos.
fn sat_i32(v: usize) -> i32 {
    v.min(i32::MAX as usize) as i32
}

/// Total de peças sem overflow: divisão em u64 com teto, resultado
/// saturado em i64. piece_length fora de 1..=MAX vira 0 (desconhecido).
fn total_pieces_of(total_bytes: u64, piece_length_bytes: i64) -> i64 {
    if total_bytes == 0 || !(1..=MAX_PIECE_LENGTH_BYTES).contains(&piece_length_bytes) {
        return 0;
    }
    let piece = piece_length_bytes as u64;
    sat_i64(total_bytes.div_ceil(piece))
}

/// Piece length saneado: fora de 1..=MAX vira 0 (desconhecido).
fn sane_piece_length(v: i64) -> i64 {
    if (1..=MAX_PIECE_LENGTH_BYTES).contains(&v) {
        v
    } else {
        0
    }
}

/// Lê no máximo `cap` bytes; arquivo maior devolve None sem
/// alocar o tamanho dele (metadata primeiro, leitura limitada
/// depois — troca do arquivo entre os dois não fura o teto).
fn read_capped(path: &std::path::Path, cap: usize) -> Option<Vec<u8>> {
    use std::io::Read;
    let meta = std::fs::metadata(path).ok()?;
    if !meta.is_file() || meta.len() > cap as u64 {
        return None;
    }
    let mut file = std::fs::File::open(path).ok()?;
    let mut buf = Vec::with_capacity(meta.len() as usize);
    file.by_ref().take(cap as u64 + 1).read_to_end(&mut buf).ok()?;
    if buf.len() > cap {
        return None;
    }
    Some(buf)
}

/// Parse + validação do sidecar (puro, testado): chave precisa
/// ser infohash v1 (40 hex, normalizada lowercase, duplicata de
/// caixa resolve determinístico pela ordem ordenada); trackers
/// examinados com teto antes de iterar/mascarar; piece_length
/// com teto. Qualquer desvio descarta só o registro ruim.
fn parse_details(bytes: &[u8]) -> std::collections::HashMap<String, TorrentDetailMeta> {
    if bytes.len() > MAX_DETAIL_BYTES {
        return Default::default();
    }
    let loaded: std::collections::HashMap<String, TorrentDetailMeta> =
        serde_json::from_slice(bytes).unwrap_or_default();
    let mut entries: Vec<(String, TorrentDetailMeta)> = loaded.into_iter().collect();
    entries.sort_by(|a, b| a.0.cmp(&b.0));
    let mut out = std::collections::HashMap::new();
    for (key, mut value) in entries {
        if out.len() >= MAX_DETAIL_ENTRIES {
            break;
        }
        let valid_key = key.len() == 40 && key.bytes().all(|b| b.is_ascii_hexdigit());
        if !valid_key {
            continue;
        }
        // Re-mascara o que veio do disco: sidecar de versão antiga
        // ou adulterado nunca exibe passkey na UI. Teto de itens
        // examinados ANTES de iterar (lista crafted de milhões).
        // O que cai na re-máscara ou no teto conta como omitido;
        // resto não examinado vira -2 (incompleto sem contagem).
        let mut clean = Vec::new();
        let mut hidden = value.trackers_hidden;
        let examined = value.trackers.len().min(MAX_TRACKERS * 4);
        for tracker in value.trackers.iter().take(examined) {
            if tracker.len() <= 2048 {
                push_tracker(&mut clean, &mut hidden, tracker);
            } else if hidden >= 0 {
                hidden = hidden.saturating_add(1);
            }
        }
        if value.trackers.len() > examined {
            hidden = -2;
        }
        value.trackers = clean;
        value.trackers_hidden = hidden;
        value.piece_length_bytes = sane_piece_length(value.piece_length_bytes);
        out.entry(key.to_lowercase()).or_insert(value);
    }
    out
}

/// `esquema://host[:porta]` ou None. Caminho, query e userinfo de
/// tracker podem carregar passkey/token: cortados sempre.
pub fn mask_tracker(raw: &str) -> Option<String> {
    let raw = raw.trim();
    let (scheme, rest) = raw.split_once("://")?;
    let scheme = scheme.to_lowercase();
    if !matches!(scheme.as_str(), "udp" | "http" | "https" | "ws" | "wss") {
        return None;
    }
    // Autoridade termina no primeiro separador de caminho/query.
    // Qualquer outro caractere estranho (; % \\ etc.) invalida o
    // host inteiro: tracker crafted nunca vaza passkey para
    // UI/disco/log disfarçado de host.
    let authority = rest.split(['/', '?', '#']).next()?;
    let authority = authority.rsplit('@').next()?;
    if authority.is_empty() || authority.len() > 255 {
        return None;
    }
    let valid_port = |port: &str| {
        !port.is_empty()
            && port.bytes().all(|b| b.is_ascii_digit())
            && port.parse::<u32>().is_ok_and(|v| (1..=65535).contains(&v))
    };
    let host = if let Some(rest6) = authority.strip_prefix('[') {
        let (ip, tail) = rest6.split_once(']')?;
        // IPv6 de verdade, não texto qualquer entre colchetes.
        ip.parse::<std::net::Ipv6Addr>().ok()?;
        match tail.strip_prefix(':') {
            Some(port) if valid_port(port) => authority,
            Some(_) => return None,
            None if tail.is_empty() => authority,
            None => return None,
        }
    } else {
        let (host, port_ok) = match authority.rsplit_once(':') {
            Some((h, port)) => (h, valid_port(port)),
            None => (authority, true),
        };
        if !port_ok || host.is_empty() || host.len() > 253 {
            return None;
        }
        // Hostname/IPv4: letras, dígitos, hífen, underscore e
        // ponto, sem label vazio nem hífen nas bordas.
        // Underscore é comum em tracker real e exibir é seguro
        // (não carrega segredo); IDN (Unicode) continua fora da
        // máscara e conta como omitido declarado, nunca some.
        let valid_host = host.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label.bytes().all(|b| {
                    b.is_ascii_alphanumeric() || b == b'-' || b == b'_'
                })
        });
        if !valid_host {
            return None;
        }
        authority
    };
    Some(format!("{scheme}://{}", host.to_lowercase()))
}

/// Adiciona tracker mascarado contando o omitido em `hidden`
/// (>= 0: pelo menos N; -2 fica -2). Duplicata do já exibido
/// não é omitida; entrada vazia não é tracker declarado.
fn push_tracker(out: &mut Vec<String>, hidden: &mut i32, raw: &str) {
    if raw.trim().is_empty() {
        return;
    }
    match mask_tracker(raw) {
        Some(masked) if out.contains(&masked) => {}
        Some(masked) if out.len() < MAX_TRACKERS => out.push(masked),
        _ => {
            if *hidden >= 0 {
                *hidden = hidden.saturating_add(1);
            }
        }
    }
}

/// Percent-decode mínimo para `tr=` do magnet (sem crate nova).
fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or("");
            if let Ok(v) = u8::from_str_radix(hex, 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Trackers declarados no magnet (`tr=`), mascarados, e
/// quantos ficaram fora da lista (não-mascarável ou teto).
pub fn magnet_trackers(source: &str) -> (Vec<String>, i32) {
    let mut out = Vec::new();
    let mut hidden = 0;
    // Scheme maiúsculo/espaços: normalizar antes do strip do
    // prefixo, senão o primeiro parâmetro (ex.: `tr=`) some.
    let source = normalize_source(source);
    if !source.starts_with("magnet:?") {
        return (out, hidden);
    }
    for part in source.split('&') {
        let part = part.trim_start_matches("magnet:?");
        if let Some(value) = part.strip_prefix("tr=") {
            push_tracker(&mut out, &mut hidden, &percent_decode(value));
        }
    }
    (out, hidden)
}

/// Leitor bencode mínimo e limitado: só o dicionário do topo
/// (announce/announce-list) e `piece length` dentro de `info`.
/// Qualquer desvio devolve o que já coletou, nunca entra em pânico.
struct Bencode<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Bencode<'a> {
    fn peek(&self) -> Option<u8> {
        self.data.get(self.pos).copied()
    }
    fn bytes(&mut self) -> Option<&'a [u8]> {
        let start = self.pos;
        while self.peek().is_some_and(|b| b.is_ascii_digit()) {
            self.pos += 1;
        }
        if self.pos == start || self.peek() != Some(b':') {
            return None;
        }
        let len: usize = std::str::from_utf8(&self.data[start..self.pos])
            .ok()?
            .parse()
            .ok()?;
        self.pos += 1;
        let end = self.pos.checked_add(len)?;
        let slice = self.data.get(self.pos..end)?;
        self.pos = end;
        Some(slice)
    }
    fn integer(&mut self) -> Option<i64> {
        if self.peek() != Some(b'i') {
            return None;
        }
        self.pos += 1;
        let start = self.pos;
        while self.peek().is_some_and(|b| b != b'e') {
            self.pos += 1;
            if self.pos - start > 20 {
                return None;
            }
        }
        let value: i64 = std::str::from_utf8(&self.data[start..self.pos])
            .ok()?
            .parse()
            .ok()?;
        self.pos += 1; // 'e'
        Some(value)
    }
    fn skip(&mut self, depth: usize) -> Option<()> {
        if depth > 32 {
            return None;
        }
        match self.peek()? {
            b'i' => self.integer().map(|_| ()),
            b'l' | b'd' => {
                self.pos += 1;
                while self.peek().is_some_and(|b| b != b'e') {
                    self.skip(depth + 1)?;
                }
                self.pos += 1;
                Some(())
            }
            b'0'..=b'9' => self.bytes().map(|_| ()),
            _ => None,
        }
    }
}

/// (trackers mascarados, omitidos, piece length, private)
/// dos bytes de um .torrent. Parse cortado/malformado depois
/// de announce/announce-list vira omitidos = -2 (lista pode
/// estar incompleta), nunca "nenhum tracker" por acidente.
pub fn torrent_bytes_meta(data: &[u8]) -> (Vec<String>, i32, i64, Option<bool>) {
    let mut trackers = Vec::new();
    let mut hidden = 0;
    let mut piece_length: i64 = 0;
    let mut private_torrent: Option<bool> = None;
    let mut reader = Bencode { data, pos: 0 };
    if reader.peek() != Some(b'd') {
        return (trackers, -2, piece_length, private_torrent);
    }
    reader.pos += 1;
    while reader.peek().is_some_and(|b| b != b'e') {
        let Some(key) = reader.bytes() else { break };
        match key {
            b"announce" => match reader.bytes() {
                Some(value) => {
                    push_tracker(
                        &mut trackers,
                        &mut hidden,
                        &String::from_utf8_lossy(value),
                    );
                }
                None => {
                    hidden = -2;
                    break;
                }
            },
            b"announce-list" => {
                // Lista de tiers: lista de listas de strings.
                if reader
                    .skip_announce_list(&mut trackers, &mut hidden)
                    .is_none()
                {
                    hidden = -2;
                    break;
                }
            }
            b"info" => {
                if reader.peek() != Some(b'd') {
                    break;
                }
                reader.pos += 1;
                while reader.peek().is_some_and(|b| b != b'e') {
                    let Some(info_key) = reader.bytes() else {
                        break;
                    };
                    if info_key == b"piece length" {
                        piece_length = sane_piece_length(reader.integer().unwrap_or(0));
                    } else if info_key == b"private" {
                        private_torrent = reader.integer().map(|v| v != 0);
                    } else if reader.skip(0).is_none() {
                        break;
                    }
                }
                reader.pos += 1; // fecha info (ou fim dos dados)
            }
            _ => {
                if reader.skip(0).is_none() {
                    break;
                }
            }
        }
    }
    (trackers, hidden, piece_length, private_torrent)
}

/// Meta da fonte ESPELHANDO o que a lib recebe no add:
/// - bytes de .torrent presentes => a lib recebe
///   `TorrentFileBytes` e usa SÓ announce/announce-list dos
///   bytes (o `tr=` do magnet que originou a prévia NÃO é
///   passado à lib e não pode ser exibido como tracker atual);
/// - sem bytes => a lib recebe a URL/magnet e usa SÓ os `tr=`.
/// Misturar as duas fontes exibia tracker que a lib nunca usa.
pub fn source_meta(
    source: &str,
    torrent_bytes: Option<&[u8]>,
) -> (Vec<String>, i32, i64, Option<bool>) {
    match torrent_bytes.filter(|b| !b.is_empty()) {
        Some(data) => torrent_bytes_meta(data),
        None => {
            let (trackers, hidden) = magnet_trackers(source);
            (trackers, hidden, 0, None)
        }
    }
}

/// Sidecar só é gravado quando a lib ADICIONOU o torrent.
/// Re-add (`AlreadyManaged`) não substitui o registro: a fonte
/// do re-add pode nem ser a que a lib está usando (ela mantém
/// os trackers do add original), e trocar o sidecar exibiria
/// tracker alheio como atual.
pub fn should_remember_meta(added: bool) -> bool {
    added
}

impl<'a> Bencode<'a> {
    fn skip_announce_list(
        &mut self,
        trackers: &mut Vec<String>,
        hidden: &mut i32,
    ) -> Option<()> {
        if self.peek() != Some(b'l') {
            // announce-list como string solta (fora da spec,
            // mas visto no mundo real): é um tracker declarado.
            return match self.bytes() {
                Some(value) => {
                    push_tracker(
                        trackers,
                        hidden,
                        &String::from_utf8_lossy(value),
                    );
                    Some(())
                }
                None => self.skip(0).map(|_| *hidden = -2),
            };
        }
        // Teto de itens examinados: announce-list crafted com
        // milhões de tiers não vira loop/alocação sem fim; acima
        // do teto o parse do metainfo para com o já coletado.
        const MAX_ANNOUNCE_ITEMS: usize = 8192;
        let mut examined = 0usize;
        self.pos += 1;
        while self.peek().is_some_and(|b| b != b'e') {
            examined += 1;
            if examined > MAX_ANNOUNCE_ITEMS {
                return None;
            }
            match self.peek()? {
                b'l' => {
                    self.pos += 1;
                    while self.peek().is_some_and(|b| b != b'e') {
                        examined += 1;
                        if examined > MAX_ANNOUNCE_ITEMS {
                            return None;
                        }
                        let value = self.bytes()?;
                        push_tracker(
                            trackers,
                            hidden,
                            &String::from_utf8_lossy(value),
                        );
                    }
                    self.pos += 1;
                }
                b'0'..=b'9' => {
                    let value = self.bytes()?;
                    push_tracker(
                        trackers,
                        hidden,
                        &String::from_utf8_lossy(value),
                    );
                }
                _ => self.skip(0)?,
            }
        }
        self.pos += 1;
        Some(())
    }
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
    detail_lock: Mutex<()>,
    detail_cache: Mutex<Option<std::collections::HashMap<String, TorrentDetailMeta>>>,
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
                detail_lock: Mutex::new(()),
                detail_cache: Mutex::new(None),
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
        // Uma normalização só: validação, infohash e a URL que a
        // librqbit recebe veem a mesma fonte (scheme minúsculo).
        let source = normalize_source(&source);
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
                    let details = self.load_details();
                    let snap = snapshot_of(
                        &handle,
                        &self.output_dir,
                        details.get(&handle.info_hash().as_string().to_lowercase()),
                    );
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
            None => AddTorrent::Url(source.into()),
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
            .map_err(|_| TorrentError::Failed {
                code: "failed".to_string(),
                msg: "Tempo esgotado buscando os metadados: nenhum peer respondeu. \
                          Confira a conexão ou tente mais tarde."
                    .to_string(),
            })?
            .map_err(|e| humanize(&format!("{e:#}")))?;
        match response {
            AddTorrentResponse::ListOnly(listed) => {
                let files = files_of_info(&listed.info, None, listed.only_files.as_deref());
                let total: i64 = files
                    .iter()
                    .fold(0i64, |acc, f| acc.saturating_add(f.size_bytes));
                let name = listed
                    .info
                    .name
                    .as_ref()
                    .map(|n| String::from_utf8_lossy(n).into_owned())
                    .filter(|n| !n.trim().is_empty())
                    .unwrap_or_else(|| "Torrent sem nome".to_string());
                // Prévia NÃO grava sidecar: sem add, seria órfão
                // eterno. O add recebe os bytes resolvidos e a
                // fonte, e captura trackers/peça/private ali.
                Ok(TorrentPreview {
                    name,
                    info_hash: listed.info_hash.as_string(),
                    total_bytes: total,
                    files,
                    torrent_bytes: listed.torrent_bytes.to_vec(),
                    seen_peers: sat_i32(listed.seen_peers.len()),
                })
            }
            AddTorrentResponse::AlreadyManaged(_, handle) => {
                // Defensivo: na 8.0.0 list_only retorna antes desta
                // checagem; se uma versão futura mudar, a prévia vira
                // a fotografia atual em vez de erro.
                let details = self.load_details();
                let snap = snapshot_of(
                    &handle,
                    &self.output_dir,
                    details.get(&handle.info_hash().as_string().to_lowercase()),
                );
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
        // Uma normalização só: validação, source_meta e a URL que
        // a librqbit recebe veem a mesma fonte (scheme minúsculo).
        let source = normalize_source(&source);
        validate_source(&source, torrent_bytes.as_deref())?;
        let only = if only_files.is_empty() {
            None
        } else {
            Some(validate_only_files(&only_files)?)
        };
        let session = self.session()?;
        // Trackers/piece/private espelhando a fonte que a lib
        // recebe (bytes => só announce; magnet => só tr=),
        // capturados antes de mover os bytes.
        let (meta_trackers, meta_hidden, meta_piece, meta_private) =
            source_meta(&source, torrent_bytes.as_deref());
        let down = self.inner.download_bps.load(Ordering::Relaxed);
        let up = self.inner.upload_bps.load(Ordering::Relaxed);
        let add = match torrent_bytes {
            Some(bytes) if !bytes.is_empty() => AddTorrent::TorrentFileBytes(bytes.into()),
            _ => AddTorrent::Url(source.into()),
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
                code: "failed".to_string(),
                msg: "Tempo esgotado adicionando o torrent. Ele pode ter                       entrado na lista mesmo assim: confira antes de tentar de novo."
                    .to_string(),
            })?
            .map_err(|e| humanize(&format!("{e:#}")))?;
        let (handle, added) = match response {
            AddTorrentResponse::Added(_, handle) => (handle, true),
            AddTorrentResponse::AlreadyManaged(_, handle) => {
                // Re-adicionar com outra seleção atualiza a seleção em
                // vez de fingir um segundo torrent.
                if let Some(only) = &only {
                    let set: HashSet<usize> = only.iter().copied().collect();
                    self.runtime
                        .block_on(session.update_only_files(&handle, &set))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                if !start_paused && matches!(handle.stats().state, TorrentStatsState::Paused) {
                    self.runtime
                        .block_on(session.unpause(&handle))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                if start_paused && !matches!(handle.stats().state, TorrentStatsState::Paused) {
                    self.runtime
                        .block_on(session.pause(&handle))
                        .map_err(|e| humanize(&format!("{e:#}")))?;
                }
                (handle, false)
            }
            AddTorrentResponse::ListOnly(_) => return Err(humanize("add listou")),
        };
        // Só no Added: re-add não substitui o sidecar (a lib
        // segue com os trackers do add original).
        if should_remember_meta(added) {
            self.remember_meta(
                &handle.info_hash().as_string(),
                meta_trackers,
                meta_hidden,
                meta_piece,
                meta_private,
            );
        }
        let details = self.load_details();
        Ok(snapshot_of(
            &handle,
            &self.output_dir,
            details.get(&handle.info_hash().as_string().to_lowercase()),
        ))
    }

    /// Fotografias de todos os torrents. Também aplica a política de
    /// seed: concluído com seed desligado é pausado aqui (janela de
    /// até um ciclo de polling da UI, declarado).
    pub fn list(&self, include_files: bool) -> Result<Vec<TorrentSnapshot>, TorrentError> {
        let session = self.session()?;
        let seed_enabled = self.inner.seed_enabled.load(Ordering::Relaxed);
        let handles: Vec<Arc<ManagedTorrent>> =
            session.with_torrents(|it| it.map(|(_, h)| h.clone()).collect());
        // Poll leve (background/Home) não lê o sidecar: trackers e
        // peças só aparecem no detalhe, que pede o poll completo.
        let details = if include_files {
            self.load_details()
        } else {
            Default::default()
        };
        let mut out = Vec::with_capacity(handles.len());
        for handle in &handles {
            let detail = details.get(&handle.info_hash().as_string().to_lowercase());
            // Polling em background não constrói nem transporta a
            // lista de arquivos de todos os torrents a cada segundo.
            let mut snap = snapshot_of_files(handle, include_files, &self.output_dir, detail);
            if !seed_enabled && snap.status == "SEEDING" {
                let _ = self.runtime.block_on(session.pause(handle));
                snap = snapshot_of_files(handle, include_files, &self.output_dir, detail);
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
        let Some(handle) = session.get(TorrentIdOrHash::Id(id as usize)) else {
            return Ok(());
        };
        let info_hash = handle.info_hash().as_string();
        self.runtime
            .block_on(session.delete(TorrentIdOrHash::Id(id as usize), delete_files))
            .map_err(|e| humanize(&format!("{e:#}")))?;
        self.forget_detail(&info_hash);
        Ok(())
    }

    /// Aplica seleção em torrent já adicionado. Na librqbit 8.0.0
    /// `Session::update_only_files` delega direto ao handle (sem
    /// pausar/reabrir sessão; verificado no fonte da versão):
    /// arquivo desmarcado sai da fila, o já baixado permanece.
    pub fn update_only_files(&self, id: i64, only_files: Vec<i32>) -> Result<(), TorrentError> {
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
    fn detail_path(&self) -> PathBuf {
        self.state_dir.join("torrent-detail.json")
    }

    /// Cache em memória sob `detail_lock`: leitura de disco uma
    /// vez por processo; chaves sempre lowercase.
    fn load_details_locked(&self) -> std::collections::HashMap<String, TorrentDetailMeta> {
        let mut cache = self
            .inner
            .detail_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(cached) = cache.as_ref() {
            return cached.clone();
        }
        // Leitura com teto ANTES do parse (arquivo crafted nunca
        // é lido inteiro); parse/validação puros em parse_details.
        let normalized = read_capped(&self.detail_path(), MAX_DETAIL_BYTES)
            .map(|bytes| parse_details(&bytes))
            .unwrap_or_default();
        *cache = Some(normalized.clone());
        normalized
    }

    fn load_details(&self) -> std::collections::HashMap<String, TorrentDetailMeta> {
        let _guard = self
            .inner
            .detail_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        self.load_details_locked()
    }

    /// Escrita atômica tmp+rename (com fsync do tmp): queda no
    /// meio nunca deixa JSON truncado como verdade.
    fn store_details_locked(&self, all: &std::collections::HashMap<String, TorrentDetailMeta>) {
        *self
            .inner
            .detail_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(all.clone());
        if std::fs::create_dir_all(&self.state_dir).is_err() {
            return;
        }
        let Ok(json) = serde_json::to_vec(all) else {
            return;
        };
        let tmp = self.state_dir.join("torrent-detail.json.tmp");
        let written = (|| -> std::io::Result<()> {
            use std::io::Write;
            let mut file = std::fs::File::create(&tmp)?;
            file.write_all(&json)?;
            file.sync_all()
        })();
        if written.is_ok() && std::fs::rename(&tmp, self.detail_path()).is_ok() {
            // Durabilidade do rename (best-effort).
            if let Ok(dir) = std::fs::File::open(&self.state_dir) {
                let _ = dir.sync_all();
            }
        } else {
            let _ = std::fs::remove_file(&tmp);
        }
    }

    /// Registra a fonte do add que a lib aceitou (`Added`):
    /// trackers dessa fonte substituem os antigos; campo
    /// ausente mantém o conhecido. Re-add não chama isto.
    /// Falha de disco aqui nunca derruba o add.
    fn remember_meta(
        &self,
        info_hash: &str,
        trackers: Vec<String>,
        trackers_hidden: i32,
        piece_length: i64,
        private_torrent: Option<bool>,
    ) {
        let _guard = self
            .inner
            .detail_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut all = self.load_details_locked();
        let key = info_hash.to_lowercase();
        // Registra sempre, mesmo fonte sem tracker: o registro
        // presente com lista vazia é o vazio-VERDADE que impede o
        // merge de ressuscitar tracker de fonte antiga.
        let entry = all.entry(key.clone()).or_default();
        // Trackers são da FONTE: a atual substitui sempre, mesmo
        // vazia (re-add sem tracker não exibe o da fonte antiga
        // como se fosse atual). Piece/private são do metainfo
        // (intrínsecos ao infohash): ausentes mantêm o conhecido.
        entry.trackers = trackers;
        entry.trackers_hidden = trackers_hidden;
        if sane_piece_length(piece_length) > 0 {
            entry.piece_length_bytes = sane_piece_length(piece_length);
        }
        if private_torrent.is_some() {
            entry.private_torrent = private_torrent;
        }
        // GC: teto de registros, removendo excedentes (nunca o atual).
        if all.len() > MAX_DETAIL_ENTRIES {
            let excess: Vec<String> = all
                .keys()
                .filter(|k| *k != &key)
                .take(all.len() - MAX_DETAIL_ENTRIES)
                .cloned()
                .collect();
            for old in excess {
                all.remove(&old);
            }
        }
        self.store_details_locked(&all);
    }

    fn forget_detail(&self, info_hash: &str) {
        let _guard = self
            .inner
            .detail_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut all = self.load_details_locked();
        if all.remove(&info_hash.to_lowercase()).is_some() {
            self.store_details_locked(&all);
        }
    }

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
        let session = match self.runtime.block_on(Session::new_with_opts(
            self.output_dir.clone(),
            make_opts(true),
        )) {
            Ok(session) => session,
            Err(e)
                if format!("{e:#}")
                    .to_lowercase()
                    .contains("address already in use")
                    || format!("{e:#}").to_lowercase().contains("listening on tcp") =>
            {
                self.runtime
                    .block_on(Session::new_with_opts(
                        self.output_dir.clone(),
                        make_opts(false),
                    ))
                    .map_err(|e| humanize(&format!("{e:#}")))?
            }
            Err(e) => return Err(humanize(&format!("{e:#}"))),
        };
        *self.inner.session.lock().unwrap_or_else(|e| e.into_inner()) = Some(session.clone());
        Ok(session)
    }
}
/// Infohash hex (minúsculo) de um magnet/infohash puro, se houver.
fn magnet_info_hash_hex(source: &str) -> Option<String> {
    let s = normalize_source(source);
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
    info: &librqbit_core::torrent_metainfo::TorrentMetaV1Info<impl AsRef<[u8]>>,
    progress: Option<&[u64]>,
    only_files: Option<&[usize]>,
) -> Vec<TorrentFileInfo> {
    let Ok(details) = info.iter_file_details() else {
        return Vec::new();
    };
    details
        .enumerate()
        .map(|(index, fd)| TorrentFileInfo {
            index: sat_i32(index),
            path: fd
                .filename
                .to_pathbuf()
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_else(|_| format!("arquivo-{}", index + 1)),
            size_bytes: sat_i64(fd.len),
            progress_bytes: sat_i64(progress.and_then(|p| p.get(index)).copied().unwrap_or(0)),
            selected: only_files.map(|only| only.contains(&index)).unwrap_or(true),
        })
        .collect()
}

fn snapshot_of(
    handle: &Arc<ManagedTorrent>,
    output_dir: &std::path::Path,
    detail: Option<&TorrentDetailMeta>,
) -> TorrentSnapshot {
    snapshot_of_files(handle, true, output_dir, detail)
}

fn snapshot_of_files(
    handle: &Arc<ManagedTorrent>,
    include_files: bool,
    output_dir: &std::path::Path,
    detail: Option<&TorrentDetailMeta>,
) -> TorrentSnapshot {
    let stats = handle.stats();
    // Agregados reais do estado live. Seeders/leechers separados,
    // disponibilidade, peers individuais, estado por tracker,
    // bitfield de peças e prioridade por arquivo NÃO são expostos
    // pela API pública da 8.0.0: a UI declara, nunca estima.
    let (
        download_bps,
        upload_bps,
        peers_live,
        peers_connecting,
        peers_seen,
        peers_queued,
        peers_dead,
        checked_pieces,
        fetched_bytes,
    ) = match &stats.live {
        Some(live) => (
            (live.download_speed.mbps * 1024.0 * 1024.0) as i64,
            (live.upload_speed.mbps * 1024.0 * 1024.0) as i64,
            sat_i32(live.snapshot.peer_stats.live),
            sat_i32(live.snapshot.peer_stats.connecting),
            sat_i32(live.snapshot.peer_stats.seen),
            sat_i32(live.snapshot.peer_stats.queued),
            sat_i32(live.snapshot.peer_stats.dead),
            sat_i64(live.snapshot.downloaded_and_checked_pieces),
            sat_i64(live.snapshot.fetched_bytes),
        ),
        None => (0, 0, 0, 0, 0, 0, 0, -1, -1),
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
    let remaining = sat_i64(stats.total_bytes).saturating_sub(sat_i64(stats.progress_bytes)).max(0);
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
    let piece_length_bytes = sane_piece_length(detail.map(|d| d.piece_length_bytes).unwrap_or(0));
    let total_pieces = total_pieces_of(stats.total_bytes, piece_length_bytes);
    TorrentSnapshot {
        id: sat_i64(handle.id() as u64),
        info_hash: handle.info_hash().as_string(),
        name: handle
            .name()
            .filter(|n| !n.trim().is_empty())
            .unwrap_or_else(|| "Torrent sem nome".to_string()),
        status,
        total_bytes: sat_i64(stats.total_bytes),
        progress_bytes: sat_i64(stats.progress_bytes),
        uploaded_bytes: sat_i64(stats.uploaded_bytes),
        download_bps,
        upload_bps,
        eta_seconds,
        peers_live,
        peers_connecting,
        peers_seen,
        peers_queued,
        peers_dead,
        checked_pieces,
        fetched_bytes,
        piece_length_bytes,
        total_pieces,
        trackers: detail.map(|d| d.trackers.clone()),
        trackers_hidden: detail.map(|d| d.trackers_hidden).unwrap_or(-1),
        private_torrent: match detail.and_then(|d| d.private_torrent) {
            Some(true) => 1,
            Some(false) => 0,
            None => -1,
        },
        active_seconds: -1,
        seeding_seconds: -1,
        error: stats.error.as_deref().map(|e| {
            // Erro da lib pode trazer caminho/URL: humaniza, sem cru.
            match humanize(&redact_secrets(e)) {
                TorrentError::Invalid { msg, .. } | TorrentError::Failed { msg, .. } => msg,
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
        let hex = magnet_info_hash_hex("magnet:?xt=urn:btih:MFRGGZDFMZTWQ2LKNNWG23TPOJQXE2A=");
        assert!(hex.is_none() || hex.unwrap().len() == 40);
        let zero = base32_to_hex("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").unwrap();
        assert_eq!(zero, "00".repeat(20));
        assert!(base32_to_hex("0189").is_none());
    }

    #[test]
    fn mask_tracker_strips_secrets() {
        assert_eq!(
            mask_tracker("udp://tracker.exemplo.com:1337/announce?passkey=abc").as_deref(),
            Some("udp://tracker.exemplo.com:1337")
        );
        assert_eq!(
            mask_tracker("https://user:senha@tracker.exemplo.com/announce").as_deref(),
            Some("https://tracker.exemplo.com")
        );
        assert_eq!(
            mask_tracker("udp://[2001:db8::1]:6969/announce").as_deref(),
            Some("udp://[2001:db8::1]:6969")
        );
        assert!(mask_tracker("tracker.exemplo.com/announce").is_none());
        assert!(mask_tracker("udp://host:porta/announce").is_none());
        assert!(mask_tracker("file:///etc/passwd").is_none());
        // Crafted: passkey nunca pode virar "host".
        assert!(mask_tracker("udp://host;passkey=SEGREDO/announce").is_none());
        assert!(mask_tracker("udp://host%3fpasskey%3dSEGREDO/announce").is_none());
        assert!(mask_tracker("udp://host\\announce").is_none());
        // Underscore em tracker real é exibível (não é segredo).
        assert_eq!(
            mask_tracker("udp://host_name.exemplo.com/announce").as_deref(),
            Some("udp://host_name.exemplo.com")
        );
        // IDN não mascara: conta como omitido declarado.
        assert!(mask_tracker("udp://münchen.exemplo.com/announce").is_none());
        assert!(mask_tracker("udp://-host.exemplo.com/announce").is_none());
        assert!(mask_tracker("udp://host..exemplo.com/announce").is_none());
        assert!(mask_tracker("udp://tracker.exemplo.com:0/announce").is_none());
        assert!(mask_tracker("udp://tracker.exemplo.com:65536/announce").is_none());
        assert!(mask_tracker("udp://[nao-e-ipv6]:6969/announce").is_none());
        assert!(mask_tracker("udp://[2001:db8::1]:0/announce").is_none());
    }

    #[test]
    fn crafted_passkey_never_leaves_mask() {
        // Passkey em userinfo/caminho/query/host crafted: nada do
        // segredo pode aparecer no resultado (UI/disco/log).
        let cases = [
            "udp://user:SEGREDO@tracker.exemplo.com:1337/announce",
            "udp://tracker.exemplo.com:1337/SEGREDO/announce",
            "udp://tracker.exemplo.com:1337/announce?passkey=SEGREDO",
            "udp://tracker.exemplo.com:1337/announce#SEGREDO",
            "udp://SEGREDO;passkey@tracker.exemplo.com/announce",
            "udp://tracker.exemplo.com%3fpasskey%3dSEGREDO/announce",
            "udp://tracker.exemplo.com\\SEGREDO",
            "https://tracker.exemplo.com:0/announce?passkey=SEGREDO",
            "udp://[2001:db8::SEGREDO]:6969/announce",
        ];
        for raw in cases {
            if let Some(masked) = mask_tracker(raw) {
                assert!(
                    !masked.to_lowercase().contains("segredo"),
                    "vazou em {raw}: {masked}"
                );
            }
        }
        let magnet = "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\
            &tr=udp%3A%2F%2Fuser%3ASEGREDO%40tracker.exemplo.com%2Fannounce%3Fpasskey%3DSEGREDO";
        let joined = magnet_trackers(magnet).0.join(" ");
        assert!(!joined.to_lowercase().contains("segredo"), "{joined}");
    }

    #[test]
    fn magnet_trackers_decoded_and_masked() {
        let magnet = "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\
            &tr=udp%3A%2F%2Ftracker.exemplo.com%3A1337%2Fannounce%3Fpasskey%3Dsegredo\
            &tr=https%3A%2F%2Foutro.exemplo.com%2Fannounce";
        assert_eq!(
            magnet_trackers(magnet),
            (
                vec![
                    "udp://tracker.exemplo.com:1337".to_string(),
                    "https://outro.exemplo.com".to_string()
                ],
                0
            )
        );
        assert_eq!(
            magnet_trackers("https://exemplo.com/a.torrent"),
            (Vec::new(), 0)
        );
    }

    #[test]
    fn magnet_uppercase_scheme_and_spaces_normalized() {
        let hex = "a".repeat(40);
        // tr= como PRIMEIRO parâmetro com scheme maiúsculo: o
        // strip do prefixo não pode comer o tracker. IDN conta
        // omitido declarado; normal é exibido mascarado.
        let idn =
            format!("MAGNET:?tr=udp%3A%2F%2Fm%C3%BCnchen.exemplo.com%2Fannounce&xt=urn:btih:{hex}");
        assert_eq!(magnet_trackers(&idn), (Vec::new(), 1));
        assert_eq!(source_meta(&idn, None), (Vec::new(), 1, 0, None));
        let normal = format!(
            "MAGNET:?tr=udp%3A%2F%2Ftracker.exemplo.com%3A1337%2Fannounce&xt=urn:btih:{hex}"
        );
        assert_eq!(
            magnet_trackers(&normal),
            (vec!["udp://tracker.exemplo.com:1337".to_string()], 0)
        );
        // Espaços ao redor + scheme misto: mesma leitura.
        let spaced = format!(
            " \tMaGnEt:?tr=udp%3A%2F%2Ftracker.exemplo.com%3A1337%2Fannounce\
             &xt=urn:btih:{hex}\n "
        );
        assert_eq!(
            magnet_trackers(&spaced),
            (vec!["udp://tracker.exemplo.com:1337".to_string()], 0)
        );
        assert!(validate_source(&spaced, None).is_ok());
        // O que preview/add entregam à librqbit é a fonte
        // normalizada: passa no gate `starts_with("magnet:")`
        // da lib e no parser dela (sem rede/peers).
        for raw in [&idn, &normal, &spaced] {
            let normalized = normalize_source(raw);
            assert!(normalized.starts_with("magnet:?"), "{normalized}");
            assert_eq!(normalized.trim(), normalized);
            let parsed = librqbit::Magnet::parse(&normalized)
                .expect("librqbit deve aceitar o scheme normalizado");
            assert!(parsed.as_id20().is_some());
        }
        let parsed = librqbit::Magnet::parse(&normalize_source(&normal)).unwrap();
        assert_eq!(
            parsed.trackers,
            vec!["udp://tracker.exemplo.com:1337/announce".to_string()]
        );
        // Só o scheme muda: hash base32 maiúsculo e valores
        // preservados byte a byte; infohash puro só apara.
        assert_eq!(
            normalize_source(" MAGNET:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567&dn=AbC "),
            "magnet:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567&dn=AbC"
        );
        assert_eq!(normalize_source(&format!("  {hex} ")), hex);
        assert_eq!(
            magnet_info_hash_hex(&format!(" MAGNET:?xt=urn:btih:{} ", "A".repeat(40))),
            Some(hex)
        );
    }

    #[test]
    fn torrent_bytes_meta_reads_announce_and_piece_length() {
        // d announce, announce-list (tiers), info{piece length, pieces}
        let torrent: &[u8] = b"d8:announce39:udp://tracker.exemplo.com:1337/announce\
13:announce-listll39:udp://tracker.exemplo.com:1337/announceee\
4:infod6:lengthi1000e4:name4:test12:piece lengthi262144e7:privatei1e6:pieces20:01234567890123456789ee";
        let (trackers, hidden, piece, private) = torrent_bytes_meta(torrent);
        assert_eq!(trackers, vec!["udp://tracker.exemplo.com:1337".to_string()]);
        assert_eq!(hidden, 0);
        assert_eq!(piece, 262144);
        assert_eq!(private, Some(true));
        // Lixo/truncado: vazio e incompleto (-2), sem pânico e
        // sem fingir "nenhum tracker".
        assert_eq!(torrent_bytes_meta(b"lixo"), (Vec::new(), -2, 0, None));
        assert_eq!(
            torrent_bytes_meta(b"d8:announce99:curto"),
            (Vec::new(), -2, 0, None)
        );
    }

    #[test]
    fn piece_length_capped_and_total_pieces_saturates() {
        // i64::MAX crafted no metainfo: desconhecido, sem overflow.
        let torrent: &[u8] = b"d4:infod12:piece lengthi9223372036854775807eee";
        assert_eq!(torrent_bytes_meta(torrent).2, 0);
        assert_eq!(sane_piece_length(MAX_PIECE_LENGTH_BYTES + 1), 0);
        assert_eq!(sane_piece_length(-5), 0);
        assert_eq!(total_pieces_of(u64::MAX, 1), i64::MAX);
        assert_eq!(total_pieces_of(u64::MAX, MAX_PIECE_LENGTH_BYTES), 68_719_476_736);
        assert_eq!(total_pieces_of(1000, 0), 0);
        assert_eq!(total_pieces_of(0, 262144), 0);
        assert_eq!(sat_i64(u64::MAX), i64::MAX);
        assert_eq!(sat_i32(usize::MAX), i32::MAX);
    }

    #[test]
    fn sidecar_parse_validates_keys_trackers_and_piece() {
        let good = "a".repeat(40);
        let json = format!(
            r#"{{"{good}":{{"trackers":["udp://tracker.exemplo.com:1337/announce?passkey=SEGREDO"],"piece_length_bytes":9223372036854775807,"private_torrent":true}},"chave-ruim":{{"trackers":["udp://x.exemplo.com"],"piece_length_bytes":1}},"{}":{{"trackers":[],"piece_length_bytes":262144}}}}"#,
            "B".repeat(40)
        );
        let parsed = parse_details(json.as_bytes());
        assert_eq!(parsed.len(), 2);
        let entry = &parsed[&good];
        assert_eq!(entry.trackers, vec!["udp://tracker.exemplo.com:1337".to_string()]);
        assert_eq!(entry.piece_length_bytes, 0);
        assert_eq!(entry.private_torrent, Some(true));
        // Chave maiúscula normaliza; lista vazia preservada,
        // mas sidecar legado (sem trackers_hidden) é -2:
        // pode ter descartado não-mascarável em silêncio.
        assert!(parsed[&"b".repeat(40)].trackers.is_empty());
        assert_eq!(parsed[&"b".repeat(40)].trackers_hidden, -2);
        assert_eq!(entry.trackers_hidden, -2);
        // Lixo e oversized: vazio, sem pânico.
        assert!(parse_details(b"lixo").is_empty());
        assert!(parse_details(&vec![b' '; MAX_DETAIL_BYTES + 1]).is_empty());
    }

    #[test]
    fn sidecar_tracker_flood_is_capped_before_masking() {
        let key = "c".repeat(40);
        let flood: Vec<String> = (0..100_000)
            .map(|i| format!("udp://t{i}.exemplo.com:1337"))
            .collect();
        let json = serde_json::json!({ key.clone(): {
            "trackers": flood, "piece_length_bytes": 1
        }});
        let parsed = parse_details(json.to_string().as_bytes());
        assert!(parsed[&key].trackers.len() <= MAX_TRACKERS);
        // Flood cortado é declarado incompleto, não completo.
        assert_eq!(parsed[&key].trackers_hidden, -2);
    }

    #[test]
    fn source_meta_mirrors_what_lib_receives() {
        // Bytes presentes: SÓ announce dos bytes; o tr= do
        // magnet da prévia não entra (a lib nunca o recebe).
        let magnet = "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\
            &tr=udp%3A%2F%2Fmagnet.exemplo.com%3A1337%2Fannounce";
        let torrent: &[u8] = b"d8:announce37:udp://bytes.exemplo.com:6969/announce\
4:infod6:lengthi1000e4:name4:test12:piece lengthi262144e7:privatei1eee";
        let (trackers, hidden, piece, private) = source_meta(magnet, Some(torrent));
        assert_eq!(trackers, vec!["udp://bytes.exemplo.com:6969".to_string()]);
        assert_eq!(hidden, 0);
        assert_eq!(piece, 262144);
        assert_eq!(private, Some(true));
        // Sem bytes: SÓ tr= do magnet, sem piece/private.
        let (trackers, hidden, piece, private) = source_meta(magnet, None);
        assert_eq!(trackers, vec!["udp://magnet.exemplo.com:1337".to_string()]);
        assert_eq!(hidden, 0);
        assert_eq!(piece, 0);
        assert_eq!(private, None);
        // Bytes vazios = caminho magnet (igual ao add).
        let (trackers, _, _, _) = source_meta(magnet, Some(&[]));
        assert_eq!(trackers, vec!["udp://magnet.exemplo.com:1337".to_string()]);
    }

    #[test]
    fn hidden_trackers_are_declared_never_none() {
        let hex = "a".repeat(40);
        // Só IDN: lista vazia MAS hidden=1 (nunca "nenhum").
        let magnet = format!(
            "magnet:?xt=urn:btih:{hex}&tr=udp%3A%2F%2Fm%C3%BCnchen.exemplo.com%2Fannounce"
        );
        assert_eq!(magnet_trackers(&magnet), (Vec::new(), 1));
        // Underscore exibe; duplicata não conta omitido.
        let magnet = format!(
            "magnet:?xt=urn:btih:{hex}&tr=udp%3A%2F%2Fhost_name.exemplo.com%2Fannounce\
            &tr=udp%3A%2F%2Fhost_name.exemplo.com%2Fannounce"
        );
        assert_eq!(
            magnet_trackers(&magnet),
            (vec!["udp://host_name.exemplo.com".to_string()], 0)
        );
        // Acima do teto de 64: lista cortada e contada.
        let mut magnet = format!("magnet:?xt=urn:btih:{hex}");
        for i in 0..70 {
            magnet += &format!(
                "&tr=udp%3A%2F%2Ft{i}.exemplo.com%3A1337%2Fannounce"
            );
        }
        // Duplicata de já exibido além do teto não é omitida.
        magnet += "&tr=udp%3A%2F%2Ft0.exemplo.com%3A1337%2Fannounce";
        let (trackers, hidden) = magnet_trackers(&magnet);
        assert_eq!(trackers.len(), MAX_TRACKERS);
        assert_eq!(hidden, 6);
        // tr= vazio não é tracker declarado.
        let magnet = format!("magnet:?xt=urn:btih:{hex}&tr=");
        assert_eq!(magnet_trackers(&magnet), (Vec::new(), 0));
        // announce IDN em .torrent: idem, hidden declarado.
        let announce = "udp://münchen.exemplo.com/announce";
        let torrent = format!(
            "d8:announce{}:{}4:infod6:lengthi1e4:name1:x12:piece lengthi16384eee",
            announce.len(),
            announce
        );
        let (trackers, hidden, _, _) =
            torrent_bytes_meta(torrent.as_bytes());
        assert!(trackers.is_empty());
        assert_eq!(hidden, 1);
    }

    #[test]
    fn remember_meta_only_on_added() {
        assert!(should_remember_meta(true));
        assert!(!should_remember_meta(false));
    }

    #[test]
    fn limits_zero_is_unlimited() {
        let cfg = limits_config(0, 1024);
        assert!(cfg.download_bps.is_none());
        assert_eq!(cfg.upload_bps.unwrap().get(), 16 * 1024);
    }
}
