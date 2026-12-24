//! Testes do motor com servidor HTTP local: conclusão segmentada, pausa e
//! retomada, servidor sem Range, ETag alterado, queda de conexão e SHA-256.

use fluxdl_core::engine::CoreEngine;
use fluxdl_core::model::DownloadSpec;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

#[derive(Clone)]
struct ServerState {
    data: Vec<u8>,
    etag: String,
    no_range: bool,
    remaining_drops: usize,
    drop_after: usize,
}

fn pattern(len: usize, seed: u8) -> Vec<u8> {
    (0..len).map(|i| ((i % 251) as u8).wrapping_add(seed)).collect()
}

fn sha256_hex(bytes: &[u8]) -> String {
    let mut h = Sha256::new();
    h.update(bytes);
    h.finalize().iter().map(|b| format!("{b:02x}")).collect()
}

fn assert_file_eq(path: &PathBuf, expected: &[u8]) {
    let got = std::fs::read(path).unwrap_or_default();
    if got != expected {
        let diff = got
            .iter()
            .zip(expected.iter())
            .position(|(a, b)| a != b)
            .unwrap_or(got.len().min(expected.len()));
        panic!(
            "arquivo difere: {} bytes obtidos, {} esperados, primeira divergência em {diff}",
            got.len(),
            expected.len()
        );
    }
}

async fn start_server(state: Arc<Mutex<ServerState>>) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let state = state.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(n) => n,
                    Err(_) => return,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                let (body, code, extra_headers, declared_len, drop_after) = {
                    let st = state.lock().unwrap();
                    let total = st.data.len();
                    let body: Vec<u8>;
                    let mut code = "200 OK";
                    let mut extra = String::new();
                    if !st.etag.is_empty() {
                        extra.push_str(&format!("ETag: {}\r\n", st.etag));
                    }
                    extra.push_str("Last-Modified: Wed, 01 Jan 2025 00:00:00 GMT\r\n");
                    if !st.no_range {
                        extra.push_str("Accept-Ranges: bytes\r\n");
                    }
                    if is_head {
                        body = Vec::new();
                    } else if let Some((start, end)) = range {
                        if !st.no_range {
                            let end = end.min(total.saturating_sub(1));
                            body = st.data[start..=end].to_vec();
                            code = "206 Partial Content";
                            extra.push_str(&format!(
                                "Content-Range: bytes {start}-{end}/{total}\r\n"
                            ));
                        } else {
                            body = st.data.clone();
                        }
                    } else {
                        body = st.data.clone();
                    }
                    // HEAD declara o tamanho do recurso, não o do corpo (vazio).
                    let declared_len = if is_head { total } else { body.len() };
                    (body, code, extra, declared_len, st.drop_after)
                };
                let should_drop = {
                    let mut st = state.lock().unwrap();
                    if !is_head && st.remaining_drops > 0 {
                        st.remaining_drops -= 1;
                        true
                    } else {
                        false
                    }
                };
                let content_length = declared_len;
                let header = format!(
                    "HTTP/1.1 {code}\r\nContent-Length: {content_length}\r\n{extra_headers}Connection: close\r\n\r\n"
                );
                let _ = socket.write_all(header.as_bytes()).await;
                if should_drop {
                    let cut = drop_after.max(1).min(body.len());
                    let _ = socket.write_all(&body[..cut]).await;
                    let _ = socket.flush().await;
                    let _ = socket.shutdown().await;
                    return;
                }
                let _ = socket.write_all(&body).await;
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

fn parse_range(request: &str) -> Option<(usize, usize)> {
    for line in request.lines() {
        if let Some(rest) = line.strip_prefix("range:") {
            let rest = rest.trim();
            if let Some(spec) = rest.strip_prefix("bytes=") {
                let mut parts = spec.split('-');
                let start: usize = parts.next()?.trim().parse().ok()?;
                let end_str = parts.next().unwrap_or("").trim();
                let end: usize = if end_str.is_empty() {
                    usize::MAX / 2
                } else {
                    end_str.parse().ok()?
                };
                return Some((start, end));
            }
        }
    }
    None
}

fn test_dir(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!(
        "fluxdl-test-{}-{name}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .subsec_nanos()
    ));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn spec(url: String, out_path: &PathBuf, connections: i32, expected_sha: Option<String>,) -> DownloadSpec {
    spec_speed(url, out_path, connections, expected_sha, 0)
}

fn spec_speed(
    url: String,
    out_path: &PathBuf,
    connections: i32,
    expected_sha: Option<String>,
    per_item_speed_bps: i64,
) -> DownloadSpec {
    DownloadSpec {
        url,
        file_name: "file.bin".to_string(),
        output_uri: None,
        output_path: Some(out_path.to_string_lossy().to_string()),
        headers: HashMap::new(),
        connections,
        priority: 0,
        per_item_speed_bps,
        expected_sha256: expected_sha,
        proxy: None,
        scheduled_at_ms: 0,
        start_paused: false,
    }
}

