//! Testes do motor com servidor HTTP local: conclusão segmentada, pausa e
//! retomada, servidor sem Range, ETag alterado, queda de conexão e SHA-256.

use fluxdl_core::engine::CoreEngine;
use fluxdl_core::model::DownloadSpec;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::PathBuf;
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

fn spec(url: String, out_path: &PathBuf, connections: i32, expected_sha: Option<String>) -> DownloadSpec {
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
    assert!(err.contains("SHA-256"), "erro inesperado: {err}");
}
