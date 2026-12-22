//! Tipos compartilhados pelo motor, pelo SQLite e pela ponte UniFFI.

use std::collections::HashMap;

/// Especificação de um novo download (como chega do Kotlin).
#[derive(uniffi::Record, Clone, Debug, Default)]
pub struct DownloadSpec {
    pub url: String,
    pub file_name: String,
    /// URI do MediaStore/SAF (quando o arquivo vive fora do app). Informativo
    /// para retomada após reinício: o Kotlin reabre o fd a partir dela.
    pub output_uri: Option<String>,
    /// Caminho direto (modo arquivo comum / testes). Mutuamente alternativo ao fd.
    pub output_path: Option<String>,
    pub headers: HashMap<String, String>,
    /// 1..=32 conexões simultâneas (segmentação).
    pub connections: i32,
    /// Maior = mais prioridade na fila.
    pub priority: i32,
    /// Limite de velocidade deste item em bytes/s (0 = sem limite).
    pub per_item_speed_bps: i64,
    pub expected_sha256: Option<String>,
    pub proxy: Option<String>,
    /// Epoch ms em que pode começar (0 = agora).
    pub scheduled_at_ms: i64,
}

/// Estado público de um download. É a fotografia enviada à interface
/// (no máximo 4 por segundo por item, garantido pelo motor).
#[derive(uniffi::Record, Clone, Debug)]
pub struct DownloadSnapshot {
    pub id: String,
    pub url: String,
    pub file_name: String,
    pub status: String,
    pub total_bytes: i64,
    pub downloaded_bytes: i64,
    pub speed_bps: i64,
    pub eta_seconds: i64,
    pub supports_ranges: bool,
    pub etag: Option<String>,
    pub last_modified: Option<String>,
    pub connections: i32,
    pub connections_active: i32,
    pub priority: i32,
    pub per_item_speed_bps: i64,
    pub error: Option<String>,
    pub message: Option<String>,
    pub output_uri: Option<String>,
    pub output_path: Option<String>,
    pub expected_sha256: Option<String>,
    pub actual_sha256: Option<String>,
    pub headers_json: String,
    pub created_at_ms: i64,
    pub scheduled_at_ms: i64,
    pub segments_total: i32,
    pub segments_done: i32,
    pub log_text: String,
}

impl DownloadSnapshot {
    pub fn percent(&self) -> f64 {
        if self.total_bytes > 0 {
            (self.downloaded_bytes as f64 / self.total_bytes as f64 * 100.0).min(100.0)
        } else {
            0.0
        }
    }
}

/// Resultado da sondagem remota (tamanho, Ranges, validadores, metadados).
#[derive(uniffi::Record, Clone, Debug)]
pub struct ProbeResult {
    pub total_bytes: i64,
    pub supports_ranges: bool,
    pub etag: Option<String>,
    pub last_modified: Option<String>,
    pub final_url: String,
    pub content_type: Option<String>,
    pub content_disposition: Option<String>,
    /// Jar de cookies coletado no probe (JSON host -> nome -> metadados).
    pub cookies_json: String,
}

/// Resultado de probe tolerante a falha HTTP: carrega final_url mesmo quando
/// o probe falha (ex.: 403 no CDN após redirect cross-host).
#[derive(uniffi::Record, Clone, Debug, Default)]
pub struct ProbeOutcome {
    pub probe: Option<ProbeResult>,
    pub error: Option<String>,
    pub final_url: String,
    pub cookies_json: String,
}

/// Um segmento (chunk) do mapa de conexões exibido nos Detalhes.
#[derive(uniffi::Record, Clone, Debug)]
pub struct ChunkInfo {
    pub idx: i32,
    pub start_bytes: i64,
    /// Último byte do segmento (inclusivo).
    pub end_bytes: i64,
    pub done_bytes: i64,
}

/// Estados possíveis de um download (gravados no SQLite).
pub mod status {
    pub const QUEUED: &str = "QUEUED";
    pub const SCHEDULED: &str = "SCHEDULED";
    pub const DOWNLOADING: &str = "DOWNLOADING";
    pub const VERIFYING: &str = "VERIFYING";
    pub const PAUSED: &str = "PAUSED";
    pub const COMPLETED: &str = "COMPLETED";
    pub const FAILED: &str = "FAILED";
    pub const CANCELLED: &str = "CANCELLED";
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Remove qualquer separador de caminho de um nome de arquivo vindo da UI.
pub fn sanitize_file_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| if c == '/' || c == '\\' || c == '\0' { '_' } else { c })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() {
        "download".to_string()
    } else {
        trimmed.to_string()
    }
}