async fn wait_for(
    engine: &Arc<CoreEngine>,
    id: &str,
    pred: impl Fn(&fluxdl_core::model::DownloadSnapshot) -> bool,
    secs: u64,
) -> fluxdl_core::model::DownloadSnapshot {
    let deadline = std::time::Instant::now() + Duration::from_secs(secs);
    let mut last_status = String::new();
    loop {
        if let Some(snap) = engine.get_download(id) {
            last_status = format!(
                "status={} baixados={} total={} erro={:?} msg={:?}",
                snap.status, snap.downloaded_bytes, snap.total_bytes, snap.error, snap.message
            );
            if pred(&snap) {
                return snap;
            }
        }
        assert!(
            std::time::Instant::now() < deadline,
            "timeout aguardando download {id} (último: {last_status})"
        );
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
}

fn is_terminal(s: &fluxdl_core::model::DownloadSnapshot) -> bool {
    matches!(s.status.as_str(), "COMPLETED" | "FAILED" | "CANCELLED")
}

#[tokio::test(flavor = "multi_thread")]
async fn segmented_complete_and_sha256() {
    let data = pattern(5_000_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("segmented");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let expected = sha256_hex(&data);
    let id = engine
        .add_download(spec(url, &out, 4, Some(expected.clone())), None)
        .unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    // Prova que o caminho foi o segmentado completo (não single):
    // grade com mais de um segmento. É este caminho que o Drop
    // incondicional do AbortHandles (rodada 2 da varredura) prendia
    // em DOWNLOADING ligando o cancel no sucesso — com ele, o
    // COMPLETED acima nunca chegava (timeout do wait_for).
    // (segments_done não é asseverado: a persistência dele tem teto
    // de frequência e pode lagar o estado vivo.)
    assert!(
        snap.segments_total > 1,
        "esperava grade segmentada, veio {} segmento(s)",
        snap.segments_total
    );
    assert_eq!(snap.actual_sha256.as_deref(), Some(expected.as_str()));
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn pause_and_resume() {
    let data = pattern(3_000_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("pause");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    // ~1 MB/s: dá tempo de observar o download em andamento e pausar.
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    // Espera baixar algo e pausa.
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 0,
        15,
    )
    .await;
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    assert!(paused.downloaded_bytes > 0, "deveria ter progresso parcial");
    assert!(paused.downloaded_bytes < paused.total_bytes.max(1), "não deveria estar completo");
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn update_url_restart_never_mixes_versions() {
    // Link expirado sem prova de mesmo arquivo: mesmo tamanho,
    // conteúdo diferente e SEM ETag. Manter o progresso misturaria
    // as versões; update_url_restart limpa progresso/chunks e o
    // arquivo final é só a versão nova.
    let data_v1 = pattern(3_000_000, 0);
    let data_v2 = pattern(3_000_000, 100);
    let state = Arc::new(Mutex::new(ServerState {
        data: data_v1.clone(),
        etag: String::new(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state.clone()).await;
    let dir = test_dir("url-restart");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(
            spec_speed(url.clone(), &out, 2, None, 1_000_000),
            None,
        )
        .unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 0,
        15,
    )
    .await;
    // Rodando: restart recusa (pausar antes), sem tocar no progresso.
    assert!(engine.update_url_restart(&id, &url, None, false).is_err());
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    assert!(paused.downloaded_bytes > 0);
    {
        let mut st = state.lock().unwrap();
        st.data = data_v2.clone();
    }
    // PAUSED é gravado antes do ack do worker (pausa não bloqueia):
    // o restart aguarda o worker parar em vez de falhar com "ainda
    // está parando" — e só reseta com ele parado, sem misturar.
    engine.update_url_restart(&id, &url, None, false).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data_v2);
}

#[tokio::test(flavor = "multi_thread")]
async fn start_paused_gate_and_update_url_requires_stopped() {
    // Gate de automação: nasce PAUSED e o tick não baixa nada;
    // update_url rodando recusa; parado com start_paused volta
    // PAUSED esperando a avaliação liberar.
    let data = pattern(2_000_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state.clone()).await;
    let dir = test_dir("start-paused-gate");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut gated = spec_speed(url.clone(), &out, 2, None, 1_000_000);
    gated.start_paused = true;
    let id = engine.add_download(gated, None).unwrap();
    tokio::time::sleep(std::time::Duration::from_millis(900)).await;
    let snap = engine.get_download(&id).unwrap();
    assert_eq!(snap.status, "PAUSED");
    assert_eq!(snap.downloaded_bytes, 0);
    // Libera: baixa; rodando, update_url recusa (TOCTOU).
    engine.resume_download(&id, None).unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 0,
        15,
    )
    .await;
    assert!(engine.update_url(&id, &url, None, false).is_err());
    engine.pause_download(&id).unwrap();
    let _ = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    engine.update_url(&id, &url, None, true).unwrap();
    tokio::time::sleep(std::time::Duration::from_millis(900)).await;
    let snap = engine.get_download(&id).unwrap();
    assert_eq!(snap.status, "PAUSED");
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn no_range_server_fallback() {
    let data = pattern(1_200_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: true,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("norange");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 8, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(!snap.supports_ranges);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn changed_etag_restarts() {
    let data_v1 = pattern(3_000_000, 0);
    let data_v2 = pattern(3_000_000, 100);
    let state = Arc::new(Mutex::new(ServerState {
        data: data_v1.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state.clone()).await;
    let dir = test_dir("etag");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.downloaded_bytes > 0 && s.etag.as_deref() == Some("\"v1\""),
        15,
    )
    .await;
    engine.pause_download(&id).unwrap();
    let _ = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    {
        let mut st = state.lock().unwrap();
        st.data = data_v2.clone();
        st.etag = "\"v2\"".to_string();
    }
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data_v2);
}

#[tokio::test(flavor = "multi_thread")]
async fn dropped_connections_retry() {
    let data = pattern(2_000_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 2,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("drops");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 4, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn hash_mismatch_fails() {
    let data = pattern(600_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data,
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("hashbad");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let bad = "0".repeat(64);
    let id = engine.add_download(spec(url, &out, 2, Some(bad)), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "FAILED");
    let err = snap.error.unwrap_or_default();
    assert!(err.msg.contains("SHA-256"), "erro inesperado: {err}");
}

// ---------------------------------------------------------------------------
// Servidor de comportamento configurável para os testes de headers/redirect/
// Range e validação de entrada.
// ---------------------------------------------------------------------------

#[derive(Clone, Copy, PartialEq)]
enum RangeMode {
    Honor,
    Ignore,
    ProbeOnly,
}

#[derive(Clone)]
struct TestServerConfig {
    data: Vec<u8>,
    head_ranges: bool,
    range_mode: RangeMode,
    redirect_to: Option<String>,
    redirect_on_path: Option<String>,
    redirect_set_cookie: Option<String>,
    require_cookie: Option<String>,
}

#[derive(Clone, Debug)]
struct CapturedRequest {
    method: String,
    path: String,
    headers: HashMap<String, String>,
}

fn parse_capture_request(text: &str) -> Option<(String, String, HashMap<String, String>)> {
    let mut lines = text.split("\r\n");
    let first = lines.next()?;
    let mut parts = first.split_whitespace();
    let method = parts.next()?.to_string();
    let path = parts.next()?.to_string();
    let mut headers = HashMap::new();
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    Some((method, path, headers))
}

fn parse_range_header_value(value: &str) -> Option<(usize, usize)> {
    let lower = value.trim().to_ascii_lowercase();
    let spec = lower.strip_prefix("bytes=")?;
    let mut parts = spec.split('-');
    let start: usize = parts.next()?.trim().parse().ok()?;
    let end_str = parts.next().unwrap_or("").trim();
    let end: usize = if end_str.is_empty() {
        usize::MAX / 2
    } else {
        end_str.parse().ok()?
    };
    Some((start, end))
}

async fn start_behavior_server(
    config: TestServerConfig,
    seen: Arc<Mutex<Vec<CapturedRequest>>>,
) -> String {
    let listener = TcpListener::bind("0.0.0.0:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let cfg = config.clone();
            let seen = seen.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 16384];
                let n = match socket.read(&mut buf).await {
                    Ok(0) => return,
                    Ok(n) => n,
                    Err(_) => return,
                };
                let text = String::from_utf8_lossy(&buf[..n]).to_string();
                let (method, path, headers) = match parse_capture_request(&text) {
                    Some(v) => v,
                    None => return,
                };
                seen.lock().unwrap().push(CapturedRequest {
                    method: method.clone(),
                    path: path.clone(),
                    headers: headers.clone(),
                });
                if let Some(target) = &cfg.redirect_to {
                    let should_redirect = cfg
                        .redirect_on_path
                        .as_deref()
                        .map(|p| p == path)
                        .unwrap_or(true);
                    if should_redirect {
                        let set_cookie = cfg
                            .redirect_set_cookie
                            .as_ref()
                            .map(|c| format!("Set-Cookie: {c}\r\n"))
                            .unwrap_or_default();
                        let resp = format!(
                            "HTTP/1.1 302 Found\r\nLocation: {target}\r\n{set_cookie}Content-Length: 0\r\nConnection: close\r\n\r\n"
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.flush().await;
                        let _ = socket.shutdown().await;
                        return;
                    }
                }
                if let Some(required) = &cfg.require_cookie {
                    let ok = headers
                        .get("cookie")
                        .map(|c| c.split(';').any(|p| p.trim() == required.as_str()))
                        .unwrap_or(false);
                    if !ok {
                        let resp = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.flush().await;
                        let _ = socket.shutdown().await;
                        return;
                    }
                }
                let total = cfg.data.len();
                let mut status_line = "200 OK";
                let mut extra = String::new();
                extra.push_str("Content-Type: video/mp4\r\n");
                extra.push_str("Content-Disposition: attachment; filename=\"file.bin\"\r\n");
                let body: Vec<u8>;
                if method == "HEAD" {
                    if cfg.head_ranges {
                        extra.push_str("Accept-Ranges: bytes\r\n");
                    }
                    body = Vec::new();
                } else {
                    let range = headers
                        .get("range")
                        .and_then(|v| parse_range_header_value(v));
                    let honor = match (cfg.range_mode, range) {
                        (RangeMode::Ignore, _) => false,
                        (RangeMode::Honor, Some(_)) => true,
                        (RangeMode::ProbeOnly, Some((0, 0))) => true,
                        _ => false,
                    };
                    if honor {
                        let (start, end) = range.unwrap();
                        if start >= total {
                            status_line = "416 Range Not Satisfiable";
                            body = Vec::new();
                            extra.push_str(&format!("Content-Range: bytes */{total}\r\n"));
                        } else {
                            let end = end.min(total.saturating_sub(1));
                            body = cfg.data[start..=end].to_vec();
                            status_line = "206 Partial Content";
                            extra.push_str(&format!(
                                "Content-Range: bytes {start}-{end}/{total}\r\n"
                            ));
                        }
                    } else {
                        body = cfg.data.clone();
                    }
                }
                let content_length = if method == "HEAD" { total } else { body.len() };
                let head = format!(
                    "HTTP/1.1 {status_line}\r\nContent-Length: {content_length}\r\n{extra}Connection: close\r\n\r\n"
                );
                let _ = socket.write_all(head.as_bytes()).await;
                if !body.is_empty() {
                    let _ = socket.write_all(&body).await;
                }
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://127.0.0.1:{port}")
}

#[tokio::test(flavor = "multi_thread")]
async fn headers_reach_probe_and_download() {
    let data = pattern(400_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: None,
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("headers");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut s = spec(format!("{base}/file.bin"), &out, 2, None);
    s.headers.insert("User-Agent".into(), "FluxDL-Test-UA/1.0".into());
    s.headers.insert("Cookie".into(), "sid=abc; tema=escuro".into());
    s.headers.insert("Referer".into(), "https://ref.example/page".into());
    let id = engine.add_download(s, None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);

    let reqs = seen.lock().unwrap().clone();
    assert!(reqs.len() >= 3, "esperava probe + downloads, veio {}", reqs.len());
    assert!(reqs.iter().any(|r| r.method == "HEAD"));
    assert!(reqs.iter().any(|r| r.method == "GET" && r.headers.get("range").is_some()));
    for r in &reqs {
        assert_eq!(
            r.headers.get("user-agent").map(String::as_str),
            Some("FluxDL-Test-UA/1.0"),
            "User-Agent ausente em {} {}",
            r.method,
            r.path
        );
        assert_eq!(
            r.headers.get("cookie").map(String::as_str),
            Some("sid=abc; tema=escuro"),
            "Cookie ausente em {} {}",
            r.method,
            r.path
        );
        assert_eq!(
            r.headers.get("referer").map(String::as_str),
            Some("https://ref.example/page"),
            "Referer ausente em {} {}",
            r.method,
            r.path
        );
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_cross_host_isolates_credentials() {
    let data = pattern(300_000, 0);
    let seen_b = Arc::new(Mutex::new(Vec::new()));
    let base_b = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: None,
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen_b.clone(),
    )
    .await;
    // Host diferente (127.0.0.2) para exercitar redirect cross-host.
    let target = format!("{base_b}/final.bin").replace("127.0.0.1", "127.0.0.2");
    let seen_a = Arc::new(Mutex::new(Vec::new()));
    let base_a = start_behavior_server(
        TestServerConfig {
            data: Vec::new(),
            head_ranges: false,
            range_mode: RangeMode::Honor,
            redirect_to: Some(target),
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen_a.clone(),
    )
    .await;
    let dir = test_dir("redirect-cookie");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut s = spec(format!("{base_a}/start"), &out, 2, None);
    s.headers.insert("Cookie".into(), "sid=abc".into());
    s.headers.insert("Authorization".into(), "Bearer secret".into());
    s.headers.insert("Proxy-Authorization".into(), "Basic xyz".into());
    s.headers.insert("X-Api-Key".into(), "chave-secreta".into());
    s.headers.insert("X-Custom-Header".into(), "valor".into());
    s.headers
        .insert("Referer".into(), "http://a.example:8080/pagina?token=segredo".into());
    s.headers.insert("Accept-Language".into(), "pt-BR".into());
    let id = engine.add_download(s, None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);

    let reqs_a = seen_a.lock().unwrap().clone();
    let reqs_b = seen_b.lock().unwrap().clone();
    assert!(!reqs_a.is_empty(), "servidor inicial não recebeu requisições");
    assert!(!reqs_b.is_empty(), "servidor final não recebeu requisições");
    for r in &reqs_a {
        assert_eq!(
            r.headers.get("cookie").map(String::as_str),
            Some("sid=abc"),
            "Cookie deveria ir para o host inicial em {} {}",
            r.method,
            r.path
        );
        assert_eq!(
            r.headers.get("authorization").map(String::as_str),
            Some("Bearer secret"),
            "Authorization deveria ir para o host inicial em {} {}",
            r.method,
            r.path
        );
    }
    for r in &reqs_b {
        assert!(
            r.headers.get("cookie").is_none(),
            "Cookie do host A vazou para o host B em {} {}: {:?}",
            r.method,
            r.path,
            r.headers.get("cookie")
        );
        assert!(
            r.headers.get("authorization").is_none(),
            "Authorization vazou para o host B em {} {}",
            r.method,
            r.path
        );
        assert!(
            r.headers.get("proxy-authorization").is_none(),
            "Proxy-Authorization vazou para o host B em {} {}",
            r.method,
            r.path
        );
        // Allowlist cross-host (C1): nenhum header customizado viaja,
        // nem os que não parecem credencial.
        for leaked in ["x-api-key", "x-custom-header"] {
            assert!(
                r.headers.get(leaked).is_none(),
                "{leaked} vazou para o host B em {} {}",
                r.method,
                r.path
            );
        }
        // Referer cross-host vira só a origem DERIVADA DO VALOR (não a
        // origem da URL do download, que seria 127.0.0.1): valor exato.
        assert_eq!(
            r.headers.get("referer").map(String::as_str),
            Some("http://a.example:8080/"),
            "Referer cross-host deveria ser só a origem do valor em {} {}",
            r.method,
            r.path
        );
        // A allowlist continua viajando (UA/Accept-Language não são segredo).
        assert_eq!(
            r.headers.get("accept-language").map(String::as_str),
            Some("pt-BR"),
            "Accept-Language deveria viajar cross-host em {} {}",
            r.method,
            r.path
        );
    }
    // No host inicial os customizados chegam normalmente.
    for r in &reqs_a {
        assert_eq!(
            r.headers.get("x-api-key").map(String::as_str),
            Some("chave-secreta"),
            "X-Api-Key ausente no host inicial em {} {}",
            r.method,
            r.path
        );
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn same_host_redirect_forwards_set_cookie_to_next_hop() {
    let data = pattern(300_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: Some("/file.bin".to_string()),
            redirect_on_path: Some("/start".to_string()),
            redirect_set_cookie: Some("hop=1; Path=/".to_string()),
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("redirect-setcookie");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut s = spec(format!("{base}/start"), &out, 2, None);
    s.headers.insert("Cookie".into(), "orig=abc".into());
    s.headers.insert("X-Api-Key".into(), "chave-secreta".into());
    s.headers.insert("X-Custom-Header".into(), "valor".into());
    let id = engine.add_download(s, None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);

    let reqs = seen.lock().unwrap().clone();
    let start = reqs
        .iter()
        .find(|r| r.method == "HEAD" && r.path == "/start")
        .expect("HEAD /start não recebido");
    assert_eq!(
        start.headers.get("cookie").map(String::as_str),
        Some("orig=abc")
    );
    let hop = reqs
        .iter()
        .find(|r| r.method == "HEAD" && r.path == "/file.bin")
        .expect("hop HEAD /file.bin não recebido");
    let hop_cookie = hop.headers.get("cookie").cloned().unwrap_or_default();
    assert!(
        hop_cookie.contains("hop=1"),
        "Set-Cookie do hop intermediário não foi reenviado: {hop_cookie:?}"
    );
    assert!(
        hop_cookie.contains("orig=abc"),
        "Cookie same-host original deveria permanecer: {hop_cookie:?}"
    );
    // Same-host: headers customizados continuam viajando no redirect.
    assert_eq!(
        hop.headers.get("x-api-key").map(String::as_str),
        Some("chave-secreta"),
        "X-Api-Key same-host deveria permanecer no hop"
    );
    assert_eq!(
        hop.headers.get("x-custom-header").map(String::as_str),
        Some("valor"),
        "header customizado same-host deveria permanecer no hop"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn head_without_ranges_confirms_with_get() {
    let data = pattern(500_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: false,
            range_mode: RangeMode::Honor,
            redirect_to: None,
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("head-noranges");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(format!("{base}/file.bin"), &out, 2, None), None)
        .unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(snap.supports_ranges, "GET Range 0-0 deveria confirmar suporte a Range");
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn range_ignored_mid_download_falls_back_to_single() {
    let data = pattern(700_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::ProbeOnly,
            redirect_to: None,
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("range-ignored");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(format!("{base}/file.bin"), &out, 4, None), None)
        .unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(!snap.supports_ranges, "fallback single deve desligar ranges");
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn invalid_headers_and_url_rejected_without_db_row() {
    let dir = test_dir("invalid-spec");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();

    let mut s = spec("https://example.com/file.bin".to_string(), &out, 2, None);
    s.headers.insert("Bad Name".to_string(), "x".to_string());
    let err = engine.add_download(s, None).unwrap_err();
    assert!(err.msg.to_lowercase().contains("cabeçalho"), "erro inesperado: {err}");
    assert!(engine.list_downloads().is_empty(), "não deveria criar linha no DB");
    assert!(!out.exists(), "destino não deveria ser criado antes da validação");

    let bad_url = spec_speed("ftp://example.com/a".to_string(), &out, 2, None, 0);
    assert!(engine.add_download(bad_url, None).is_err());
    assert!(engine.list_downloads().is_empty());
    assert!(!out.exists());
}

#[tokio::test(flavor = "multi_thread")]
async fn probe_reports_content_type_and_disposition() {
    let data = pattern(1024, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data,
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: None,
            redirect_on_path: None,
            redirect_set_cookie: None,
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let client = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .unwrap();
    let headers: HashMap<String, String> = HashMap::new();
    let probe = fluxdl_core::engine::probe_remote(
        &client,
        &format!("{base}/file.bin"),
        &headers

    )
    .await
    .unwrap();
    assert_eq!(probe.content_type.as_deref(), Some("video/mp4"));
    assert_eq!(
        probe.content_disposition.as_deref(),
        Some("attachment; filename=\"file.bin\"")
    );
    assert_eq!(probe.final_url, format!("{base}/file.bin"));
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_cookie_jar_survives_probe_and_segmented_download() {
    let data = pattern(600_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: Some("/file".to_string()),
            redirect_on_path: Some("/start".to_string()),
            redirect_set_cookie: Some("hop=1; Path=/".to_string()),
            require_cookie: Some("hop=1".to_string()),
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("jar-segmented");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(format!("{base}/start"), &out, 2, None), None)
        .unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
    let reqs = seen.lock().unwrap().clone();
    let file_reqs: Vec<_> = reqs.iter().filter(|r| r.path == "/file").collect();
    assert!(!file_reqs.is_empty(), "nenhum request a /file");
    assert!(file_reqs.iter().any(|r| r.method == "HEAD"));
    assert!(file_reqs.iter().any(|r| r.method == "GET" && r.headers.get("range").is_some()));
    for r in &file_reqs {
        let has = r
            .headers
            .get("cookie")
            .map(|c| c.split(';').any(|p| p.trim() == "hop=1"))
            .unwrap_or(false);
        assert!(has, "cookie do jar ausente em {} {}: {:?}", r.method, r.path, r.headers.get("cookie"));
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_cookie_jar_survives_probe_and_single_download() {
    let data = pattern(300_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: false,
            range_mode: RangeMode::Ignore,
            redirect_to: Some("/file".to_string()),
            redirect_on_path: Some("/start".to_string()),
            redirect_set_cookie: Some("hop=1; Path=/".to_string()),
            require_cookie: Some("hop=1".to_string()),
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("jar-single");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(format!("{base}/start"), &out, 4, None), None)
        .unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(!snap.supports_ranges);
    assert_file_eq(&out, &data);
    let reqs = seen.lock().unwrap().clone();
    for r in reqs.iter().filter(|r| r.path == "/file") {
        let has = r
            .headers
            .get("cookie")
            .map(|c| c.split(';').any(|p| p.trim() == "hop=1"))
            .unwrap_or(false);
        assert!(has, "cookie ausente em {} /file", r.method);
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_cookie_jar_survives_pause_and_resume() {
    let data = pattern(1_500_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: Some("/file".to_string()),
            redirect_on_path: Some("/start".to_string()),
            redirect_set_cookie: Some("hop=1; Path=/".to_string()),
            require_cookie: Some("hop=1".to_string()),
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("jar-resume");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(format!("{base}/start"), &out, 2, None, 400_000), None,)
        .unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 0,
        15,
    )
    .await;
    engine.pause_download(&id).unwrap();
    let _ = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
    let reqs = seen.lock().unwrap().clone();
    for r in reqs.iter().filter(|r| r.path == "/file") {
        let has = r
            .headers
            .get("cookie")
            .map(|c| c.split(';').any(|p| p.trim() == "hop=1"))
            .unwrap_or(false);
        assert!(has, "cookie perdido após retomada em {} /file", r.method);
    }
}

#[test]
fn redirect_credential_policy_is_exact_host_no_downgrade() {
    use fluxdl_core::engine::is_same_host_no_downgrade as allowed;
    assert!(allowed("https", "example.com", 443, "https", "example.com", 443));
    assert!(allowed("https", "Example.COM", 443, "https", "example.com", 443));
    // Upgrade nas portas padrão dos dois esquemas continua permitido.
    assert!(allowed("http", "example.com", 80, "https", "example.com", 443));
    assert!(!allowed("https", "example.com", 443, "http", "example.com", 80));
    assert!(!allowed("https", "example.com", 443, "https", "cdn.example.com", 443));
    assert!(!allowed("https", "a.example.com", 443, "https", "b.example.com", 443));
    assert!(!allowed("https", "example.com", 443, "https", "example.org", 443));
    assert!(!allowed("https", "", 443, "https", "example.com", 443));
    // Porta efetiva: trocar de porta é trocar de origem.
    assert!(!allowed("https", "example.com", 443, "https", "example.com", 8443));
    assert!(!allowed("http", "example.com", 8080, "http", "example.com", 80));
    assert!(!allowed("http", "example.com", 8080, "https", "example.com", 443));
    assert!(allowed("http", "example.com", 8080, "https", "example.com", 8080));
}

#[test]
fn referer_cross_host_origin_from_value_and_downgrade_suppressed() {
    use fluxdl_core::engine::referer_origin_cross_host as origin;
    assert_eq!(
        origin("https://a.example:8443/pagina?token=segredo", "https").as_deref(),
        Some("https://a.example:8443/")
    );
    assert_eq!(
        origin("http://a.example/pagina", "https").as_deref(),
        Some("http://a.example/")
    );
    // Downgrade https->http: suprimido, como nos navegadores.
    assert_eq!(origin("https://a.example/pagina", "http"), None);
    assert_eq!(origin("javascript:alert(1)", "https"), None);
    assert_eq!(origin("não é url", "https"), None);
}

#[test]
fn redirect_policy_only_follows_navigation_statuses() {
    use fluxdl_core::engine::is_followable_redirect as follow;
    for status in [301, 302, 303, 307, 308] {
        assert!(follow(status), "{status} deveria ser seguido");
    }
    // 304/305/306 não são navegação (C4): seguir 305 entregaria a
    // requisição a um proxy escolhido pelo servidor.
    for status in [200, 300, 304, 305, 306, 404] {
        assert!(!follow(status), "{status} não deveria ser seguido");
    }
}

#[test]
fn cross_host_allowlist_is_short() {
    use fluxdl_core::engine::header_allowed_cross_host as allowed;
    for name in ["Accept", "Accept-Language", "User-Agent", "Cache-Control"] {
        assert!(allowed(name), "{name} deveria viajar cross-host");
    }
    for name in [
        "Authorization",
        "Cookie",
        "X-Api-Key",
        "X-Custom-Header",
        "If-None-Match",
    ] {
        assert!(!allowed(name), "{name} não deveria viajar cross-host");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn snapshot_and_log_have_no_secrets() {
    // URL com token + headers sensíveis: o download usa os valores reais,
    // mas snapshot/log exibidos não contêm segredo (C2).
    let data = pattern(200_000, 0);
    let url = start_server(slow_state(data.clone(), false)).await;
    let dir = test_dir("snapshot-redact");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut s = spec(format!("{url}/file.bin?token=segredo123&v=2"), &out, 2, None);
    s.headers.insert("Authorization".into(), "Bearer abc".into());
    s.headers.insert("Cookie".into(), "sid=xyz".into());
    s.headers.insert("X-Api-Key".into(), "chave".into());
    let id = engine.add_download(s, None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
    assert!(!snap.url.contains("segredo123"), "url vazou: {}", snap.url);
    assert!(snap.url.contains("token=***"), "url: {}", snap.url);
    assert!(snap.url.contains("v=2"), "url: {}", snap.url);
    assert!(
        !snap.headers_json.contains("abc")
            && !snap.headers_json.contains("sid=xyz")
            && !snap.headers_json.contains("chave"),
        "headers vazaram: {}",
        snap.headers_json
    );
    assert!(!snap.log_text.contains("segredo123"), "log: {}", snap.log_text);
    // Salvar a URL mascarada de volta é recusado (não destrói o token).
    assert!(engine.update_url(&id, &snap.url, None, false).is_err());
}

fn start_std_cookie_server(data: Vec<u8>) -> String {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            let mut buf = [0u8; 8192];
            let n = match stream.read(&mut buf) {
                Ok(n) if n > 0 => n,
                _ => continue,
            };
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let mut lines = req.split("\r\n");
            let first = lines.next().unwrap_or("");
            let mut parts = first.split_whitespace();
            let method = parts.next().unwrap_or("GET").to_string();
            let path = parts.next().unwrap_or("/").to_string();
            let mut cookie = String::new();
            let mut range: Option<String> = None;
            for line in lines {
                if line.is_empty() {
                    break;
                }
                if let Some((k, v)) = line.split_once(':') {
                    if k.trim().eq_ignore_ascii_case("cookie") {
                        cookie = v.trim().to_string();
                    } else if k.trim().eq_ignore_ascii_case("range") {
                        range = Some(v.trim().to_string());
                    }
                }
            }
            if path == "/start" {
                let resp = "HTTP/1.1 302 Found\r\nLocation: /file\r\nSet-Cookie: hop=1; Path=/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes());
                continue;
            }
            let has_hop = cookie.split(';').any(|p| p.trim() == "hop=1");
            if !has_hop {
                let resp = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes());
                continue;
            }
            let total = data.len();
            let (code, body, extra) = if let Some(rv) = range {
                let spec = rv.strip_prefix("bytes=").unwrap_or("");
                let mut sp = spec.split('-');
                let start: usize = sp.next().unwrap_or("0").trim().parse().unwrap_or(0);
                let end_s = sp.next().unwrap_or("").trim();
                let end: usize = if end_s.is_empty() {
                    total.saturating_sub(1)
                } else {
                    end_s.parse().unwrap_or(total.saturating_sub(1))
                };
                if start >= total {
                    (
                        "416 Range Not Satisfiable".to_string(),
                        Vec::new(),
                        format!("Content-Range: bytes */{total}\r\n"),
                    )
                } else {
                    let end = end.min(total.saturating_sub(1));
                    (
                        "206 Partial Content".to_string(),
                        data[start..=end].to_vec(),
                        format!("Content-Range: bytes {start}-{end}/{total}\r\n"),
                    )
                }
            } else {
                ("200 OK".to_string(), data.clone(), String::new())
            };
            let content_length = if method == "HEAD" { total } else { body.len() };
            let head = format!(
                "HTTP/1.1 {code}\r\nContent-Length: {content_length}\r\nAccept-Ranges: bytes\r\n{extra}Connection: close\r\n\r\n"
            );
            let _ = stream.write_all(head.as_bytes());
            if method != "HEAD" {
                let _ = stream.write_all(&body);
            }
        }
    });
    format!("http://127.0.0.1:{}", addr.port())
}

#[test]
fn probe_cookies_json_flows_to_add_download_final_url() {
    let data = pattern(300_000, 0);
    let base = start_std_cookie_server(data.clone());
    let dir = test_dir("probe-jar-flow");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let probe_spec_in = spec(format!("{base}/start"), &out, 2, None);
    let probe = engine.probe_spec(&probe_spec_in).unwrap();
    assert_eq!(probe.final_url, format!("{base}/file"));
    let jar: serde_json::Value = serde_json::from_str(&probe.cookies_json).unwrap();
    let hop = jar["127.0.0.1"]["hop"]["value"]
        .as_str()
        .expect("cookie hop ausente em cookies_json")
        .to_string();
    let mut s = spec(probe.final_url.clone(), &out, 2, None);
    s.headers.insert("Cookie".into(), format!("hop={hop}"));
    let id = engine.add_download(s, None).unwrap();
    let deadline = std::time::Instant::now() + Duration::from_secs(20);
    let mut last_status = String::new();
    let snap = loop {
        if let Some(snap) = engine.get_download(&id) {
            last_status = format!(
                "status={} downloaded={} total={} erro={:?}",
                snap.status, snap.downloaded_bytes, snap.total_bytes, snap.error
            );
            if is_terminal(&snap) {
                break snap;
            }
        }
        assert!(std::time::Instant::now() < deadline, "timeout: {last_status}");
        std::thread::sleep(Duration::from_millis(100));
    };
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
}

#[test]
fn cookie_path_and_expiry_rules() {
    use fluxdl_core::engine::{cookie_applies, cookie_path_matches};
    assert!(!cookie_path_matches("/administrator", "/admin"));
    assert!(cookie_path_matches("/admin", "/admin"));
    assert!(cookie_path_matches("/admin/x", "/admin"));
    assert!(cookie_path_matches("/anything", "/"));
    assert!(cookie_path_matches("/", ""));
    assert!(cookie_path_matches("", "/"));
    assert!(!cookie_path_matches("/x", "/admin"));
    // expires_at 0 => sem expiração; expirado no passado é descartado.
    assert!(cookie_applies("https", "/x", false, "/", Some(0), 100));
    assert!(!cookie_applies("https", "/x", false, "/", Some(100), 100));
    assert!(!cookie_applies("https", "/administrator", false, "/admin", None, 100));
    assert!(cookie_applies("https", "/admin/x", false, "/admin", None, 100));
}

fn start_std_redirect_server(
    redirect_to: Option<String>,
    required_cookie: Option<String>,
    data: Vec<u8>,
    seen: Arc<Mutex<Vec<(String, String, Option<String>)>>>,
) -> String {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("0.0.0.0:0").unwrap();
    let addr = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            let mut buf = [0u8; 8192];
            let n = match stream.read(&mut buf) {
                Ok(n) if n > 0 => n,
                _ => continue,
            };
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let mut lines = req.split("\r\n");
            let first = lines.next().unwrap_or("");
            let mut parts = first.split_whitespace();
            let method = parts.next().unwrap_or("GET").to_string();
            let path = parts.next().unwrap_or("/").to_string();
            let mut cookie: Option<String> = None;
            let mut range: Option<String> = None;
            for line in lines {
                if line.is_empty() {
                    break;
                }
                if let Some((k, v)) = line.split_once(':') {
                    if k.trim().eq_ignore_ascii_case("cookie") {
                        cookie = Some(v.trim().to_string());
                    } else if k.trim().eq_ignore_ascii_case("range") {
                        range = Some(v.trim().to_string());
                    }
                }
            }
            seen.lock().unwrap().push((method.clone(), path.clone(), cookie.clone()));
            if let Some(target) = &redirect_to {
                if path == "/start" {
                    let resp = format!(
                        "HTTP/1.1 302 Found\r\nLocation: {target}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    );
                    let _ = stream.write_all(resp.as_bytes());
                    continue;
                }
            }
            if let Some(required) = &required_cookie {
                let ok = cookie
                    .as_deref()
                    .map(|c| c.split(';').any(|p| p.trim() == required.as_str()))
                    .unwrap_or(false);
                if !ok {
                    let resp = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    let _ = stream.write_all(resp.as_bytes());
                    continue;
                }
            }
            let total = data.len();
            let (code, body, extra) = if let Some(rv) = range {
                let spec = rv.strip_prefix("bytes=").unwrap_or("");
                let mut sp = spec.split('-');
                let start: usize = sp.next().unwrap_or("0").trim().parse().unwrap_or(0);
                let end_s = sp.next().unwrap_or("").trim();
                let end: usize = if end_s.is_empty() {
                    total.saturating_sub(1)
                } else {
                    end_s.parse().unwrap_or(total.saturating_sub(1))
                };
                if start >= total {
                    (
                        "416 Range Not Satisfiable".to_string(),
                        Vec::new(),
                        format!("Content-Range: bytes */{total}\r\n"),
                    )
                } else {
                    let end = end.min(total.saturating_sub(1));
                    (
                        "206 Partial Content".to_string(),
                        data[start..=end].to_vec(),
                        format!("Content-Range: bytes {start}-{end}/{total}\r\n"),
                    )
                }
            } else {
                ("200 OK".to_string(), data.clone(), String::new())
            };
            let content_length = if method == "HEAD" { total } else { body.len() };
            let head = format!(
                "HTTP/1.1 {code}\r\nContent-Length: {content_length}\r\n{extra}Connection: close\r\n\r\n"
            );
            let _ = stream.write_all(head.as_bytes());
            if method != "HEAD" {
                let _ = stream.write_all(&body);
            }
        }
    });
    format!("http://127.0.0.1:{}", addr.port())
}

struct TestCookieProvider {
    cookie: Option<String>,
    url_marker: String,
    calls: Arc<Mutex<Vec<String>>>,
}

impl fluxdl_core::ffi::CookieProvider for TestCookieProvider {
    fn cookie_for_url(&self, url: String) -> Option<String> {
        self.calls.lock().unwrap().push(url.clone());
        if url.contains(&self.url_marker) {
            self.cookie.clone()
        } else {
            None
        }
    }
}

struct NoopDownloadListener;

impl fluxdl_core::ffi::DownloadListener for NoopDownloadListener {
    fn on_snapshot(&self, _snapshot: fluxdl_core::model::DownloadSnapshot) {}
}

#[test]
fn probe_with_cookies_uses_provider_for_cdn_and_isolates_original_cookie() {
    use fluxdl_core::ffi::Engine;
    let data = pattern(120_000, 0);
    let seen_b = Arc::new(Mutex::new(Vec::new()));
    let base_b = start_std_redirect_server(
        None,
        Some("cdn=1".to_string()),
        data.clone(),
        seen_b.clone(),
    );
    // Host diferente (127.0.0.2) para o CDN.
    let target = format!("{base_b}/file").replace("127.0.0.1", "127.0.0.2");
    let seen_a = Arc::new(Mutex::new(Vec::new()));
    let base_a = start_std_redirect_server(
        Some(target.clone()),
        None,
        Vec::new(),
        seen_a.clone()

    );
    let dir = test_dir("probe-provider-ok");
    let db = dir.join("fluxdl.db");
    let engine = Engine::new(db.to_str().unwrap().to_string(), Box::new(NoopDownloadListener),).unwrap();
    let calls = Arc::new(Mutex::new(Vec::new()));
    let provider = TestCookieProvider {
        cookie: Some("cdn=1".to_string()),
        url_marker: "127.0.0.2".to_string(),
        calls: calls.clone(),
    };
    let mut s = spec(format!("{base_a}/start"), &dir.join("out.bin"), 2, None);
    s.headers.insert("Cookie".into(), "site=1".into());
    let outcome = engine.probe_with_cookies(s, Box::new(provider));
    let probe = outcome.probe.as_ref().expect("probe deveria suceder com provider");
    assert_eq!(probe.final_url, target);
    assert!(outcome.error.is_none());
    assert!(calls.lock().unwrap().iter().any(|u| u.contains("127.0.0.2")));

    let reqs_a = seen_a.lock().unwrap().clone();
    assert!(!reqs_a.is_empty());
    for (m, p, cookie) in &reqs_a {
        let c = cookie.clone().unwrap_or_default();
        assert!(c.contains("site=1"), "Cookie original de A ausente em {m} {p}: {c:?}");
        assert!(!c.contains("cdn=1"), "Cookie do CDN vazou para A em {m} {p}: {c:?}");
    }
    let reqs_b = seen_b.lock().unwrap().clone();
    assert!(!reqs_b.is_empty());
    assert!(reqs_b.iter().any(|(m, _, _)| m == "HEAD"), "B deveria receber HEAD");
    assert!(reqs_b.iter().any(|(m, _, _)| m == "GET"), "B deveria receber GET");
    for (m, p, cookie) in &reqs_b {
        let c = cookie.clone().unwrap_or_default();
        assert!(c.contains("cdn=1"), "Cookie do provider ausente em B {m} {p}: {c:?}");
        assert!(!c.contains("site=1"), "Cookie de A vazou para B {m} {p}: {c:?}");
    }
}

#[test]
fn probe_with_cookies_returns_final_url_on_cdn_403() {
    use fluxdl_core::ffi::Engine;
    let seen_b = Arc::new(Mutex::new(Vec::new()));
    let base_b = start_std_redirect_server(
        None,
        Some("cdn=1".to_string()),
        pattern(1000, 0),
        seen_b.clone(),
    );
    let target = format!("{base_b}/file").replace("127.0.0.1", "127.0.0.2");
    let seen_a = Arc::new(Mutex::new(Vec::new()));
    let base_a = start_std_redirect_server(
        Some(target.clone()),
        None,
        Vec::new(),
        seen_a.clone()

    );
    let dir = test_dir("probe-provider-403");
    let db = dir.join("fluxdl.db");
    let engine = Engine::new(db.to_str().unwrap().to_string(), Box::new(NoopDownloadListener),).unwrap();
    let calls = Arc::new(Mutex::new(Vec::new()));
    let provider = TestCookieProvider {
        cookie: None,
        url_marker: "127.0.0.2".to_string(),
        calls: calls.clone(),
    };
    let mut s = spec(format!("{base_a}/start"), &dir.join("out.bin"), 2, None);
    s.headers.insert("Cookie".into(), "site=1".into());
    let outcome = engine.probe_with_cookies(s, Box::new(provider));
    assert!(outcome.probe.is_none());
    assert_eq!(outcome.error.as_deref(), Some("HTTP 403"));
    assert_eq!(outcome.final_url, target);
    let reqs_b = seen_b.lock().unwrap().clone();
    assert!(!reqs_b.is_empty());
    for (_, _, cookie) in &reqs_b {
        assert!(cookie.is_none(), "Cookie não deveria ir para B sem provider: {cookie:?}");
    }
}

fn start_std_challenge_server(
    data: Vec<u8>,
    seen: Arc<Mutex<Vec<(String, String, Option<String>)>>>,
) -> String {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            let mut buf = [0u8; 8192];
            let n = match stream.read(&mut buf) {
                Ok(n) if n > 0 => n,
                _ => continue,
            };
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let mut lines = req.split("\r\n");
            let first = lines.next().unwrap_or("");
            let mut parts = first.split_whitespace();
            let method = parts.next().unwrap_or("GET").to_string();
            let path = parts.next().unwrap_or("/").to_string();
            let mut cookie: Option<String> = None;
            let mut range: Option<String> = None;
            for line in lines {
                if line.is_empty() {
                    break;
                }
                if let Some((k, v)) = line.split_once(':') {
                    if k.trim().eq_ignore_ascii_case("cookie") {
                        cookie = Some(v.trim().to_string());
                    } else if k.trim().eq_ignore_ascii_case("range") {
                        range = Some(v.trim().to_string());
                    }
                }
            }
            seen.lock().unwrap().push((method.clone(), path.clone(), cookie.clone()));
            if path == "/start" {
                let resp = "HTTP/1.1 302 Found\r\nLocation: /file\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes());
                continue;
            }
            let has_challenge = cookie
                .as_deref()
                .map(|c| c.split(';').any(|p| p.trim() == "challenge=1"))
                .unwrap_or(false);
            if !has_challenge {
                // HEAD 403 sem cookie; GET 403 com Set-Cookie challenge=1.
                let set_cookie = if method == "GET" {
                    "Set-Cookie: challenge=1; Path=/\r\n"
                } else {
                    ""
                };
                let resp = format!(
                    "HTTP/1.1 403 Forbidden\r\n{set_cookie}Content-Length: 0\r\nConnection: close\r\n\r\n"
                );
                let _ = stream.write_all(resp.as_bytes());
                continue;
            }
            let total = data.len();
            let (code, body, extra) = if let Some(rv) = range {
                let spec = rv.strip_prefix("bytes=").unwrap_or("");
                let mut sp = spec.split('-');
                let start: usize = sp.next().unwrap_or("0").trim().parse().unwrap_or(0);
                let end_s = sp.next().unwrap_or("").trim();
                let end: usize = if end_s.is_empty() {
                    total.saturating_sub(1)
                } else {
                    end_s.parse().unwrap_or(total.saturating_sub(1))
                };
                if start >= total {
                    (
                        "416 Range Not Satisfiable".to_string(),
                        Vec::new(),
                        format!("Content-Range: bytes */{total}\r\n"),
                    )
                } else {
                    let end = end.min(total.saturating_sub(1));
                    (
                        "206 Partial Content".to_string(),
                        data[start..=end].to_vec(),
                        format!("Content-Range: bytes {start}-{end}/{total}\r\n"),
                    )
                }
            } else {
                ("200 OK".to_string(), data.clone(), String::new())
            };
            let content_length = if method == "HEAD" { total } else { body.len() };
            let head = format!(
                "HTTP/1.1 {code}\r\nContent-Length: {content_length}\r\nAccept-Ranges: bytes\r\n{extra}Connection: close\r\n\r\n"
            );
            let _ = stream.write_all(head.as_bytes());
            if method != "HEAD" {
                let _ = stream.write_all(&body);
            }
        }
    });
    format!("http://127.0.0.1:{}", addr.port())
}

#[test]
fn probe_error_jar_cookie_flows_to_final_url_download() {
    use fluxdl_core::ffi::Engine;
    let data = pattern(150_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_std_challenge_server(data.clone(), seen.clone());
    let dir = test_dir("probe-challenge-flow");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = Engine::new(db.to_str().unwrap().to_string(), Box::new(NoopDownloadListener),).unwrap();
    let calls = Arc::new(Mutex::new(Vec::new()));
    let provider = TestCookieProvider {
        cookie: None,
        url_marker: String::new(),
        calls: calls.clone(),
    };
    let first = spec(format!("{base}/start"), &out, 2, None);
    let outcome = engine.probe_with_cookies(first, Box::new(provider));
    assert!(outcome.probe.is_none());
    assert_eq!(outcome.error.as_deref(), Some("HTTP 403"));
    assert_eq!(outcome.final_url, format!("{base}/file"));
    let jar: serde_json::Value = serde_json::from_str(&outcome.cookies_json).unwrap();
    let challenge = jar["127.0.0.1"]["challenge"]["value"]
        .as_str()
        .expect("challenge ausente no jar do primeiro probe")
        .to_string();
    assert_eq!(challenge, "1");

    // Fluxo do sheet após a 2ª fase: baixa direto no final_url com o cookie do jar.
    let mut s = spec(outcome.final_url.clone(), &out, 2, None);
    s.headers.insert("Cookie".into(), format!("challenge={challenge}"));
    let id = engine.add_download(s, -1).unwrap();
    let deadline = std::time::Instant::now() + Duration::from_secs(20);
    let mut last = String::new();
    let snap = loop {
        if let Some(snap) = engine.get_download(id.clone()) {
            last = format!(
                "status={} downloaded={} total={} erro={:?}",
                snap.status, snap.downloaded_bytes, snap.total_bytes, snap.error
            );
            if is_terminal(&snap) {
                break snap;
            }
        }
        assert!(std::time::Instant::now() < deadline, "timeout: {last}");
        std::thread::sleep(Duration::from_millis(100));
    };
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
    let reqs = seen.lock().unwrap().clone();
    assert!(reqs.iter().any(|(m, p, c)| m == "GET" && p == "/file"
        && c.as_deref().map(|v| v.contains("challenge=1")).unwrap_or(false)));
}

// ---------------------------------------------------------------------------
// Integridade (ciclo 1): arquivo errado nunca vira COMPLETED.
// Servidor que mente uma vez (trunca, excede, faixa errada, 200 chunked
// maior que o segmento) e depois serve certo: o motor tem que detectar,
// tentar de novo e concluir com o arquivo exato — antes das correções ele
// concluía com o arquivo errado na primeira resposta.
// ---------------------------------------------------------------------------

#[derive(Clone, Copy, PartialEq)]
enum IntegrityMode {
    TruncatedThenFullSingle,
    ExcessThenFullSingle,
    WrongRangeOnce,
    Chunked200Excess,
    ShortRangeUnknownTotal,
    StaleEofConfirmation,
    ShortRangeLearnedSupport,
    Lying416KnownTotal,
    ChunkShortRangeCap,
    Chunked200WithinSegment,
}

async fn start_integrity_server(data: Vec<u8>, mode: IntegrityMode) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let counter = Arc::new(Mutex::new(0usize));
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let data = data.clone();
            let counter = counter.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(0) | Err(_) => return,
                    Ok(n) => n,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                let total = data.len();
                let segmented = matches!(
                    mode,
                    IntegrityMode::WrongRangeOnce
                        | IntegrityMode::Chunked200Excess
                        | IntegrityMode::ChunkShortRangeCap
                        | IntegrityMode::Chunked200WithinSegment
                );
                let mut status = "200 OK";
                let mut extra = String::new();
                if segmented {
                    extra.push_str("Accept-Ranges: bytes\r\n");
                }
                let mut body: Vec<u8> = Vec::new();
                let mut chunked = false;
                if is_head {
                    // HEAD declara o total real; corpo vazio.
                } else {
                    match mode {
                        IntegrityMode::TruncatedThenFullSingle
                        | IntegrityMode::ExcessThenFullSingle => {
                            if range.is_some() {
                                // Probe GET Range 0-0: 200 com total no CL.
                                body = data.clone();
                            } else {
                                let count = {
                                    let mut c = counter.lock().unwrap();
                                    *c += 1;
                                    *c
                                };
                                body = if count == 1 {
                                    match mode {
                                        IntegrityMode::TruncatedThenFullSingle => {
                                            data[..total / 2].to_vec()
                                        }
                                        _ => {
                                            let mut b = data.clone();
                                            b.extend(pattern(100_000, 77));
                                            b
                                        }
                                    }
                                } else {
                                    data.clone()
                                };
                            }
                        }
                        IntegrityMode::WrongRangeOnce => match range {
                            Some((start, end)) => {
                                let end = end.min(total.saturating_sub(1));
                                let len = end - start + 1;
                                let count = {
                                    let mut c = counter.lock().unwrap();
                                    *c += 1;
                                    *c
                                };
                                status = "206 Partial Content";
                                if count == 1 {
                                    // Faixa deslocada: corpo de outro offset.
                                    let wrong_start = if start == 0 { 1 } else { 0 };
                                    body = (0..len)
                                        .map(|i| data.get(wrong_start + i).copied().unwrap_or(0))
                                        .collect();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {}-{}/{}\r\n",
                                        wrong_start,
                                        wrong_start + len - 1,
                                        total
                                    ));
                                } else {
                                    body = data[start..=end].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {start}-{end}/{total}\r\n"
                                    ));
                                }
                            }
                            None => body = data.clone(),
                        },
                        IntegrityMode::Chunked200Excess => {
                            if range.is_some() {
                                // 200 chunked (sem Content-Length) com o
                                // arquivo inteiro, maior que qualquer segmento.
                                chunked = true;
                                body = data.clone();
                            } else {
                                body = data.clone();
                            }
                        }
                        IntegrityMode::ShortRangeUnknownTotal => match range {
                            // Total sempre `*`: probe vira supports_ranges
                            // com total -1. Faixa capada em 100 KiB; pedir
                            // além do fim responde 416 bytes */total.
                            Some((start, end)) => {
                                if start >= total {
                                    status = "416 Range Not Satisfiable";
                                    extra.push_str(&format!("Content-Range: bytes */{total}\r\n"));
                                } else {
                                    let capped = end.min(start + 99_999).min(total - 1);
                                    status = "206 Partial Content";
                                    body = data[start..=capped].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {start}-{capped}/*\r\n"
                                    ));
                                }
                            }
                            None => body = data.clone(),
                        },
                        IntegrityMode::StaleEofConfirmation => {
                            // Sequência que explorava a marca de EOF obsoleta:
                            // 1) probe 206 0-0/*; 2) faixa curta 0-99999/*
                            // (marca confirmação pendente); 3) faixa declarada
                            // até o fim mas corpo truncado em 50 KiB (prova
                            // que o arquivo vai além do offset parcial);
                            // 4) 416 com total == offset parcial — NÃO pode
                            // concluir; 5) restante certo; 6) 416 legítimo.
                            let count = {
                                let mut c = counter.lock().unwrap();
                                *c += 1;
                                *c
                            };
                            match range {
                                Some((start, _)) if count == 4 => {
                                    status = "416 Range Not Satisfiable";
                                    extra.push_str(&format!(
                                        "Content-Range: bytes */{start}\r\n"
                                    ));
                                }
                                Some((start, _)) if count == 3 => {
                                    status = "206 Partial Content";
                                    body = data[start..start + 50_000].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {start}-{}/*\r\n",
                                        total - 1
                                    ));
                                }
                                Some((start, end)) => {
                                    if start >= total {
                                        status = "416 Range Not Satisfiable";
                                        extra.push_str(&format!(
                                            "Content-Range: bytes */{total}\r\n"
                                        ));
                                    } else if count <= 2 {
                                        let capped =
                                            end.min(start + 99_999).min(total - 1);
                                        status = "206 Partial Content";
                                        body = data[start..=capped].to_vec();
                                        extra.push_str(&format!(
                                            "Content-Range: bytes {start}-{capped}/*\r\n"
                                        ));
                                    } else {
                                        status = "206 Partial Content";
                                        body = data[start..].to_vec();
                                        extra.push_str(&format!(
                                            "Content-Range: bytes {start}-{}/*\r\n",
                                            total - 1
                                        ));
                                    }
                                }
                                None => body = data.clone(),
                            }
                        }
                        IntegrityMode::ShortRangeLearnedSupport => {
                            // Probe GET 0-0 responde 200 (supports_ranges
                            // false, total conhecido); o download sem Range
                            // responde 206 curto e as continuações por
                            // Range também são capadas em 100 KiB.
                            let count = {
                                let mut c = counter.lock().unwrap();
                                *c += 1;
                                *c
                            };
                            match range {
                                Some((start, end)) if count > 1 => {
                                    let capped = end.min(start + 99_999).min(total - 1);
                                    status = "206 Partial Content";
                                    body = data[start..=capped].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {start}-{capped}/{total}\r\n"
                                    ));
                                }
                                Some(_) => body = data.clone(),
                                None => {
                                    let capped = 99_999.min(total - 1);
                                    status = "206 Partial Content";
                                    body = data[..=capped].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes 0-{capped}/{total}\r\n"
                                    ));
                                }
                            }
                        }
                        IntegrityMode::Lying416KnownTotal => {
                            // Total CONHECIDO (probe 200 com CL), faixa curta
                            // 206 aprendida, e na continuação um 416
                            // mentiroso declarando total == offset parcial.
                            // Aceitar concluiria truncado ignorando o total
                            // conhecido; o certo é erro recuperável e a
                            // tentativa seguinte serve o restante.
                            let count = {
                                let mut c = counter.lock().unwrap();
                                *c += 1;
                                *c
                            };
                            match range {
                                Some((start, _)) if count == 3 => {
                                    status = "416 Range Not Satisfiable";
                                    extra.push_str(&format!(
                                        "Content-Range: bytes */{start}\r\n"
                                    ));
                                }
                                Some((start, end)) if count > 1 => {
                                    let capped = end.min(total - 1);
                                    status = "206 Partial Content";
                                    body = data[start..=capped].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes {start}-{capped}/{total}\r\n"
                                    ));
                                }
                                Some(_) => body = data.clone(),
                                None => {
                                    let capped = 99_999.min(total - 1);
                                    status = "206 Partial Content";
                                    body = data[..=capped].to_vec();
                                    extra.push_str(&format!(
                                        "Content-Range: bytes 0-{capped}/{total}\r\n"
                                    ));
                                }
                            }
                        }
                        IntegrityMode::ChunkShortRangeCap => match range {
                            // CDN que capa a faixa do segmento em 32 KiB:
                            // segmento de 256 KiB vem em 8 respostas 206.
                            Some((start, end)) => {
                                let capped = end.min(start + 32_767).min(total - 1);
                                status = "206 Partial Content";
                                body = data[start..=capped].to_vec();
                                extra.push_str(&format!(
                                    "Content-Range: bytes {start}-{capped}/{total}\r\n"
                                ));
                            }
                            None => body = data.clone(),
                        },
                        IntegrityMode::Chunked200WithinSegment => {
                            if range == Some((0, 0)) {
                                // Probe confirma ranges de verdade.
                                status = "206 Partial Content";
                                extra.push_str(&format!(
                                    "Content-Range: bytes 0-0/{total}\r\n"
                                ));
                                body = data[..1].to_vec();
                            } else if range.is_some() {
                                // 200 chunked sem Content-Length, mas o
                                // corpo cabe no segmento único: tem que
                                // concluir segmentado, sem fallback single.
                                chunked = true;
                                body = data.clone();
                            } else {
                                body = data.clone();
                            }
                        }
                    }
                }
                let header = if chunked {
                    format!(
                        "HTTP/1.1 {status}\r\nTransfer-Encoding: chunked\r\n{extra}Connection: close\r\n\r\n"
                    )
                } else {
                    let content_length = if is_head { total } else { body.len() };
                    format!(
                        "HTTP/1.1 {status}\r\nContent-Length: {content_length}\r\n{extra}Connection: close\r\n\r\n"
                    )
                };
                let _ = socket.write_all(header.as_bytes()).await;
                if chunked {
                    for part in body.chunks(64 * 1024) {
                        let _ = socket
                            .write_all(format!("{:x}\r\n", part.len()).as_bytes())
                            .await;
                        let _ = socket.write_all(part).await;
                        let _ = socket.write_all(b"\r\n").await;
                    }
                    let _ = socket.write_all(b"0\r\n\r\n").await;
                } else if !body.is_empty() {
                    let _ = socket.write_all(&body).await;
                }
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

#[tokio::test(flavor = "multi_thread")]
async fn single_truncated_body_never_completes_wrong() {
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::TruncatedThenFullSingle).await;
    let dir = test_dir("single-truncated");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, snap.total_bytes);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn single_excess_body_never_completes_wrong() {
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::ExcessThenFullSingle).await;
    let dir = test_dir("single-excess");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, snap.total_bytes);
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn segmented_wrong_content_range_never_corrupts() {
    let data = pattern(700_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::WrongRangeOnce).await;
    let dir = test_dir("wrong-range");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 4, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn chunk_200_chunked_excess_falls_back_without_invading() {
    let data = pattern(700_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::Chunked200Excess).await;
    let dir = test_dir("chunk200-excess");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 4, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(
        !snap.supports_ranges,
        "excesso no 200 do segmento deve cair para o fallback single"
    );
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn single_short_range_unknown_total_continues_until_416() {
    // Probe: 206 bytes 0-0/* (supports_ranges, total -1). Servidor capa a
    // faixa em 100 KiB e fecha exato na faixa: sem continuação, o motor
    // declarava COMPLETED truncado. Agora continua por Range até o 416
    // confirmar offset == total.
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::ShortRangeUnknownTotal).await;
    let dir = test_dir("short-range-unknown-total");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, data.len() as i64);
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn single_stale_eof_confirmation_never_completes_truncated() {
    // Faixa curta com total `*` marca confirmação de EOF pendente; a faixa
    // seguinte declara ir até o fim mas entrega corpo truncado, e depois o
    // servidor manda 416 com total == offset parcial. A marca obsoleta não
    // pode aceitar esse 416 (a faixa anterior provou bytes além): o motor
    // trata como erro recuperável, pede o restante e conclui exato.
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::StaleEofConfirmation).await;
    let dir = test_dir("stale-eof-confirmation");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, data.len() as i64);
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn single_short_range_learns_support_and_continues() {
    // Probe diz supports_ranges=false (200), mas o download responde 206
    // curto com total conhecido: o motor aprende o suporte e continua por
    // Range em vez de zerar/repetir até FAILED.
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::ShortRangeLearnedSupport).await;
    let dir = test_dir("short-range-learned");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, data.len() as i64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn single_lying_416_with_known_total_never_completes_truncated() {
    // Total conhecido de 400_000, faixa curta até 100_000 e um 416
    // declarando total == 100_000: aceitar como EOF concluiria truncado
    // ignorando o total conhecido. Tem que ser erro recuperável, pedir o
    // restante de novo e concluir exato.
    let data = pattern(400_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::Lying416KnownTotal).await;
    let dir = test_dir("lying-416-known-total");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, data.len() as i64);
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn segmented_short_range_cap_does_not_burn_attempts() {
    // Faixa do segmento capada em 32 KiB: 8 respostas curtas por segmento
    // de 256 KiB. Com progresso, attempt não é gasto; antes o segmentado
    // morria após 5 faixas curtas.
    let data = pattern(700_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::ChunkShortRangeCap).await;
    let dir = test_dir("chunk-short-range-cap");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(snap.supports_ranges);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn chunk_200_chunked_within_segment_stays_segmented() {
    // Distingue o A6 do código antigo: 200 chunked sem Content-Length com
    // corpo que cabe no segmento único conclui segmentado (supports_ranges
    // continua true); antes caía para o fallback single.
    let data = pattern(200_000, 0);
    let url = start_integrity_server(data.clone(), IntegrityMode::Chunked200WithinSegment).await;
    let dir = test_dir("chunk200-within-segment");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 1, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert!(
        snap.supports_ranges,
        "200 chunked dentro do segmento não pode cair para o fallback single"
    );
    assert_eq!(std::fs::metadata(&out).unwrap().len(), data.len() as u64);
    assert_file_eq(&out, &data);
}

// ---------- ciclo 2: estado/concorrência (B1/B2/B3) ----------

fn slow_state(data: Vec<u8>, no_range: bool) -> Arc<Mutex<ServerState>> {
    Arc::new(Mutex::new(ServerState {
        data,
        etag: "\"v1\"".to_string(),
        no_range,
        remaining_drops: 0,
        drop_after: 50_000,
    }))
}

#[tokio::test(flavor = "multi_thread")]
async fn queued_pause_cancel_never_resurrect_after_slot_frees() {
    // B1: com 1 slot ocupado, pausar/cancelar quem está na fila e depois
    // liberar o slot não pode ressuscitar nenhum dos dois pelo tick.
    let data = pattern(2_000_000, 0);
    let url = start_server(slow_state(data.clone(), false)).await;
    let dir = test_dir("b1-fila");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    engine.set_limits(1, 0, None);

    let out_a = dir.join("a.bin");
    let a = engine
        .add_download(spec_speed(url.clone(), &out_a, 1, None, 500_000), None)
        .unwrap();
    let _ = wait_for(&engine, &a, |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 0, 15).await;

    let out_b = dir.join("b.bin");
    let b = engine.add_download(spec(url.clone(), &out_b, 1, None), None).unwrap();
    let out_c = dir.join("c.bin");
    let c = engine.add_download(spec(url.clone(), &out_c, 1, None), None).unwrap();
    engine.pause_download(&b).unwrap();
    engine.cancel_download(&c).unwrap();

    // Libera o slot: vários ticks acontecem com B pausado e C cancelado.
    engine.cancel_download(&a).unwrap();
    tokio::time::sleep(Duration::from_millis(1_500)).await;

    let snap_b = engine.get_download(&b).unwrap();
    assert_eq!(snap_b.status, "PAUSED", "pausado ressuscitou: {snap_b:?}");
    assert_eq!(snap_b.downloaded_bytes, 0);
    let snap_c = engine.get_download(&c).unwrap();
    assert_eq!(snap_c.status, "CANCELLED", "cancelado ressuscitou: {snap_c:?}");
    assert_eq!(snap_c.downloaded_bytes, 0);

    // E a retomada legítima continua funcionando depois disso.
    engine.resume_download(&b, None).unwrap();
    let done = wait_for(&engine, &b, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out_b, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn delete_during_download_no_write_after_return() {
    // B2: delete aguarda o worker; depois que retorna, nenhum byte mais
    // é escrito no destino (o Kotlin apaga o output em seguida).
    let data = pattern(3_000_000, 0);
    // Sem Range = single sequencial: o tamanho do arquivo cresce com a escrita.
    let url = start_server(slow_state(data, true)).await;
    let dir = test_dir("b2-delete");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 1, None, 300_000), None)
        .unwrap();
    let _ = wait_for(&engine, &id, |s| s.downloaded_bytes > 100_000, 15).await;

    let started = std::time::Instant::now();
    engine.delete_download(&id, false).unwrap();
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "delete demorou demais para o ack: {:?}",
        started.elapsed()
    );
    assert!(engine.get_download(&id).is_none(), "registro deveria sumir");
    let len_after = std::fs::metadata(&out).unwrap().len();
    assert!(len_after > 0, "deveria ter escrita parcial antes do delete");
    tokio::time::sleep(Duration::from_millis(1_500)).await;
    let len_later = std::fs::metadata(&out).unwrap().len();
    assert_eq!(
        len_after, len_later,
        "worker escreveu depois do delete retornar ({len_after} -> {len_later})"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn delete_with_file_during_download_stays_gone() {
    let data = pattern(3_000_000, 0);
    let url = start_server(slow_state(data, true)).await;
    let dir = test_dir("b2-delete-file");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 1, None, 300_000), None)
        .unwrap();
    let _ = wait_for(&engine, &id, |s| s.downloaded_bytes > 100_000, 15).await;
    engine.delete_download(&id, true).unwrap();
    assert!(!out.exists(), "arquivo deveria ser removido");
    tokio::time::sleep(Duration::from_millis(1_200)).await;
    assert!(!out.exists(), "arquivo ressuscitou após o delete");
    assert!(engine.list_downloads().is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn delete_pause_cancel_idempotent_resume_missing_errors() {
    // Item fantasma: excluir de novo / pausar / cancelar item que já
    // sumiu é sucesso silencioso; retomar/atualizar link de item que
    // não existe continua erro (a UI humaniza).
    let data = pattern(200_000, 0);
    let url = start_server(slow_state(data, false)).await;
    let dir = test_dir("idempotent-actions");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url.clone(), &out, 1, None), None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);

    engine.delete_download(&id, true).unwrap();
    assert!(engine.get_download(&id).is_none());
    // Segunda e terceira exclusões: Ok, sem "download não encontrado".
    engine.delete_download(&id, true).unwrap();
    engine.delete_download(&id, false).unwrap();
    engine.pause_download(&id).unwrap();
    engine.cancel_download(&id).unwrap();
    // Id que nunca existiu: idem para delete/pause/cancel.
    engine.delete_download("nunca-existiu", true).unwrap();
    engine.pause_download("nunca-existiu").unwrap();
    engine.cancel_download("nunca-existiu").unwrap();
    // Resume/update_url de item sumido: erro real.
    assert!(engine.resume_download(&id, None).is_err());
    assert!(engine.update_url(&id, &url, None, false).is_err());
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn concurrent_delete_both_ok_and_file_stays_gone() {
    // Dois deletes ao mesmo tempo (toque duplo/lote): ambos Ok, e o
    // segundo só retorna depois que o primeiro terminou — arquivo
    // apagado não ressuscita nem é escrito depois.
    let data = pattern(3_000_000, 0);
    let url = start_server(slow_state(data, true)).await;
    let dir = test_dir("concurrent-delete");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 1, None, 300_000), None)
        .unwrap();
    let _ = wait_for(&engine, &id, |s| s.downloaded_bytes > 100_000, 15).await;
    let (e1, e2) = (engine.clone(), engine.clone());
    let (i1, i2) = (id.clone(), id.clone());
    let t1 = std::thread::spawn(move || e1.delete_download(&i1, true));
    let t2 = std::thread::spawn(move || e2.delete_download(&i2, true));
    t1.join().unwrap().unwrap();
    t2.join().unwrap().unwrap();
    assert!(engine.get_download(&id).is_none());
    assert!(!out.exists(), "arquivo deveria ter sido removido");
    tokio::time::sleep(Duration::from_millis(1_000)).await;
    assert!(!out.exists(), "arquivo ressuscitou após deletes concorrentes");
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn cancel_during_rate_limit_sleep_frees_slot_fast() {
    // B3: worker dormindo no rate limiter (5 KB/s, bloco de dezenas de KiB
    // = vários segundos de sono) acorda na hora no cancel e libera o slot
    // para o próximo da fila, sem esperar o sono acabar.
    let data = pattern(2_000_000, 0);
    let url = start_server(slow_state(data.clone(), false)).await;
    let dir = test_dir("b3-ratelimit");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    engine.set_limits(1, 0, None);

    let out_a = dir.join("a.bin");
    let a = engine
        .add_download(spec_speed(url.clone(), &out_a, 1, None, 5_000), None)
        .unwrap();
    let _ = wait_for(&engine, &a, |s| s.status == "DOWNLOADING", 15).await;
    // Dá tempo de entrar no sono do rate limiter.
    tokio::time::sleep(Duration::from_millis(1_000)).await;

    let out_b = dir.join("b.bin");
    let b = engine.add_download(spec(url, &out_b, 1, None), None).unwrap();
    let started = std::time::Instant::now();
    engine.cancel_download(&a).unwrap();
    let done = wait_for(&engine, &b, is_terminal, 10).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert!(
        started.elapsed() < Duration::from_secs(6),
        "slot demorou a liberar após cancel no rate limit: {:?}",
        started.elapsed()
    );
    assert_file_eq(&out_b, &data);
    let snap_a = engine.get_download(&a).unwrap();
    assert_eq!(snap_a.status, "CANCELLED");
}

#[tokio::test(flavor = "multi_thread")]
async fn delete_vs_resume_hammer_never_resurrects_or_writes_after() {
    // Delete × resume/update_url concorrentes: enquanto o delete espera
    // o ack, outra thread martela resume e update_url. Depois do Ok do
    // delete, nada pode ressuscitar nem escrever no destino. No código
    // antigo, resume gravava QUEUED incondicionalmente durante a espera
    // e um worker novo nascia escrevendo após a remoção.
    let data = pattern(3_000_000, 0);
    let url = start_server(slow_state(data, true)).await;
    for round in 0..3 {
        let dir = test_dir(&format!("b2-delete-resume-{round}"));
        let out = dir.join("file.bin");
        let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
        let id = engine
            .add_download(spec_speed(url.clone(), &out, 1, None, 200_000), None)
            .unwrap();
        let _ = wait_for(&engine, &id, |s| s.downloaded_bytes > 50_000, 15).await;

        // Resume durante DOWNLOADING não reenfileira.
        engine.resume_download(&id, None).unwrap();
        let snap = engine.get_download(&id).unwrap();
        assert_eq!(
            snap.status, "DOWNLOADING",
            "resume reenfileirou download em andamento: {snap:?}"
        );

        let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let hammer = {
            let (engine, id, url, stop) = (engine.clone(), id.clone(), url.clone(), stop.clone());
            std::thread::spawn(move || {
                while !stop.load(std::sync::atomic::Ordering::Relaxed) {
                    let _ = engine.resume_download(&id, None);
                    let _ = engine.update_url(&id, &url, None, false);
                    std::thread::sleep(Duration::from_millis(5));
                }
            })
        };
        // Dá tempo de o martelo estar ativo antes e durante o delete.
        tokio::time::sleep(Duration::from_millis(200)).await;
        engine.delete_download(&id, false).unwrap();
        stop.store(true, std::sync::atomic::Ordering::Relaxed);
        hammer.join().unwrap();

        assert!(engine.get_download(&id).is_none(), "registro ressuscitou");
        assert!(
            engine.resume_download(&id, None).is_err(),
            "resume após delete deveria falhar"
        );
        let len_after = std::fs::metadata(&out).map(|m| m.len()).unwrap_or(0);
        tokio::time::sleep(Duration::from_millis(1_500)).await;
        let len_later = std::fs::metadata(&out).map(|m| m.len()).unwrap_or(0);
        assert_eq!(
            len_after, len_later,
            "rodada {round}: escreveu após o delete ({len_after} -> {len_later})"
        );
        assert!(engine.get_download(&id).is_none(), "registro ressuscitou depois");
        engine.shutdown();
    }
}

// ---------- ciclo 3: retomada íntegra (A5) + If-Range (A4) ----------

#[derive(Clone, Copy, PartialEq)]
enum VersionMode {
    /// Servidor correto: If-Range divergente -> 200 com a versão nova.
    IfRangeHonored,
    /// Servidor que ignora If-Range: 206 da versão nova com ETag novo.
    IfRangeIgnored,
    /// Só ETag fraco: If-Range tem que ser o Last-Modified.
    WeakEtag,
}

struct VersionState {
    v1: Vec<u8>,
    v2: Vec<u8>,
    current: u8,
    flip_on_first_range_get: bool,
    seen_if_range: Vec<String>,
}

async fn start_version_server(
    state: Arc<Mutex<VersionState>>,
    mode: VersionMode,
) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let state = state.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(0) | Err(_) => return,
                    Ok(n) => n,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_string();
                let lower = request.to_lowercase();
                let is_head = lower.starts_with("head ");
                let range = parse_range(&lower);
                let if_range = lower
                    .lines()
                    .find_map(|l| l.strip_prefix("if-range:"))
                    .map(|v| v.trim().to_string());
                let (status, body, etag, total) = {
                    let mut st = state.lock().unwrap();
                    if !is_head && range.is_some() {
                        if let Some(v) = &if_range {
                            st.seen_if_range.push(v.clone());
                        }
                        if st.flip_on_first_range_get
                            && st.current == 1
                            && range != Some((0, 0))
                        {
                            // A versão muda entre o probe (HEAD + GET
                            // Range 0-0) e o primeiro chunk.
                            st.current = 2;
                        }
                    }
                    let data = if st.current == 1 { &st.v1 } else { &st.v2 };
                    let total = data.len();
                    let etag = match mode {
                        VersionMode::WeakEtag => format!("W/\"v{}\"", st.current),
                        _ => format!("\"v{}\"", st.current),
                    };
                    if is_head {
                        ("200 OK", Vec::new(), etag, total)
                    } else if let Some((start, end)) = range {
                        let end = end.min(total.saturating_sub(1));
                        match mode {
                            VersionMode::IfRangeHonored
                                if if_range
                                    .as_deref()
                                    .is_some_and(|v| v != etag.to_lowercase()) =>
                            {
                                // If-Range não bate: arquivo novo inteiro.
                                ("200 OK", data.clone(), etag, total)
                            }
                            _ => (
                                "206 Partial Content",
                                data[start..=end].to_vec(),
                                etag,
                                total,
                            ),
                        }
                    } else {
                        ("200 OK", data.clone(), etag, total)
                    }
                };
                let mut extra = format!("ETag: {etag}\r\nAccept-Ranges: bytes\r\n");
                extra.push_str("Last-Modified: Wed, 01 Jan 2025 00:00:00 GMT\r\n");
                if status.starts_with("206") {
                    if let Some((start, end)) = range {
                        let end = end.min(total.saturating_sub(1));
                        extra.push_str(&format!(
                            "Content-Range: bytes {start}-{end}/{total}\r\n"
                        ));
                    }
                }
                let content_length = if is_head { total } else { body.len() };
                let header = format!(
                    "HTTP/1.1 {status}\r\nContent-Length: {content_length}\r\n{extra}Connection: close\r\n\r\n"
                );
                let _ = socket.write_all(header.as_bytes()).await;
                if !body.is_empty() {
                    let _ = socket.write_all(&body).await;
                }
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

fn version_state(v1: Vec<u8>, v2: Vec<u8>, flip: bool) -> Arc<Mutex<VersionState>> {
    Arc::new(Mutex::new(VersionState {
        v1,
        v2,
        current: 1,
        flip_on_first_range_get: flip,
        seen_if_range: Vec::new(),
    }))
}

#[tokio::test(flavor = "multi_thread")]
async fn if_range_sent_and_change_mid_download_restarts_clean() {
    // Probe vê v1; no primeiro GET de faixa o servidor já é v2 e responde
    // 200 ao If-Range "v1" (semântica correta). O motor não pode misturar:
    // reinicia limpo, re-sonda v2 e conclui a versão nova exata.
    let v1 = pattern(700_000, 0);
    let v2 = pattern(700_000, 100);
    let state = version_state(v1, v2.clone(), true);
    let url = start_version_server(state.clone(), VersionMode::IfRangeHonored).await;
    let dir = test_dir("if-range-change");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &v2);
    let seen = state.lock().unwrap().seen_if_range.clone();
    assert!(
        seen.iter().any(|v| v == "\"v1\""),
        "If-Range da versão do probe não foi enviado: {seen:?}"
    );
    assert!(
        seen.iter().any(|v| v == "\"v2\""),
        "após o reinício, If-Range deveria ser o da versão nova: {seen:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn etag_divergent_206_never_mixes_versions() {
    // Servidor ignora o If-Range e serve 206 da versão nova com ETag novo:
    // a divergência tem que ser detectada antes de escrever, com reinício
    // limpo e conclusão exata da versão nova.
    let v1 = pattern(700_000, 0);
    let v2 = pattern(700_000, 100);
    let state = version_state(v1, v2.clone(), true);
    let url = start_version_server(state.clone(), VersionMode::IfRangeIgnored).await;
    let dir = test_dir("etag-divergent-206");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &v2);
    let seen = state.lock().unwrap().seen_if_range.clone();
    assert!(
        seen.iter().any(|v| v == "\"v1\"") && seen.iter().any(|v| v == "\"v2\""),
        "If-Range v1 e depois v2 esperados: {seen:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn weak_etag_uses_last_modified_as_if_range() {
    // ETag fraco não pode ir no If-Range (RFC 9110 §13.1.5): o validador
    // enviado tem que ser a data do Last-Modified.
    let v1 = pattern(400_000, 0);
    let state = version_state(v1.clone(), pattern(400_000, 100), false);
    let url = start_version_server(state.clone(), VersionMode::WeakEtag).await;
    let dir = test_dir("weak-etag-if-range");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_file_eq(&out, &v1);
    let seen = state.lock().unwrap().seen_if_range.clone();
    assert!(!seen.is_empty(), "nenhum If-Range enviado");
    assert!(
        seen.iter()
            .all(|v| v == "wed, 01 jan 2025 00:00:00 gmt"),
        "If-Range deveria ser o Last-Modified, nunca o ETag fraco: {seen:?}"
    );
}

/// Pausa um download segmentado com progresso real e espera o worker parar
/// de escrever (downloaded estável), para o teste poder mexer no arquivo.
async fn pause_with_progress(
    engine: &Arc<CoreEngine>,
    id: &str,
) -> fluxdl_core::model::DownloadSnapshot {
    let _ = wait_for(
        engine,
        id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 1_200_000,
        15,
    )
    .await;
    engine.pause_download(id).unwrap();
    let paused = wait_for(engine, id, |s| s.status == "PAUSED", 15).await;
    let mut stable = 0;
    let mut last = paused.downloaded_bytes;
    while stable < 3 {
        tokio::time::sleep(Duration::from_millis(200)).await;
        let now = engine.get_download(id).unwrap().downloaded_bytes;
        if now == last {
            stable += 1;
        } else {
            stable = 0;
            last = now;
        }
    }
    paused
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_truncated_file_demotes_segments_and_completes_exact() {
    // DB diz segmentos done além de 200_000, mas o arquivo foi truncado
    // para 200_000 (crash/queda/apagamento parcial): a retomada rebaixa o
    // que não tem lastro e baixa de novo. Sem a validação, os segmentos
    // "done" eram pulados e o arquivo concluía com buracos de zeros.
    let data = pattern(3_000_000, 0);
    let state = slow_state(data.clone(), false);
    let url = start_server(state).await;
    let dir = test_dir("resume-truncated");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    std::fs::OpenOptions::new()
        .write(true)
        .open(&out)
        .unwrap()
        .set_len(200_000)
        .unwrap();
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, data.len() as i64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_missing_file_redownloads_and_completes_exact() {
    // Arquivo apagado com o DB afirmando progresso: nenhum done tem
    // lastro, tudo é rebaixado e baixado de novo.
    let data = pattern(3_000_000, 0);
    let state = slow_state(data.clone(), false);
    let url = start_server(state).await;
    let dir = test_dir("resume-missing");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    std::fs::remove_file(&out).unwrap();
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, data.len() as i64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_replaced_file_same_engine_redownloads_exact() {
    // Arquivo substituído (outro inode, conteúdo lixo) com a MESMA engine
    // viva: o Target cacheado apontava para o inode removido. Sem conferir
    // dev+inode e reabrir, a escrita sumia do caminho e a validação
    // aprovava done velho. Tem que reabrir, rebaixar e concluir exato.
    let data = pattern(3_000_000, 0);
    let state = slow_state(data.clone(), false);
    let url = start_server(state).await;
    let dir = test_dir("resume-replaced");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    std::fs::remove_file(&out).unwrap();
    std::fs::write(&out, pattern(500_000, 200)).unwrap();
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, data.len() as i64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_replaced_file_grade_done_aggregate_zero_restarts_exact() {
    // Grade com done > 0 mas agregado downloaded_bytes = 0 (falha entre
    // update_chunk_done e o agregado) + arquivo substituído por lixo do
    // tamanho total: zerar grade/progresso tem que ser incondicional ao
    // target_replaced. Condicionado ao agregado, a validação aprovava o
    // done velho contra o lixo e concluía com os bytes errados.
    let data = pattern(3_000_000, 0);
    let state = slow_state(data.clone(), false);
    let url = start_server(state).await;
    let dir = test_dir("resume-replaced-agg-zero");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    {
        let conn = rusqlite::Connection::open(&db).unwrap();
        let grade_done: i64 = conn
            .query_row(
                "SELECT COALESCE(SUM(done_bytes),0) FROM chunks WHERE download_id=?1",
                rusqlite::params![id],
                |r| r.get(0),
            )
            .unwrap();
        assert!(grade_done > 0, "grade deveria ter done > 0");
        conn.execute(
            "UPDATE downloads SET downloaded_bytes=0 WHERE id=?1",
            rusqlite::params![id],
        )
        .unwrap();
    }
    std::fs::remove_file(&out).unwrap();
    std::fs::write(&out, pattern(data.len(), 200)).unwrap();
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, data.len() as i64);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_etag_changed_grade_done_aggregate_zero_restarts_exact() {
    // Espelho do target_replaced: grade com done > 0 mas agregado
    // downloaded_bytes = 0 + ETag trocado entre pausa e retomada. O reset
    // por validador mudado tem que ser incondicional; condicionado ao
    // agregado, a validação aprovava o done da v1 e o restante vinha da
    // v2 — arquivo final misturando as duas versões.
    let v1 = pattern(3_000_000, 0);
    let v2 = pattern(3_000_000, 100);
    let state = version_state(v1, v2.clone(), false);
    let url = start_version_server(state.clone(), VersionMode::IfRangeHonored).await;
    let dir = test_dir("resume-etag-changed-agg-zero");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    {
        let conn = rusqlite::Connection::open(&db).unwrap();
        let grade_done: i64 = conn
            .query_row(
                "SELECT COALESCE(SUM(done_bytes),0) FROM chunks WHERE download_id=?1",
                rusqlite::params![id],
                |r| r.get(0),
            )
            .unwrap();
        assert!(grade_done > 0, "grade deveria ter done > 0");
        conn.execute(
            "UPDATE downloads SET downloaded_bytes=0 WHERE id=?1",
            rusqlite::params![id],
        )
        .unwrap();
    }
    // Servidor troca de versão enquanto está pausado.
    state.lock().unwrap().current = 2;
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, v2.len() as i64);
    assert_file_eq(&out, &v2);
}

/// Servidor em três fases para o resíduo grade×single: 0 = segmentado v1
/// com total conhecido; 1 = probe Range com total `*` (cai no single)
/// servindo v2; 2 = segmentado v2 com total conhecido. Sem validadores:
/// nada além da limpeza da grade impede a mistura de versões.
struct UnknownTotalPhase {
    phase: usize,
    v1: Vec<u8>,
    v2: Vec<u8>,
}

async fn start_unknown_total_server(state: Arc<Mutex<UnknownTotalPhase>>) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let state = state.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(0) | Err(_) => return,
                    Ok(n) => n,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                let (phase, data) = {
                    let st = state.lock().unwrap();
                    (st.phase, if st.phase == 0 { st.v1.clone() } else { st.v2.clone() })
                };
                let total = data.len();
                let mut status = "200 OK";
                let mut extra = String::new();
                let mut body: Vec<u8> = Vec::new();
                if phase == 1 {
                    // Total desconhecido: HEAD sem Content-Length/Accept-Ranges
                    // força o probe GET 0-0, que responde 206 com total `*`.
                    if !is_head {
                        match range {
                            Some((start, end)) if start < total => {
                                let end = end.min(total - 1);
                                status = "206 Partial Content";
                                body = data[start..=end].to_vec();
                                extra.push_str(&format!(
                                    "Content-Range: bytes {start}-{end}/*\r\n"
                                ));
                            }
                            Some(_) => {
                                status = "416 Range Not Satisfiable";
                                extra.push_str(&format!("Content-Range: bytes */{total}\r\n"));
                            }
                            None => body = data.clone(),
                        }
                    }
                    let header = format!(
                        "HTTP/1.1 {status}\r\nContent-Length: {}\r\n{extra}Connection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = socket.write_all(header.as_bytes()).await;
                    let _ = socket.write_all(&body).await;
                } else {
                    extra.push_str("Accept-Ranges: bytes\r\n");
                    if !is_head {
                        match range {
                            Some((start, end)) if start < total => {
                                let end = end.min(total - 1);
                                status = "206 Partial Content";
                                body = data[start..=end].to_vec();
                                extra.push_str(&format!(
                                    "Content-Range: bytes {start}-{end}/{total}\r\n"
                                ));
                            }
                            Some(_) => {
                                status = "416 Range Not Satisfiable";
                                extra.push_str(&format!("Content-Range: bytes */{total}\r\n"));
                            }
                            None => body = data.clone(),
                        }
                    }
                    let declared = if is_head { total } else { body.len() };
                    let header = format!(
                        "HTTP/1.1 {status}\r\nContent-Length: {declared}\r\n{extra}Connection: close\r\n\r\n"
                    );
                    let _ = socket.write_all(header.as_bytes()).await;
                    let _ = socket.write_all(&body).await;
                }
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

#[tokio::test(flavor = "multi_thread")]
async fn single_unknown_total_clears_grid_no_version_mix() {
    // Segmentado v1 pausa com grade; retomada com probe total `*` cai no
    // single servindo v2 e sobrescreve a partir do agregado; pausa de
    // novo; retomada segmentada v2. Se a grade v1 sobrevivesse ao single,
    // ela seria validada pelo tamanho e os segmentos "done" (bytes v1)
    // seriam pulados — arquivo final misturando v1+v2.
    let v1 = pattern(3_000_000, 0);
    let v2 = pattern(3_000_000, 100);
    let state = Arc::new(Mutex::new(UnknownTotalPhase {
        phase: 0,
        v1,
        v2: v2.clone(),
    }));
    let url = start_unknown_total_server(state.clone()).await;
    let dir = test_dir("single-unknown-total-grid");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = pause_with_progress(&engine, &id).await;
    {
        let conn = rusqlite::Connection::open(&db).unwrap();
        let grade: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM chunks WHERE download_id=?1",
                rusqlite::params![id],
                |r| r.get(0),
            )
            .unwrap();
        assert!(grade > 0, "segmentado deveria ter grade persistida");
    }
    // Fase single total `*` servindo v2: sobrescreve e pausa no meio.
    state.lock().unwrap().phase = 1;
    engine.resume_download(&id, None).unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 1_700_000,
        15,
    )
    .await;
    let _ = pause_with_progress(&engine, &id).await;
    {
        let conn = rusqlite::Connection::open(&db).unwrap();
        let grade: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM chunks WHERE download_id=?1",
                rusqlite::params![id],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(grade, 0, "execução single tem que limpar a grade");
        let segments_total: i64 = conn
            .query_row(
                "SELECT segments_total FROM downloads WHERE id=?1",
                rusqlite::params![id],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(segments_total, 0, "single não tem segmentos");
    }
    // Fase segmentada v2: sem grade velha, reparticiona e conclui exato.
    state.lock().unwrap().phase = 2;
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_eq!(done.downloaded_bytes, v2.len() as i64);
    assert_file_eq(&out, &v2);
}

// ---------- ciclo 4: retry com backoff/Retry-After e SHA cancelável ----------

struct RetryServerState {
    data: Vec<u8>,
    declared_total: Option<usize>,
    /// Falhas injetadas no HEAD (probe), em ordem: (status,
    /// Retry-After opcional — None = sem header).
    head_failures: Vec<(u16, Option<String>)>,
    /// Falhas injetadas no GET de download (não no probe 0-0).
    get_failures: Vec<(u16, Option<String>)>,
    tiny_range: bool,
    /// Teto de bytes por resposta de faixa (CDN que capa o Range);
    /// o probe 0-0 não é capado nem consome o atraso abaixo.
    capped_range_bytes: Option<usize>,
    /// Atrasa uma única resposta capada: garante que o outro
    /// worker já registrou o cooldown antes de este precisar
    /// pedir de novo (ordem determinística no teste multiworker).
    capped_delay_once: Option<Duration>,
    permanent: Option<u16>,
    requests: Vec<(std::time::Instant, String)>,
}

fn retry_state(data: Vec<u8>) -> Arc<Mutex<RetryServerState>> {
    Arc::new(Mutex::new(RetryServerState {
        data,
        declared_total: None,
        head_failures: Vec::new(),
        get_failures: Vec::new(),
        tiny_range: false,
        capped_range_bytes: None,
        capped_delay_once: None,
        permanent: None,
        requests: Vec::new(),
    }))
}

async fn start_retry_server(state: Arc<Mutex<RetryServerState>>) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let state = state.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(0) | Err(_) => return,
                    Ok(n) => n,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                let (status, extra, body, declared, delay) = {
                    let mut st = state.lock().unwrap();
                    st.requests.push((
                        std::time::Instant::now(),
                        if is_head {
                            "HEAD".to_string()
                        } else {
                            format!("GET {range:?}")
                        },
                    ));
                    let total = st.declared_total.unwrap_or(st.data.len());
                    if let Some(code) = st.permanent {
                        (code, String::new(), Vec::new(), 0usize, Duration::ZERO)
                    } else if is_head && !st.head_failures.is_empty() {
                        let (code, after) = st.head_failures.remove(0);
                        (
                            code,
                            after
                                .map(|a| format!("Retry-After: {a}\r\n"))
                                .unwrap_or_default(),
                            Vec::new(),
                            0usize,
                            Duration::ZERO,
                        )
                    } else if !is_head
                        && range != Some((0, 0))
                        && !st.get_failures.is_empty()
                    {
                        let (code, after) = st.get_failures.remove(0);
                        (
                            code,
                            after
                                .map(|a| format!("Retry-After: {a}\r\n"))
                                .unwrap_or_default(),
                            Vec::new(),
                            0usize,
                            Duration::ZERO,
                        )
                    } else if is_head {
                        (
                            200,
                            "Accept-Ranges: bytes\r\nETag: \"v1\"\r\n".to_string(),
                            Vec::new(),
                            total,
                            Duration::ZERO,
                        )
                    } else if let Some((start, end)) = range {
                        if start >= total {
                            (
                                416,
                                format!("Content-Range: bytes */{total}\r\n"),
                                Vec::new(),
                                0usize,
                                Duration::ZERO,
                            )
                        } else {
                            let mut end = if st.tiny_range {
                                start
                            } else {
                                end.min(total.saturating_sub(1))
                            };
                            let mut delay = Duration::ZERO;
                            if range != Some((0, 0)) {
                                if let Some(cap) = st.capped_range_bytes {
                                    end = end.min(start + cap.saturating_sub(1));
                                    if let Some(d) = st.capped_delay_once.take() {
                                        delay = d;
                                    }
                                }
                            }
                            let body = if st.data.is_empty() {
                                Vec::new()
                            } else {
                                st.data[start..=end].to_vec()
                            };
                            let declared = body.len();
                            (
                                206,
                                format!(
                                    "Content-Range: bytes {start}-{end}/{total}\r\nETag: \"v1\"\r\n"
                                ),
                                body,
                                declared,
                                delay,
                            )
                        }
                    } else {
                        let body = st.data.clone();
                        let declared = body.len();
                        (
                            200,
                            "ETag: \"v1\"\r\n".to_string(),
                            body,
                            declared,
                            Duration::ZERO,
                        )
                    }
                };
                let reason = match status {
                    200 => "OK",
                    206 => "Partial Content",
                    404 => "Not Found",
                    416 => "Range Not Satisfiable",
                    429 => "Too Many Requests",
                    503 => "Service Unavailable",
                    _ => "Error",
                };
                if !delay.is_zero() {
                    tokio::time::sleep(delay).await;
                }
                let header = format!(
                    "HTTP/1.1 {status} {reason}\r\nContent-Length: {declared}\r\n{extra}Connection: close\r\n\r\n"
                );
                let _ = socket.write_all(header.as_bytes()).await;
                if !body.is_empty() {
                    let _ = socket.write_all(&body).await;
                }
                let _ = socket.flush().await;
                let _ = socket.shutdown().await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

#[tokio::test(flavor = "multi_thread")]
async fn retry_after_429_on_probe_waits_and_completes() {
    // Probe recebe 429 com Retry-After: 1 duas vezes: o motor espera
    // o tempo pedido (sem martelar), mostra a espera no snapshot e
    // conclui — em vez de falhar o download no primeiro 429.
    let data = pattern(300_000, 0);
    let state = retry_state(data.clone());
    state.lock().unwrap().head_failures =
        vec![(429, Some("1".to_string())), (429, Some("1".to_string()))];
    let url = start_retry_server(state.clone()).await;
    let dir = test_dir("retry-429-probe");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let started = std::time::Instant::now();
    let id = engine
        .add_download(spec(url, &out, 2, None), None)
        .unwrap();
    let mut saw_wait_message = false;
    let done = loop {
        let snap = engine.get_download(&id).unwrap();
        if snap
            .message
            .as_deref()
            .is_some_and(|m| m.starts_with("aguardando para tentar de novo"))
        {
            saw_wait_message = true;
        }
        if is_terminal(&snap) {
            break snap;
        }
        assert!(
            started.elapsed() < Duration::from_secs(30),
            "timeout no retry 429: {snap:?}"
        );
        tokio::time::sleep(Duration::from_millis(50)).await;
    };
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
    assert!(
        saw_wait_message,
        "snapshot deveria mostrar a espera do retry"
    );
    assert!(
        started.elapsed() >= Duration::from_millis(1900),
        "dois Retry-After de 1s têm que ser honrados: {:?}",
        started.elapsed()
    );
    let heads: Vec<std::time::Instant> = state
        .lock()
        .unwrap()
        .requests
        .iter()
        .filter(|(_, m)| m == "HEAD")
        .map(|(t, _)| *t)
        .collect();
    assert_eq!(heads.len(), 3, "2 falhas de probe + 1 sucesso");
    for pair in heads.windows(2) {
        assert!(
            pair[1].duration_since(pair[0]) >= Duration::from_millis(900),
            "probe repetido antes do Retry-After"
        );
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn retry_after_503_on_download_waits_and_completes() {
    // 503 com Retry-After no GET do segmento: espera e retoma o
    // mesmo segmento, sem falhar nem pedir de novo na hora.
    let data = pattern(600_000, 0);
    let state = retry_state(data.clone());
    state.lock().unwrap().get_failures = vec![(503, Some("1".to_string()))];
    let url = start_retry_server(state.clone()).await;
    let dir = test_dir("retry-503-download");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let started = std::time::Instant::now();
    let id = engine
        .add_download(spec(url, &out, 1, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
    assert!(
        started.elapsed() >= Duration::from_millis(900),
        "Retry-After do 503 tem que ser honrado: {:?}",
        started.elapsed()
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn shared_cooldown_429_without_retry_after_holds_other_workers() {
    // Multiworker: um worker recebe 429 SEM Retry-After; o backoff
    // calculado vira cooldown compartilhado e o OUTRO worker —
    // que recebeu uma faixa curta capada e precisaria pedir de
    // novo em ~150 ms — fica segurado até o cooldown zerar, em
    // vez de martelar o servidor que acabou de limitar.
    let data = pattern(600_000, 0);
    let state = retry_state(data.clone());
    {
        let mut st = state.lock().unwrap();
        st.get_failures = vec![(429, None)];
        st.capped_range_bytes = Some(100_000);
        st.capped_delay_once = Some(Duration::from_millis(150));
    }
    let url = start_retry_server(state.clone()).await;
    let dir = test_dir("retry-shared-cooldown");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(url, &out, 2, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
    // GETs de download (sem o probe 0-0): os dois primeiros são o
    // par inicial (429 + faixa capada atrasada); o terceiro só
    // pode vir depois do backoff do 429 (500-1000 ms). Sem
    // cooldown compartilhado, ele viria em ~150 ms.
    let gets: Vec<std::time::Instant> = state
        .lock()
        .unwrap()
        .requests
        .iter()
        .filter(|(_, m)| m.starts_with("GET") && !m.contains("Some((0, 0))"))
        .map(|(t, _)| *t)
        .collect();
    assert!(
        gets.len() >= 3,
        "esperava o par inicial + retomadas, veio {} GETs",
        gets.len()
    );
    assert!(
        gets[2].duration_since(gets[0]) >= Duration::from_millis(400),
        "terceiro GET furou o cooldown compartilhado do 429: {:?} após o primeiro",
        gets[2].duration_since(gets[0])
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn permanent_404_fails_fast_without_retry() {
    // 404 é permanente: falha na hora, sem loop de retry martelando.
    let state = retry_state(pattern(100_000, 0));
    state.lock().unwrap().permanent = Some(404);
    let url = start_retry_server(state.clone()).await;
    let dir = test_dir("retry-404-permanent");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let started = std::time::Instant::now();
    let id = engine
        .add_download(spec(url, &out, 1, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 20).await;
    assert_eq!(done.status, "FAILED");
    assert!(
        done.error.as_deref().unwrap_or("").contains("HTTP 404"),
        "erro: {:?}",
        done.error
    );
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "404 não pode entrar em backoff: {:?}",
        started.elapsed()
    );
    let requests = state.lock().unwrap().requests.len();
    assert!(
        requests <= 2,
        "404 gerou {requests} requisições (esperado HEAD+GET do probe)"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn progress_resets_consecutive_failures() {
    // 8 quedas seguidas, cada uma depois de 100 KiB retidos: o
    // progresso real zera as falhas consecutivas e o download
    // conclui — o teto de 5 só vale sem progresso.
    let data = pattern(2_000_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 8,
        drop_after: 100_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("retry-progress-reset");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(url, &out, 1, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
}

#[tokio::test(flavor = "multi_thread")]
async fn tiny_progress_hits_unproductive_cap() {
    // Servidor adversarial: cada Range responde 1 byte respeitado.
    // Sem teto anti-migalha isto seria loop (quase) infinito; com o
    // teto, falha honesto depois de ~120 respostas improdutivas.
    let data = pattern(50_000, 0);
    let state = retry_state(data);
    state.lock().unwrap().tiny_range = true;
    let url = start_retry_server(state.clone()).await;
    let dir = test_dir("retry-tiny-progress");
    let out = dir.join("file.bin");
    let engine =
        CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(url, &out, 1, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "FAILED", "migalha infinita não pode concluir nem travar");
    assert!(
        done.error
            .as_deref()
            .unwrap_or("")
            .contains("progresso mínimo"),
        "erro: {:?}",
        done.error
    );
    let gets = state
        .lock()
        .unwrap()
        .requests
        .iter()
        .filter(|(_, m)| m.starts_with("GET"))
        .count();
    // Limite inferior também: sem ele, falhar no 1º GET passaria no
    // teto superior e a asserção não provaria o orçamento de ~120.
    assert!(
        (100..=130).contains(&gets),
        "teto anti-migalha fora do esperado: {gets} GETs"
    );
}

/// Monta um download já completo em disco (grade done, arquivo
/// esparso de zeros) cuja retomada vai direto para o SHA-256 de
/// 1 GiB — janela larga o bastante para pausar/excluir no meio da
/// verificação de forma determinística.
async fn setup_verifying_download(
    name: &str,
) -> (Arc<CoreEngine>, String, PathBuf) {
    const TOTAL: i64 = 1024 * 1024 * 1024;
    let state = retry_state(Vec::new());
    state.lock().unwrap().declared_total = Some(TOTAL as usize);
    let url = start_retry_server(state).await;
    let dir = test_dir(name);
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let mut hasher = Sha256::new();
    let zeros = vec![0u8; 1024 * 1024];
    for _ in 0..1024 {
        hasher.update(&zeros);
    }
    let expected: String = hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    let mut download_spec = spec(url, &out, 2, Some(expected));
    // Agendado para daqui a 1 h: nasce parado para montarmos o
    // estado completo sem o worker correr na frente.
    download_spec.scheduled_at_ms = fluxdl_core::model::now_ms() + 3_600_000;
    let id = engine.add_download(download_spec, None).unwrap();
    {
        let file = std::fs::File::create(&out).unwrap();
        file.set_len(TOTAL as u64).unwrap();
    }
    {
        let conn = rusqlite::Connection::open(&db).unwrap();
        conn.execute(
            "UPDATE downloads SET status='PAUSED', total_bytes=?1, \
             downloaded_bytes=?1, supports_ranges=1, segments_total=4, \
             scheduled_at_ms=0, etag='\"v1\"' WHERE id=?2",
            rusqlite::params![TOTAL, id],
        )
        .unwrap();
        let chunk = TOTAL / 4;
        for idx in 0..4i64 {
            let start = idx * chunk;
            let end = if idx == 3 { TOTAL - 1 } else { start + chunk - 1 };
            conn.execute(
                "INSERT INTO chunks(download_id,idx,start_bytes,end_bytes,done_bytes) \
                 VALUES(?1,?2,?3,?4,?5)",
                rusqlite::params![id, idx, start, end, end - start + 1],
            )
            .unwrap();
        }
    }
    engine.resume_download(&id, None).unwrap();
    (engine, id, out)
}

async fn wait_verifying(engine: &Arc<CoreEngine>, id: &str) {
    let deadline = std::time::Instant::now() + Duration::from_secs(15);
    loop {
        let snap = engine.get_download(id).unwrap();
        if snap.status == "VERIFYING" {
            return;
        }
        assert!(
            snap.status != "COMPLETED" && snap.status != "FAILED",
            "SHA terminou antes de ser observado: {} erro={:?}",
            snap.status,
            snap.error
        );
        assert!(
            std::time::Instant::now() < deadline,
            "nunca entrou em VERIFYING: {}",
            snap.status
        );
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn pause_during_sha_stops_and_resume_completes() {
    // Pausar em VERIFYING para a conferência (não vira COMPLETED
    // tardio nem FAILED) e retomar conclui com o SHA conferido.
    let (engine, id, _out) = setup_verifying_download("sha-pause").await;
    wait_verifying(&engine, &id).await;
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 10).await;
    assert_eq!(paused.status, "PAUSED");
    // Dá tempo de um COMPLETED tardio aparecer, se existisse.
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!(
        engine.get_download(&id).unwrap().status,
        "PAUSED",
        "SHA cancelado não pode concluir por cima da pausa"
    );
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 40).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert!(done.actual_sha256.is_some());
}

#[tokio::test(flavor = "multi_thread")]
async fn delete_during_sha_returns_promptly() {
    // Excluir em VERIFYING: o ack do worker não espera hashear
    // 1 GiB inteiro — o cancelamento para a conferência no próximo
    // bloco e o delete retorna rápido, sem registro sobrando.
    let (engine, id, out) = setup_verifying_download("sha-delete").await;
    wait_verifying(&engine, &id).await;
    let started = std::time::Instant::now();
    engine.delete_download(&id, true).unwrap();
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "delete em VERIFYING demorou {:?}",
        started.elapsed()
    );
    assert!(engine.get_download(&id).is_none());
    assert!(!out.exists(), "arquivo deveria ter sido removido");
}

#[tokio::test(flavor = "multi_thread")]
async fn tail_split_helps_slow_last_segment() {
    // Ciclo 6: 96 MiB em 2 conexões = 16 segmentos de 6 MiB. O último
    // segmento pinga devagar (64 KiB a cada 50 ms ≈ 1,28 MiB/s); sem
    // divisão, só ele levaria 4,8 s. Com divisão, o worker ocioso pega
    // a metade final e o dono fecha ~3 MiB em ~2,3 s. No meio, pausa e
    // retoma: a grade dividida persistida tem de continuar íntegra.
    let total = 96 * 1024 * 1024usize;
    let data = Arc::new(pattern(total, 7));
    let slow_from = 90 * 1024 * 1024usize;
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_data = data.clone();
    let slow_started = Arc::new(Mutex::new(None::<std::time::Instant>));
    let server_slow_started = slow_started.clone();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let data = server_data.clone();
            let slow_started = server_slow_started.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(n) => n,
                    Err(_) => return,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                let (start, end, code) = if is_head {
                    (0, 0, "200 OK")
                } else if let Some((s, e)) = range {
                    (s, e.min(total - 1), "206 Partial Content")
                } else {
                    (0, total - 1, "200 OK")
                };
                let body_len = if is_head { total } else { end - start + 1 };
                let mut header = format!(
                    "HTTP/1.1 {code}\r\nContent-Length: {body_len}\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\nConnection: close\r\n"
                );
                if code.starts_with("206") {
                    header.push_str(&format!(
                        "Content-Range: bytes {start}-{end}/{total}\r\n"
                    ));
                }
                header.push_str("\r\n");
                if socket.write_all(header.as_bytes()).await.is_err() || is_head {
                    return;
                }
                let slow = start >= slow_from;
                if start == slow_from {
                    let mut slot = slow_started.lock().unwrap();
                    if slot.is_none() {
                        *slot = Some(std::time::Instant::now());
                    }
                }
                let mut off = start;
                while off <= end {
                    let piece = (64 * 1024).min(end - off + 1);
                    if socket.write_all(&data[off..off + piece]).await.is_err() {
                        return;
                    }
                    let _ = socket.flush().await;
                    off += piece;
                    if slow {
                        tokio::time::sleep(Duration::from_millis(50)).await;
                    }
                }
                let _ = socket.shutdown().await;
            });
        }
    });
    let dir = test_dir("tail-split");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let started = std::time::Instant::now();
    let id = engine
        .add_download(
            spec(format!("http://{addr}/file.bin"), &out, 2, None),
            None,
        )
        .unwrap();
    // Espera a divisão acontecer e pausa com a grade já dividida.
    let deadline = std::time::Instant::now() + Duration::from_secs(30);
    while engine.chunk_map(&id).len() <= 16 {
        assert!(
            std::time::Instant::now() < deadline,
            "cauda lenta não foi dividida"
        );
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    let paused_at = std::time::Instant::now();
    let grade_paused = engine.chunk_map(&id);
    assert!(grade_paused.len() > 16, "grade pausada perdeu a divisão");
    let mut expected = 0i64;
    let mut done_sum = 0i64;
    for c in &grade_paused {
        assert_eq!(c.start_bytes, expected, "grade pausada com buraco");
        assert!(c.done_bytes >= 0 && c.done_bytes <= c.end_bytes - c.start_bytes + 1);
        expected = c.end_bytes + 1;
        done_sum += c.done_bytes;
    }
    assert_eq!(expected, total as i64);
    // Persistência é throttled atrás de sync: grade e downloaded podem
    // estar em snapshots vizinhos, mas nenhum passa do total.
    assert!(done_sum <= total as i64);
    assert!(paused.downloaded_bytes <= total as i64);
    let resumed_at = std::time::Instant::now();
    engine.resume_download(&id, None).unwrap();
    let snap = wait_for(&engine, &id, is_terminal, 60).await;
    let completed_at = std::time::Instant::now();
    assert_eq!(snap.status, "COMPLETED", "erro: {:?}", snap.error);
    assert_eq!(snap.downloaded_bytes, total as i64);
    assert_file_eq(&out, &data);
    let grade = engine.chunk_map(&id);
    assert!(
        grade.len() > 16,
        "cauda lenta não foi dividida: {} segmentos",
        grade.len()
    );
    let mut expected = 0i64;
    for c in &grade {
        assert_eq!(c.start_bytes, expected, "grade com buraco/sobreposição");
        assert_eq!(c.done_bytes, c.end_bytes - c.start_bytes + 1);
        expected = c.end_bytes + 1;
    }
    assert_eq!(expected, total as i64);
    // Tempo ATIVO da fase lenta (pausa fora): sem divisão o último
    // segmento sozinho impõe 4,8 s; com divisão o esperado é ~2,5 s.
    // Teto de 3,6 s é ganho significativo com folga de ~1 s p/ CI.
    let slow_started = slow_started
        .lock()
        .unwrap()
        .expect("segmento lento nunca começou");
    let active_slow = (paused_at - slow_started) + (completed_at - resumed_at);
    assert!(
        active_slow < Duration::from_millis(3600),
        "fase lenta ativa demorou {active_slow:?} (sem divisão seria >= 4,8 s)"
    );
}

/// Servidor que entrega só 64 KiB (< teto de coalescência) e segura a
/// resposta aberta: o pedaço fica no buffer pendente do worker, sem
/// flush. `fatal_start` faz um segmento específico responder 404 com
/// atraso, depois que o outro já recebeu o pedaço pendente.
async fn start_partial_hold_server(
    total: usize,
    ranges: bool,
    fatal_start: Option<usize>,
    partial_sent: Arc<AtomicUsize>,
) -> String {
    let data = Arc::new(pattern(total, 9));
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            let data = data.clone();
            let partial_sent = partial_sent.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let n = match socket.read(&mut buf).await {
                    Ok(n) => n,
                    Err(_) => return,
                };
                let request = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = request.starts_with("head ");
                let range = parse_range(&request);
                if is_head {
                    let accept = if ranges { "Accept-Ranges: bytes\r\n" } else { "" };
                    let header = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {total}\r\n{accept}ETag: \"v1\"\r\nConnection: close\r\n\r\n"
                    );
                    let _ = socket.write_all(header.as_bytes()).await;
                    let _ = socket.shutdown().await;
                    return;
                }
                // Probe GET bytes=0-0 do modo single: responde headers e
                // 1 byte; quem segura é o GET do download, sem Range.
                if !ranges && range == Some((0, 0)) {
                    let header = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {total}\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n"
                    );
                    let _ = socket.write_all(header.as_bytes()).await;
                    let _ = socket.write_all(&data[..1]).await;
                    let _ = socket.shutdown().await;
                    return;
                }
                if let Some((start, _)) = range {
                    if fatal_start == Some(start) {
                        tokio::time::sleep(Duration::from_millis(800)).await;
                        let _ = socket
                            .write_all(
                                b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                            )
                            .await;
                        let _ = socket.shutdown().await;
                        return;
                    }
                }
                let (start, end, code, range_header) = match range {
                    Some((s, e)) if ranges => {
                        let end = e.min(total - 1);
                        (
                            s,
                            end,
                            "206 Partial Content",
                            format!("Content-Range: bytes {s}-{end}/{total}\r\n"),
                        )
                    }
                    _ => (0, total - 1, "200 OK", String::new()),
                };
                let body_len = end - start + 1;
                let header = format!(
                    "HTTP/1.1 {code}\r\nContent-Length: {body_len}\r\n{range_header}ETag: \"v1\"\r\nConnection: close\r\n\r\n"
                );
                if socket.write_all(header.as_bytes()).await.is_err() {
                    return;
                }
                let piece = (64 * 1024).min(body_len);
                if socket
                    .write_all(&data[start..start + piece])
                    .await
                    .is_err()
                {
                    return;
                }
                let _ = socket.flush().await;
                partial_sent.fetch_add(1, Ordering::Relaxed);
                // Segura a resposta: nenhum byte a mais, nenhum EOF.
                tokio::time::sleep(Duration::from_secs(30)).await;
            });
        }
    });
    format!("http://{addr}/file.bin")
}

async fn wait_partial_sent(partial_sent: &Arc<AtomicUsize>, want: usize) {
    let deadline = std::time::Instant::now() + Duration::from_secs(15);
    while partial_sent.load(Ordering::Relaxed) < want {
        assert!(
            std::time::Instant::now() < deadline,
            "servidor não entregou o pedaço pendente"
        );
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
    // Tempo do cliente consumir o pedaço para o buffer pendente.
    tokio::time::sleep(Duration::from_millis(400)).await;
}

#[tokio::test(flavor = "multi_thread")]
async fn cancel_discards_pending_buffer_segmented_and_single() {
    // Segmentado: 2 workers com 64 KiB pendentes cada; pausar não pode
    // contar/flushar nenhum deles.
    let partial_sent = Arc::new(AtomicUsize::new(0));
    let url = start_partial_hold_server(8 * 1024 * 1024, true, None, partial_sent.clone()).await;
    let dir = test_dir("pending-cancel-segmented");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    wait_partial_sent(&partial_sent, 2).await;
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    assert_eq!(
        paused.downloaded_bytes, 0,
        "buffer pendente segmentado foi contado no cancel"
    );
    assert!(
        engine.chunk_map(&id).iter().all(|c| c.done_bytes == 0),
        "grade segmentada contou buffer descartado"
    );
    engine.shutdown();

    // Single: mesmo pedaço pendente, mesma regra no flush final.
    let partial_sent = Arc::new(AtomicUsize::new(0));
    let url = start_partial_hold_server(2 * 1024 * 1024, false, None, partial_sent.clone()).await;
    let dir = test_dir("pending-cancel-single");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 1, None), None).unwrap();
    wait_partial_sent(&partial_sent, 1).await;
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    assert!(!paused.supports_ranges, "deveria ter caído no single");
    assert_eq!(
        paused.downloaded_bytes, 0,
        "buffer pendente single foi contado no cancel"
    );
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn fatal_discards_pending_buffer_segmented() {
    // Segmento 0 recebe 64 KiB e fica pendente; segmento 1 (512 KiB)
    // responde 404 atrasado. O fatal_stop tem de descartar o buffer do
    // outro worker: FAILED com zero byte contado.
    let partial_sent = Arc::new(AtomicUsize::new(0));
    let url = start_partial_hold_server(
        8 * 1024 * 1024,
        true,
        Some(512 * 1024),
        partial_sent.clone(),
    )
    .await;
    let dir = test_dir("pending-fatal-segmented");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine.add_download(spec(url, &out, 2, None), None).unwrap();
    wait_partial_sent(&partial_sent, 1).await;
    let snap = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(snap.status, "FAILED", "erro: {:?}", snap.error);
    assert_eq!(
        snap.downloaded_bytes, 0,
        "buffer pendente foi contado após fatal de outro worker"
    );
    assert!(
        engine.chunk_map(&id).iter().all(|c| c.done_bytes == 0),
        "grade contou buffer descartado no fatal"
    );
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn shared_client_does_not_leak_cookie_or_headers_between_downloads() {
    // Mesmo engine = mesmo cliente compartilhado (proxy None). O 1º
    // download manda Authorization/Cookie/custom e recebe Set-Cookie
    // no redirect; o 2º, sem headers, não pode herdar nada disso —
    // nem pelo cookie_store do cliente nem por header grudado.
    let data = pattern(600_000, 0);
    let seen = Arc::new(Mutex::new(Vec::new()));
    let base = start_behavior_server(
        TestServerConfig {
            data: data.clone(),
            head_ranges: true,
            range_mode: RangeMode::Honor,
            redirect_to: Some("/file".to_string()),
            redirect_on_path: Some("/start".to_string()),
            redirect_set_cookie: Some("hop=1; Path=/".to_string()),
            require_cookie: None,
        },
        seen.clone(),
    )
    .await;
    let dir = test_dir("shared-client-isolation");
    let out1 = dir.join("file1.bin");
    let out2 = dir.join("file2.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let mut first = spec(format!("{base}/start"), &out1, 2, None);
    first
        .headers
        .insert("Authorization".into(), "Bearer segredo".into());
    first.headers.insert("Cookie".into(), "orig=abc".into());
    first
        .headers
        .insert("X-Custom-Header".into(), "valor".into());
    let id1 = engine.add_download(first, None).unwrap();
    let snap1 = wait_for(&engine, &id1, is_terminal, 30).await;
    assert_eq!(snap1.status, "COMPLETED", "erro: {:?}", snap1.error);
    let seen_after_first = seen.lock().unwrap().len();
    assert!(seen_after_first > 0);
    assert!(
        seen.lock().unwrap()[..seen_after_first]
            .iter()
            .any(|r| r.headers.get("authorization").is_some()),
        "setup: Authorization do 1º download não chegou ao servidor"
    );

    let id2 = engine
        .add_download(spec(format!("{base}/file"), &out2, 2, None), None)
        .unwrap();
    let snap2 = wait_for(&engine, &id2, is_terminal, 30).await;
    assert_eq!(snap2.status, "COMPLETED", "erro: {:?}", snap2.error);
    assert_file_eq(&out2, &data);
    let reqs = seen.lock().unwrap().clone();
    let second = &reqs[seen_after_first..];
    assert!(!second.is_empty(), "2º download não fez requisição");
    for r in second {
        for leaked in ["authorization", "x-custom-header", "cookie"] {
            assert!(
                r.headers.get(leaked).is_none(),
                "{leaked} vazou do 1º download para o 2º em {} {}: {:?}",
                r.method,
                r.path,
                r.headers.get(leaked)
            );
        }
    }
    engine.shutdown();
}

// ---------- C3: probe não confia no HEAD ----------

/// Servidor síncrono com modos por caminho para o probe: HEAD mentiroso,
/// HEAD 405, 206 malformado, GET recusado com HEAD ok, recurso sumido.
fn start_probe_mode_server() -> String {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            std::thread::spawn(move || {
                let mut buf = [0u8; 8192];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let mut parts = req.split_whitespace();
                let method = parts.next().unwrap_or("").to_string();
                let path = parts.next().unwrap_or("/").to_string();
                let is_range_get = method == "GET"
                    && req.to_lowercase().contains("range: bytes=0-0");
                let (code, headers, body): (&str, String, Vec<u8>) = match (path.as_str(), method.as_str()) {
                    ("/lying-head", "HEAD") => (
                        "200 OK",
                        "Content-Length: 999999\r\nAccept-Ranges: bytes\r\nETag: \"head\"\r\nContent-Type: video/mp4\r\n".into(),
                        Vec::new(),
                    ),
                    ("/lying-head", "GET") if is_range_get => (
                        "206 Partial Content",
                        "Content-Length: 1\r\nContent-Range: bytes 0-0/5000\r\nETag: \"get\"\r\nContent-Type: video/mp4\r\n".into(),
                        vec![7],
                    ),
                    ("/lying-ranges", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\nContent-Type: video/mp4\r\n".into(),
                        Vec::new(),
                    ),
                    ("/lying-ranges", "GET") => (
                        "200 OK",
                        "Content-Length: 15\r\nContent-Type: text/html\r\n".into(),
                        b"<html>oi</html>".to_vec(),
                    ),
                    ("/head-405", "HEAD") => ("405 Method Not Allowed", "Content-Length: 0\r\n".into(), Vec::new()),
                    ("/head-405", "GET") if is_range_get => (
                        "206 Partial Content",
                        "Content-Length: 1\r\nContent-Range: bytes 0-0/777\r\n".into(),
                        vec![1],
                    ),
                    ("/bad-206", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/bad-206", "GET") => (
                        "206 Partial Content",
                        "Content-Length: 1\r\nContent-Range: bytes 5-5/5000\r\n".into(),
                        vec![1],
                    ),
                    ("/get-403", "HEAD") => (
                        "200 OK",
                        "Content-Length: 4321\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/get-403", "GET") => ("403 Forbidden", "Content-Length: 0\r\n".into(), Vec::new()),
                    ("/divergent", "HEAD") => (
                        "302 Found",
                        "Content-Length: 0\r\nLocation: /hint-target\r\n".into(),
                        Vec::new(),
                    ),
                    ("/hint-target", "HEAD") => (
                        "200 OK",
                        "Content-Length: 1111\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/divergent", "GET") => (
                        "302 Found",
                        "Content-Length: 0\r\nLocation: /get-target\r\n".into(),
                        Vec::new(),
                    ),
                    ("/get-target", "GET") => (
                        "403 Forbidden",
                        "Content-Length: 0\r\n".into(),
                        Vec::new(),
                    ),
                    ("/gone", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/gone", "GET") => ("404 Not Found", "Content-Length: 0\r\n".into(), Vec::new()),
                    ("/empty-416", "HEAD") => (
                        "200 OK",
                        "Content-Length: 0\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/empty-416", "GET") => (
                        "416 Range Not Satisfiable",
                        "Content-Length: 0\r\nContent-Range: bytes */0\r\n".into(),
                        Vec::new(),
                    ),
                    ("/bad-416", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/bad-416", "GET") => (
                        "416 Range Not Satisfiable",
                        "Content-Length: 0\r\nContent-Range: bytes */abc\r\n".into(),
                        Vec::new(),
                    ),
                    ("/missing-416", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/missing-416", "GET") => (
                        "416 Range Not Satisfiable",
                        "Content-Length: 0\r\n".into(),
                        Vec::new(),
                    ),
                    ("/total-416", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\nAccept-Ranges: bytes\r\n".into(),
                        Vec::new(),
                    ),
                    ("/total-416", "GET") => (
                        "416 Range Not Satisfiable",
                        "Content-Length: 0\r\nContent-Range: bytes */5000\r\n".into(),
                        Vec::new(),
                    ),
                    ("/huge", "HEAD") => (
                        "200 OK",
                        "Content-Length: 5000\r\n".into(),
                        Vec::new(),
                    ),
                    ("/huge", "GET") => (
                        "200 OK",
                        "Content-Length: 9223372036854775808\r\n".into(),
                        Vec::new(),
                    ),
                    _ => ("404 Not Found", "Content-Length: 0\r\n".into(), Vec::new()),
                };
                // Content-Length do corpo HTML é o real; nos outros já
                // veio declarado no header do modo.
                let head = format!("HTTP/1.1 {code}\r\n{headers}Connection: close\r\n\r\n");
                let _ = stream.write_all(head.as_bytes());
                if method != "HEAD" {
                    let _ = stream.write_all(&body);
                }
            });
        }
    });
    format!("http://127.0.0.1:{}", addr.port())
}

#[test]
fn probe_does_not_trust_lying_head() {
    let base = start_probe_mode_server();
    let dir = test_dir("probe-lying");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();

    // HEAD promete 999999 + ETag própria; GET Range prova 5000.
    let p = engine
        .probe_spec(&spec(format!("{base}/lying-head"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 5000, "total do HEAD mentiroso venceu");
    assert!(p.supports_ranges);
    assert_eq!(p.etag.as_deref(), Some("\"get\""));

    // HEAD promete ranges/vídeo; GET devolve HTML 200 sem ranges.
    let p = engine
        .probe_spec(&spec(format!("{base}/lying-ranges"), &out, 2, None))
        .unwrap();
    assert!(!p.supports_ranges, "ranges do HEAD sem prova no GET");
    assert_eq!(p.total_bytes, 15, "total é o do GET, não o do HEAD");
    assert_eq!(p.content_type.as_deref(), Some("text/html"));

    // HEAD 405: GET Range decide sozinho.
    let p = engine
        .probe_spec(&spec(format!("{base}/head-405"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 777);
    assert!(p.supports_ranges);

    // 206 com faixa errada: nunca segmenta no escuro.
    let p = engine
        .probe_spec(&spec(format!("{base}/bad-206"), &out, 2, None))
        .unwrap();
    assert!(!p.supports_ranges);
    assert_eq!(p.total_bytes, -1);

    // GET recusado (403) com HEAD ok: fallback single sem ranges.
    let p = engine
        .probe_spec(&spec(format!("{base}/get-403"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 4321);
    assert!(!p.supports_ranges);

    // Outcome público expõe confirmed/motivo: fallback NÃO confirmado
    // (a UI mostra "tamanho não confirmado", não a dica como fato) e
    // probe provado confirmado sem motivo.
    let outcome = engine.probe_spec_outcome_with_provider(
        &spec(format!("{base}/get-403"), &out, 2, None),
        None,
    );
    assert!(!outcome.confirmed, "fallback marcado como confirmado");
    assert!(
        outcome
            .unconfirmed_reason
            .as_deref()
            .is_some_and(|r| r.contains("403")),
        "motivo do fallback ausente: {:?}",
        outcome.unconfirmed_reason
    );
    assert_eq!(outcome.probe.unwrap().total_bytes, 4321);
    let outcome = engine.probe_spec_outcome_with_provider(
        &spec(format!("{base}/lying-head"), &out, 2, None),
        None,
    );
    assert!(outcome.confirmed, "probe provado sem flag de confirmado");
    assert!(outcome.unconfirmed_reason.is_none());

    // Fallback com destino divergente: HEAD pousou em /hint-target,
    // GET em /get-target (403). A dica descreve outro recurso — erro
    // classificado, nunca o tamanho velho do HEAD.
    let err = engine.probe_spec(&spec(format!("{base}/divergent"), &out, 2, None));
    assert!(
        err.is_err(),
        "dica de destino divergente ressuscitou no fallback: {err:?}"
    );
    let outcome = engine.probe_spec_outcome_with_provider(
        &spec(format!("{base}/divergent"), &out, 2, None),
        None,
    );
    assert!(outcome.probe.is_none() && !outcome.confirmed);
    assert!(outcome.final_url.ends_with("/get-target"), "{}", outcome.final_url);

    // Recurso sumiu no GET: HEAD velho não ressuscita.
    let err = engine.probe_spec(&spec(format!("{base}/gone"), &out, 2, None));
    assert!(err.is_err(), "404 no GET deveria vencer HEAD 200: {err:?}");

    // 416: só bytes */0 prova vazio; malformado/ausente é desconhecido
    // sem ranges (nunca 0, que truncaria na retomada); */N declara o
    // total sem provar ranges.
    let p = engine
        .probe_spec(&spec(format!("{base}/empty-416"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 0);
    assert!(p.supports_ranges);
    for path in ["/bad-416", "/missing-416"] {
        let p = engine
            .probe_spec(&spec(format!("{base}{path}"), &out, 2, None))
            .unwrap();
        assert_eq!(p.total_bytes, -1, "{path} malformado virou vazio");
        assert!(!p.supports_ranges, "{path}");
    }
    let p = engine
        .probe_spec(&spec(format!("{base}/total-416"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 5000);
    assert!(!p.supports_ranges);

    // Content-Length u64 gigante não dá wrap para negativo: -1.
    let p = engine
        .probe_spec(&spec(format!("{base}/huge"), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, -1, "overflow vazou: {}", p.total_bytes);
    engine.shutdown();
}

/// Decisão declarada do probe (link de uso único): exatamente duas
/// requisições, HEAD depois GET Range 0-0 — nem mais, nem menos.
#[test]
fn probe_makes_exactly_head_then_range_get() {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let seen = Arc::new(Mutex::new(Vec::<String>::new()));
    let seen_srv = seen.clone();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            let seen = seen_srv.clone();
            std::thread::spawn(move || {
                let mut buf = [0u8; 8192];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let method = req.split_whitespace().next().unwrap_or("").to_string();
                let is_range = req.to_lowercase().contains("range: bytes=0-0");
                seen.lock()
                    .unwrap()
                    .push(if is_range { format!("{method} range") } else { method.clone() });
                let (code, headers, body): (&str, &str, &[u8]) = if method == "HEAD" {
                    ("200 OK", "Content-Length: 100\r\nAccept-Ranges: bytes\r\n", b"")
                } else {
                    (
                        "206 Partial Content",
                        "Content-Length: 1\r\nContent-Range: bytes 0-0/100\r\n",
                        b"x",
                    )
                };
                let head = format!("HTTP/1.1 {code}\r\n{headers}Connection: close\r\n\r\n");
                let _ = stream.write_all(head.as_bytes());
                if method != "HEAD" {
                    let _ = stream.write_all(body);
                }
            });
        }
    });
    let dir = test_dir("probe-count");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let p = engine
        .probe_spec(&spec(format!("http://127.0.0.1:{}/file", addr.port()), &out, 2, None))
        .unwrap();
    assert_eq!(p.total_bytes, 100);
    assert_eq!(
        *seen.lock().unwrap(),
        vec!["HEAD".to_string(), "GET range".to_string()],
        "probe deve ser HEAD + GET Range, sem terceira requisição"
    );
    engine.shutdown();
}

/// Servidor com modo mutável para retomada: 0 normal (Range ok),
/// 1 derruba o GET Range de confirmação (fecha sem responder) com
/// HEAD ok, 2 recusa o GET Range com 403 e HEAD ok.
fn start_resume_mode_server(data: Vec<u8>, mode: Arc<AtomicUsize>) -> String {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            let mut stream = match stream {
                Ok(s) => s,
                Err(_) => continue,
            };
            let data = data.clone();
            let mode = mode.clone();
            std::thread::spawn(move || {
                let mut buf = [0u8; 8192];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let is_head = req.starts_with("head ");
                let range = parse_range(&req);
                let total = data.len();
                let m = mode.load(Ordering::Relaxed);
                if !is_head && range == Some((0, 0)) && m == 1 {
                    // Queda de rede só no GET de confirmação.
                    return;
                }
                if !is_head && range == Some((0, 0)) && m == 2 {
                    let _ = stream.write_all(
                        b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                    );
                    return;
                }
                let (code, extra, body): (&str, String, Vec<u8>) = if is_head {
                    (
                        "200 OK",
                        format!("Content-Length: {total}\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\n"),
                        Vec::new(),
                    )
                } else if let Some((start, end)) = range {
                    let end = end.min(total - 1);
                    (
                        "206 Partial Content",
                        format!(
                            "Content-Length: {}\r\nContent-Range: bytes {start}-{end}/{total}\r\nETag: \"v1\"\r\n",
                            end - start + 1
                        ),
                        data[start..=end].to_vec(),
                    )
                } else {
                    (
                        "200 OK",
                        format!("Content-Length: {total}\r\nETag: \"v1\"\r\n"),
                        data.clone(),
                    )
                };
                let head = format!("HTTP/1.1 {code}\r\n{extra}Connection: close\r\n\r\n");
                let _ = stream.write_all(head.as_bytes());
                if !is_head {
                    let _ = stream.write_all(&body);
                }
            });
        }
    });
    format!("http://127.0.0.1:{}/file.bin", addr.port())
}

#[tokio::test(flavor = "multi_thread")]
async fn resume_probe_drop_preserves_progress_and_grid() {
    let data = pattern(2_000_000, 0);
    let mode = Arc::new(AtomicUsize::new(0));
    let url = start_resume_mode_server(data.clone(), mode.clone());
    let dir = test_dir("resume-drop");
    let out = dir.join("file.bin");
    let engine = CoreEngine::new(dir.join("fluxdl.db").to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec_speed(url, &out, 2, None, 1_000_000), None)
        .unwrap();
    let _ = wait_for(
        &engine,
        &id,
        |s| s.status == "DOWNLOADING" && s.downloaded_bytes > 100_000,
        15,
    )
    .await;
    engine.pause_download(&id).unwrap();
    let paused = wait_for(&engine, &id, |s| s.status == "PAUSED", 15).await;
    assert!(paused.downloaded_bytes > 0);
    assert!(paused.segments_total > 0, "grade deveria existir");
    let file_len_before = std::fs::metadata(&out).unwrap().len();
    assert!(file_len_before > 0);

    // GET Range de confirmação cai na rede, HEAD continua ok: o probe
    // NÃO pode virar fallback single apagando progresso/grade — é
    // retry e, estourando o orçamento, falha preservando tudo.
    mode.store(1, Ordering::Relaxed);
    engine.resume_download(&id, None).unwrap();
    let failed = wait_for(&engine, &id, is_terminal, 60).await;
    assert_eq!(failed.status, "FAILED", "erro: {:?}", failed.error);
    assert!(
        failed.downloaded_bytes >= paused.downloaded_bytes,
        "progresso apagado: {} -> {}",
        paused.downloaded_bytes,
        failed.downloaded_bytes
    );
    assert_eq!(failed.segments_total, paused.segments_total, "grade apagada");
    assert_eq!(
        std::fs::metadata(&out).unwrap().len(),
        file_len_before,
        "arquivo truncado pelo fallback"
    );

    // Servidor volta: retomada completa a partir do progresso preservado.
    mode.store(0, Ordering::Relaxed);
    engine.resume_download(&id, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);
    assert_file_eq(&out, &data);
    engine.shutdown();
}


#[tokio::test(flavor = "multi_thread")]
async fn tick_cursor_survives_cap_between_ticks() {
    // Cabeça de 512 itens elegíveis que sempre falham ao abrir o
    // destino (pasta apagada após reinício): o teto de examinados por
    // tick NÃO pode reiniciar o cursor, senão o item bom atrás deles
    // nunca é examinado. Tick 1 bate no teto, tick 2 continua do
    // cursor e completa o bom.
    let data = pattern(50_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("tick-cursor-cap");
    let db_path = dir.join("fluxdl.db");
    let bad_dir = dir.join("sumiu");
    std::fs::create_dir_all(&bad_dir).unwrap();
    let scheduled = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
        + 1_500;
    let out = dir.join("eligible.bin");
    let good_id;
    {
        let engine = CoreEngine::new(db_path.to_str().unwrap(), None).unwrap();
        for i in 0..512 {
            let mut s = spec(
                url.clone(),
                &bad_dir.join(format!("bad-{i}.bin")),
                1,
                None,
            );
            s.priority = 1;
            s.scheduled_at_ms = scheduled;
            engine.add_download(s, None).unwrap();
        }
        let mut s = spec(url, &out, 1, None);
        s.priority = -1;
        s.scheduled_at_ms = scheduled;
        good_id = engine.add_download(s, None).unwrap();
        engine.shutdown();
    }
    // Destino dos 512 some: elegíveis no SQL (output_path presente),
    // mas claim+abertura sempre falham e voltam para a fila.
    std::fs::remove_dir_all(&bad_dir).unwrap();
    tokio::time::sleep(Duration::from_millis(1_700)).await;
    let engine = CoreEngine::new(db_path.to_str().unwrap(), None).unwrap();
    engine.set_limits(1, 0, None);
    let done = wait_for(&engine, &good_id, is_terminal, 30).await;
    assert_eq!(
        done.status, "COMPLETED",
        "cursor reiniciou no teto e escondeu o resto: {:?}",
        done.error
    );
    assert_file_eq(&out, &data);
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn tick_pages_past_more_blocked_than_window() {
    // >slots*4 itens bloqueados (sem destino após reinício) na frente
    // da fila não escondem o item elegível atrás deles (B5).
    let data = pattern(200_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("tick-blocked");
    let db_path = dir.join("fluxdl.db");
    let scheduled = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
        + 1_500;
    {
        let engine = CoreEngine::new(db_path.to_str().unwrap(), None).unwrap();
        // 6 bloqueados futuros, prioridade alta, destino só via fd
        // (output_path None): após reinício o fd some e eles ficam
        // sem destino possível na frente da fila.
        for i in 0..6 {
            let f = std::fs::File::create(dir.join(format!("blocked-{i}.bin"))).unwrap();
            use std::os::unix::io::IntoRawFd;
            let mut s = spec(url.clone(), &dir.join("unused.bin"), 1, None);
            s.output_path = None;
            s.priority = 1;
            s.scheduled_at_ms = scheduled;
            engine.add_download(s, Some(f.into_raw_fd())).unwrap();
        }
        engine.shutdown();
    }
    // Vencem os agendados já sem destino.
    tokio::time::sleep(Duration::from_millis(1_700)).await;
    let engine = CoreEngine::new(db_path.to_str().unwrap(), None).unwrap();
    engine.set_limits(1, 0, None);
    let out = dir.join("eligible.bin");
    let mut s = spec(url, &out, 1, None);
    s.priority = -1;
    let id = engine.add_download(s, None).unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(
        done.status, "COMPLETED",
        "elegível escondido atrás dos bloqueados: {:?}",
        done.error
    );
    assert_file_eq(&out, &data);
    engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
async fn completed_resume_and_update_url_never_redownload() {
    // Rodada 2 da varredura: resume em lote / atualizar link em item
    // COMPLETED reenfileirava e baixava por cima do arquivo pronto.
    // Resume vira no-op; update_url é erro honesto; status e arquivo
    // ficam intactos.
    let data = pattern(200_000, 0);
    let state = Arc::new(Mutex::new(ServerState {
        data: data.clone(),
        etag: "\"v1\"".to_string(),
        no_range: false,
        remaining_drops: 0,
        drop_after: 50_000,
    }));
    let url = start_server(state).await;
    let dir = test_dir("completed-guard");
    let out = dir.join("file.bin");
    let db = dir.join("fluxdl.db");
    let engine = CoreEngine::new(db.to_str().unwrap(), None).unwrap();
    let id = engine
        .add_download(spec(url.clone(), &out, 2, None), None)
        .unwrap();
    let done = wait_for(&engine, &id, is_terminal, 30).await;
    assert_eq!(done.status, "COMPLETED", "erro: {:?}", done.error);

    engine.resume_download(&id, None).unwrap();
    assert!(
        engine.update_url(&id, &url, None, false).is_err(),
        "update_url em COMPLETED tinha que recusar"
    );
    // Dá tempo de um tick indevido claimar, se a guarda falhar.
    tokio::time::sleep(Duration::from_millis(500)).await;
    let after = engine.get_download(&id).unwrap();
    assert_eq!(after.status, "COMPLETED", "concluído foi reenfileirado");
    assert_file_eq(&out, &data);
    engine.shutdown();
}
