//! Tipos compartilhados pelo motor, pelo SQLite e pela ponte UniFFI.

use std::collections::HashMap;

/// Categoria estável de erro do motor (código cruza a FFI; a UI
/// classifica pelo código, nunca por substring da mensagem).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ErrorKind { Io, Http, Invalid, Database, NotFound, Conflict }
impl ErrorKind {
    pub fn code(self) -> &'static str {
        match self { ErrorKind::Io=>"io", ErrorKind::Http=>"http",
            ErrorKind::Invalid=>"invalid", ErrorKind::Database=>"database",
            ErrorKind::NotFound=>"not_found", ErrorKind::Conflict=>"conflict" }
    }
}
/// Erro tipado interno: categoria decidida na origem + mensagem humana
/// PT-BR (já redigida na fronteira). Substitui `Result<_, String>` e a
/// classificação por substring que existia na ponte FFI.
#[derive(Clone, Debug)]
pub struct CoreError { pub kind: ErrorKind, pub msg: String }
impl CoreError {
    pub fn new(kind: ErrorKind, msg: impl Into<String>) -> Self { Self{kind,msg:msg.into()} }
    pub fn io(m: impl Into<String>) -> Self { Self::new(ErrorKind::Io,m) }
    pub fn http(m: impl Into<String>) -> Self { Self::new(ErrorKind::Http,m) }
    pub fn invalid(m: impl Into<String>) -> Self { Self::new(ErrorKind::Invalid,m) }
    pub fn database(m: impl Into<String>) -> Self { Self::new(ErrorKind::Database,m) }
    pub fn not_found(m: impl Into<String>) -> Self { Self::new(ErrorKind::NotFound,m) }
    pub fn conflict(m: impl Into<String>) -> Self { Self::new(ErrorKind::Conflict,m) }
    pub fn code(&self) -> &'static str { self.kind.code() }
}
impl std::fmt::Display for CoreError {
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{write!(f,"{}",self.msg)}
}
impl std::error::Error for CoreError {}
/// Fallback declarado: texto sem origem tipada vira Io (nunca adivinha
/// categoria por substring).
impl From<String> for CoreError { fn from(msg:String)->Self{Self::io(msg)} }
impl From<&str> for CoreError { fn from(msg:&str)->Self{Self::io(msg)} }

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
    /// Nasce PAUSED (gate de automação: fora da janela/Wi-Fi o
    /// download é criado esperando, sem o tick baixar fora da regra).
    pub start_paused: bool,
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
    /// Código estável da categoria do erro (io/http/invalid/database/
    /// not_found/conflict); None em snapshots antigos/sem erro.
    pub error_code: Option<String>,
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
    pub error_code: Option<String>,
    pub final_url: String,
    pub cookies_json: String,
    /// true só quando o GET Range de confirmação provou total/ranges.
    /// false = fallback não confirmado (dica do HEAD, 206/416
    /// malformado) ou erro: a UI NÃO pode exibir o tamanho da dica
    /// como fato — mostra "tamanho não confirmado".
    pub confirmed: bool,
    /// Motivo PT-BR do fallback não confirmado (None se confirmado
    /// ou se houve erro, que já vem em `error`).
    pub unconfirmed_reason: Option<String>,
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
/// Também remove caracteres de controle e limita o comprimento (C7): nome
/// gigante estoura o limite de 255 bytes da maioria dos filesystems e um
/// nome com controle pode poluir log/UI. O corte preserva a extensão.
pub fn sanitize_file_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| {
            if c == '/' || c == '\\' || c.is_control() {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() {
        return "download".to_string();
    }
    // Teto em BYTES UTF-8 (limite do filesystem é em bytes): nome só de
    // caracteres multibyte estouraria 255 bytes com 180 caracteres.
    const MAX_BYTES: usize = 180;
    if trimmed.len() <= MAX_BYTES {
        return trimmed.to_string();
    }
    // Preserva a extensão (último '.' com sufixo curto) ao truncar o miolo.
    let (stem, ext) = match trimmed.rsplit_once('.') {
        Some((stem, ext)) if !stem.is_empty() && ext.len() <= 16 => (stem, Some(ext)),
        _ => (trimmed, None),
    };
    let ext_len = ext.map(|e| e.len() + 1).unwrap_or(0);
    let keep = MAX_BYTES.saturating_sub(ext_len);
    // Corta em fronteira de caractere, nunca no meio de um multibyte.
    let mut cut = keep.min(stem.len());
    while cut > 0 && !stem.is_char_boundary(cut) {
        cut -= 1;
    }
    let mut out: String = stem[..cut].to_string();
    if let Some(ext) = ext {
        out.push('.');
        out.push_str(ext);
    }
    let out = out.trim().trim_matches('.').to_string();
    if out.is_empty() {
        "download".to_string()
    } else {
        out
    }
}

/// Marcador de valor redigido. `***` numa query/userinfo também serve de
/// trava: `update_url` recusa URL contendo o marcador, para o usuário não
/// salvar por engano a URL mascarada que o snapshot exibiu.
pub const REDACTED: &str = "***";

/// A URL carrega o marcador de redação numa posição em que
/// `redact_url` o produziria? Cobre query/fragmento (`=***` no fim ou
/// antes de `&`), userinfo (`:***@`, `://***@`) e segmento de caminho
/// INTEIRO igual a `***` — inclusive como ÚLTIMO segmento
/// (`/pasta/***`, `/***?x=1`), que a checagem antiga (`/***/`) não
/// via: salvar a URL mascarada de um token no fim do caminho
/// destruía o token real. Segmento que só contém `***` como parte
/// (`/a***b/`) não é marcador e passa.
pub fn url_contains_redacted_marker(url: &str) -> bool {
    // `=***` só é marcador se o valor TERMINA aí (`&`, `#` ou fim):
    // `?nome=***x` é valor legítimo que começa com asteriscos.
    let mut rest = url;
    while let Some(i) = rest.find(&format!("={REDACTED}")) {
        let after = &rest[i + 1 + REDACTED.len()..];
        if after.is_empty() || after.starts_with(['&', '#']) {
            return true;
        }
        rest = &rest[i + 1..];
    }
    if url.contains(&format!(":{REDACTED}@"))
        || url.contains(&format!("://{REDACTED}@"))
    {
        return true;
    }
    // Caminho: entre a autoridade e `?`/`#`, segmento a segmento.
    let Some((_, rest)) = url.split_once("://") else {
        return false;
    };
    let Some(slash) = rest.find('/') else {
        return false;
    };
    let path = &rest[slash..];
    let path = path.split(['?', '#']).next().unwrap_or(path);
    path.split('/').any(|seg| seg == REDACTED)
}

/// Header cujo valor é segredo (credencial/token/sessão). Comparação por
/// segmentos do nome (separados por '-'/'_'), para pegar variações como
/// `X-Api-Key`, `X-Auth-Token` e `X-Session-Id` sem marcar `Author` ou
/// `X-Custom-Header`. Usado para mascarar snapshot/log e para a allowlist
/// cross-host (onde, na dúvida, o header simplesmente não viaja).
pub fn is_sensitive_header(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    if matches!(
        lower.as_str(),
        "authorization"
            | "proxy-authorization"
            | "cookie"
            | "set-cookie"
            | "www-authenticate"
            | "proxy-authenticate"
    ) {
        return true;
    }
    lower.split(['-', '_']).any(|seg| {
        matches!(
            seg,
            "auth"
                | "token"
                | "secret"
                | "password"
                | "passwd"
                | "credential"
                | "credentials"
                | "session"
                | "signature"
                | "apikey"
                | "key"
        )
    })
}

/// Parâmetro de query/fragmento cujo valor é segredo (token assinado de
/// CDN, chave de API, assinatura AWS/GCS etc).
fn is_sensitive_param(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    if matches!(
        lower.as_str(),
        "token"
            | "access_token"
            | "refresh_token"
            | "id_token"
            | "api_key"
            | "apikey"
            | "key"
            | "secret"
            | "password"
            | "passwd"
            | "auth"
            | "authorization"
            | "signature"
            | "sig"
            | "session"
            | "session_id"
            | "credential"
            | "credentials"
            | "x-amz-signature"
            | "x-amz-credential"
            | "x-amz-security-token"
            | "x-goog-signature"
            | "x-goog-credential"
    ) {
        return true;
    }
    // Segmentos: pega `api-key`, `key_id`, `auth-token`, `client_secret`
    // sem marcar `monkey`/`keyboard` (segmento inteiro, não substring).
    lower.split(['-', '_']).any(|seg| {
        matches!(
            seg,
            "token"
                | "secret"
                | "password"
                | "passwd"
                | "signature"
                | "auth"
                | "key"
                | "apikey"
                | "credential"
                | "credentials"
                | "session"
        )
    })
}

/// Redige os pares `nome=valor` sensíveis de uma query/fragmento,
/// preservando os demais pares e a ordem.
fn redact_params(params: &str) -> String {
    params
        .split('&')
        .map(|pair| match pair.split_once('=') {
            Some((name, _)) if is_sensitive_param(name) => format!("{name}={REDACTED}"),
            _ => pair.to_string(),
        })
        .collect::<Vec<_>>()
        .join("&")
}

/// Segmento de caminho que parece token opaco (JWT/assinatura de CDN):
/// longo, só de caracteres de token, com letra e dígito. Nome de arquivo
/// comum (curto ou com espaços/acentos) não casa; hash longo casa e é
/// mascarado só na exibição — direção segura. Token curto no caminho é
/// indistinguível de nome de arquivo: limitação declarada.
fn looks_like_path_token(segment: &str) -> bool {
    segment.len() >= 32
        && segment
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.'))
        && segment.chars().any(|c| c.is_ascii_digit())
        && segment.chars().any(|c| c.is_ascii_alphabetic())
}

fn redact_path(path: &str) -> String {
    path.split('/')
        .map(|seg| {
            if looks_like_path_token(seg) {
                REDACTED
            } else {
                seg
            }
        })
        .collect::<Vec<_>>()
        .join("/")
}

/// Redige segredos de uma URL: userinfo (`user:***@host`, ou `***@host`
/// quando o userinfo é só o token), parâmetros sensíveis da
/// query/fragmento e segmento de caminho com cara de token. O restante
/// (host, caminho comum, parâmetros comuns) fica visível para o usuário
/// reconhecer o link.
/// URL que não parseia como `esquema://...` é devolvida como está — quem
/// chama com texto livre usa `redact_secrets`.
pub fn redact_url(url: &str) -> String {
    let Some((scheme, rest)) = url.split_once("://") else {
        return url.to_string();
    };
    let (authority_path, fragment) = match rest.split_once('#') {
        Some((a, f)) => (a, Some(f)),
        None => (rest, None),
    };
    let (authority, path_query) = match authority_path.find('/') {
        Some(i) => (&authority_path[..i], &authority_path[i..]),
        None => match authority_path.find('?') {
            Some(i) => (&authority_path[..i], &authority_path[i..]),
            None => (authority_path, ""),
        },
    };
    let authority = match authority.rsplit_once('@') {
        Some((userinfo, host)) => match userinfo.split_once(':') {
            Some((user, _)) => format!("{user}:{REDACTED}@{host}"),
            // Userinfo sem ':' costuma ser o próprio token (`https://TOKEN@host`).
            None if !userinfo.is_empty() => format!("{REDACTED}@{host}"),
            None => authority.to_string(),
        },
        None => authority.to_string(),
    };
    let path_query = match path_query.split_once('?') {
        Some((path, query)) => format!("{}?{}", redact_path(path), redact_params(query)),
        None => redact_path(path_query),
    };
    let mut out = format!("{scheme}://{authority}{path_query}");
    if let Some(fragment) = fragment {
        out.push('#');
        out.push_str(&redact_params(fragment));
    }
    out
}

/// Redige segredos em texto livre (mensagem de erro do reqwest, log):
/// URLs embutidas (query token/userinfo), `Bearer`/`Basic` e pares
/// `Nome-Sensível: valor` / `Nome-Sensível=valor`. É a última linha de
/// defesa antes de erro/log/snapshot chegarem à UI ou ao disco.
pub fn redact_secrets(text: &str) -> String {
    // 1) URLs embutidas: do esquema até o primeiro delimitador.
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    loop {
        let next = ["http://", "https://", "socks5://", "socks5h://"]
            .iter()
            .filter_map(|scheme| rest.find(scheme).map(|i| (i, scheme.len())))
            .min_by_key(|(i, _)| *i);
        let Some((start, _)) = next else {
            out.push_str(rest);
            break;
        };
        out.push_str(&rest[..start]);
        let tail = &rest[start..];
        let end = tail
            .find(|c: char| c.is_whitespace() || matches!(c, '"' | '\'' | ')' | ']' | '>' | ','))
            .unwrap_or(tail.len());
        out.push_str(&redact_url(&tail[..end]));
        rest = &tail[end..];
    }
    // 2) Esquemas de autenticação e headers sensíveis em texto livre.
    // Estado: o token seguinte a "Bearer"/"Basic" ou a "Nome-Sensível:"
    // é o segredo e é mascarado inteiro.
    let mut result = String::with_capacity(out.len());
    let mut mask_next = false;
    // Depois de `Cookie:`/`Set-Cookie:`, TODOS os pares `nome=valor`
    // seguintes são segredo (não só o primeiro): `sid=1; theme=dark; x=2`.
    let mut mask_cookie_pairs = false;
    for token in out.split_inclusive(|c: char| c.is_whitespace()) {
        let trimmed = token.trim_end();
        let suffix = &token[trimmed.len()..];
        if mask_cookie_pairs && !trimmed.is_empty() {
            if trimmed == ";" {
                result.push_str(token);
                continue;
            }
            if trimmed.contains('=') {
                result.push_str(REDACTED);
                if trimmed.ends_with(';') {
                    result.push(';');
                }
                result.push_str(suffix);
                continue;
            }
            mask_cookie_pairs = false;
        }
        if mask_next && !trimmed.is_empty() {
            // "Authorization: Bearer <segredo>": o esquema não é o segredo;
            // mantém a máscara armada para o token seguinte.
            if trimmed.eq_ignore_ascii_case("bearer") || trimmed.eq_ignore_ascii_case("basic") {
                result.push_str(token);
                continue;
            }
            result.push_str(REDACTED);
            result.push_str(suffix);
            mask_next = false;
            continue;
        }
        let lower = trimmed.to_ascii_lowercase();
        if lower == "bearer" || lower == "basic" {
            mask_next = true;
            result.push_str(token);
            continue;
        }
        // "Nome-Sensível:" (valor no próximo token) ou "Nome-Sensível:valor"
        // / "Nome-Sensível=valor" num token só.
        let mut handled = false;
        for sep in [':', '='] {
            if let Some((name, value)) = trimmed.split_once(sep) {
                if is_sensitive_header(name) {
                    let is_cookie = name.eq_ignore_ascii_case("cookie")
                        || name.eq_ignore_ascii_case("set-cookie");
                    if value.is_empty() {
                        if is_cookie {
                            mask_cookie_pairs = true;
                        } else {
                            mask_next = true;
                        }
                        result.push_str(token);
                    } else {
                        result.push_str(&format!("{name}{sep}{REDACTED}{suffix}"));
                        if is_cookie {
                            mask_cookie_pairs = true;
                        }
                    }
                    handled = true;
                    break;
                }
            }
        }
        if !handled {
            result.push_str(token);
        }
    }
    result
}

/// Headers conhecidos sem segredo que podem aparecer em claro no snapshot.
/// Qualquer outro — inclusive customizado "inocente" como `X-Custom-Header`
/// ou `Author` — sai mascarado: o snapshot é exibição, e valor customizado
/// pode carregar credencial com nome que nenhuma lista prevê.
fn header_clear_in_snapshot(name: &str) -> bool {
    matches!(
        name.trim().to_ascii_lowercase().as_str(),
        "accept"
            | "accept-language"
            | "accept-encoding"
            | "user-agent"
            | "cache-control"
            | "pragma"
            | "dnt"
            | "upgrade-insecure-requests"
            | "origin"
            | "x-requested-with"
    )
}

/// Mascara um `headers_json` para o snapshot: os nomes continuam visíveis
/// (o usuário vê quais headers o download usa); só a allowlist conhecida
/// sai em claro, `Referer` sai com a URL redigida e todo o resto vira
/// `***`. JSON inválido vira `{}` — nunca devolver o texto cru, que pode
/// conter o segredo. `BTreeMap`: saída ordenada e determinística.
pub fn redact_headers_json(headers_json: &str) -> String {
    let Ok(map) =
        serde_json::from_str::<std::collections::BTreeMap<String, String>>(headers_json)
    else {
        return "{}".to_string();
    };
    let redacted: std::collections::BTreeMap<String, String> = map
        .into_iter()
        .map(|(name, value)| {
            if value.is_empty() || header_clear_in_snapshot(&name) {
                (name, value)
            } else if name.trim().eq_ignore_ascii_case("referer") {
                (name, redact_url(&value))
            } else {
                (name, REDACTED.to_string())
            }
        })
        .collect();
    serde_json::to_string(&redacted).unwrap_or_else(|_| "{}".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sensitive_header_names() {
        for name in [
            "Authorization",
            "proxy-authorization",
            "Cookie",
            "X-Api-Key",
            "x-auth-token",
            "X-Session-Id",
            "X-CSRF-Token",
            "ApiKey",
        ] {
            assert!(is_sensitive_header(name), "{name} deveria ser sensível");
        }
        for name in ["Accept", "User-Agent", "Referer", "Author", "X-Custom-Header"] {
            assert!(!is_sensitive_header(name), "{name} não é sensível");
        }
    }

    #[test]
    fn redact_url_masks_token_and_userinfo() {
        assert_eq!(
            redact_url("https://user:senha@cdn.example.com/f.bin?token=abc123&v=2#t=9"),
            "https://user:***@cdn.example.com/f.bin?token=***&v=2#t=9"
        );
        assert_eq!(
            redact_url("https://example.com/f.bin?X-Amz-Signature=deadbeef&download=1"),
            "https://example.com/f.bin?X-Amz-Signature=***&download=1"
        );
        assert_eq!(
            redact_url("https://example.com/f.bin?v=2"),
            "https://example.com/f.bin?v=2"
        );
        // Bypass: api-key/key_id por segmento; userinfo só com o token;
        // token opaco longo no caminho.
        assert_eq!(
            redact_url("https://example.com/f?api-key=abc&key_id=xyz&monkey=1"),
            "https://example.com/f?api-key=***&key_id=***&monkey=1"
        );
        assert_eq!(
            redact_url("https://tok3nSecreto@example.com/f.bin"),
            "https://***@example.com/f.bin"
        );
        let jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4";
        assert_eq!(
            redact_url(&format!("https://cdn.example.com/{jwt}/f.bin")),
            "https://cdn.example.com/***/f.bin"
        );
    }

    #[test]
    fn redacted_marker_detection_covers_last_path_segment() {
        for masked in [
            "https://cdn.example.com/pasta/***",
            "https://cdn.example.com/***?v=2",
            "https://cdn.example.com/***/f.bin",
            "https://cdn.example.com/f.bin?token=***",
            "https://user:***@cdn.example.com/f.bin",
            "https://***@cdn.example.com/f.bin",
        ] {
            assert!(url_contains_redacted_marker(masked), "{masked}");
        }
        for clean in [
            "https://cdn.example.com/pasta/arquivo.bin",
            "https://cdn.example.com/a***b/f.bin",
            "https://cdn.example.com/f.bin?nome=***x",
        ] {
            assert!(!url_contains_redacted_marker(clean), "{clean}");
        }
    }

    #[test]
    fn redact_secrets_in_error_text() {
        let msg = "rede: error sending request for url \
                   (https://cdn.example.com/f?token=segredo123) via proxy \
                   http://user:senha@proxy.local:8080 Authorization: Bearer abc";
        let out = redact_secrets(msg);
        assert!(!out.contains("segredo123"), "{out}");
        assert!(!out.contains("senha"), "{out}");
        assert!(!out.contains("Bearer abc"), "{out}");
        assert!(out.contains("token=***"), "{out}");
        // Cookie em texto livre: todos os pares mascarados, não só o 1º.
        let out = redact_secrets("falhou Cookie: sid=abc; theme=dark; auth=xyz fim");
        assert!(!out.contains("abc") && !out.contains("dark") && !out.contains("xyz"), "{out}");
        assert!(out.contains("fim"), "{out}");
        let out = redact_secrets("Set-Cookie: sid=abc; Path=/; HttpOnly");
        assert!(!out.contains("abc"), "{out}");
    }

    #[test]
    fn redact_headers_json_masks_only_sensitive() {
        // Só a allowlist conhecida em claro: customizado "inocente" também
        // mascara; Referer sai com token redigido.
        let out = redact_headers_json(
            r#"{"Authorization":"Bearer abc","Cookie":"sid=1","X-Api-Key":"k","X-Custom-Header":"valor","Author":"alguem","Accept":"*/*","Referer":"https://a.example/p?token=segredo"}"#,
        );
        for leaked in ["abc", "sid=1", "valor", "alguem", "segredo"] {
            assert!(!out.contains(leaked), "{leaked} vazou: {out}");
        }
        assert!(out.contains(r#""Accept":"*/*""#), "{out}");
        assert!(out.contains("token=***"), "{out}");
        assert_eq!(redact_headers_json("não é json"), "{}");
    }

    #[test]
    fn sanitize_limits_length_and_control() {
        let long = format!("{}.bin", "a".repeat(300));
        let out = sanitize_file_name(&long);
        assert!(out.chars().count() <= 180, "{}", out.len());
        assert!(out.ends_with(".bin"), "{out}");
        assert_eq!(sanitize_file_name("a\u{7}b/c"), "a_b_c");
        // Multibyte: teto em bytes, corte em fronteira de caractere.
        let multi = format!("{}.bin", "é".repeat(200));
        let out = sanitize_file_name(&multi);
        assert!(out.len() <= 180, "{} bytes", out.len());
        assert!(out.ends_with(".bin"), "{out}");
        assert!(std::str::from_utf8(out.as_bytes()).is_ok());
        let emoji = format!("{}.mp4", "\u{1F600}".repeat(100));
        let out = sanitize_file_name(&emoji);
        assert!(out.len() <= 180 && out.ends_with(".mp4"), "{out}");
    }
}
