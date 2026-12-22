//! Persistência em SQLite: downloads, segmentos e log de eventos.
//! O Rust é a única fonte da verdade — a interface só exibe fotografias.

use rusqlite::{params, Connection, OptionalExtension, Row};
use std::path::Path;
use std::sync::Mutex;

use crate::model::{now_ms, ChunkInfo, DownloadSnapshot};

pub struct Db {
    conn: Mutex<Connection>,
}

#[derive(Clone, Debug)]
pub struct DownloadRow {
    pub id: String,
    pub url: String,
    pub file_name: String,
    pub output_uri: Option<String>,
    pub output_path: Option<String>,
    pub status: String,
    pub total_bytes: i64,
    pub downloaded_bytes: i64,
    pub supports_ranges: bool,
    pub etag: Option<String>,
    pub last_modified: Option<String>,
    pub connections: i32,
    pub priority: i32,
    pub per_item_speed_bps: i64,
    pub expected_sha256: Option<String>,
    pub actual_sha256: Option<String>,
    pub headers_json: String,
    /// Jar de cookies (host -> pares nome/valor) coletado no probe/redirects.
    pub jar_json: String,
    pub proxy: Option<String>,
    pub error: Option<String>,
    pub message: Option<String>,
    pub scheduled_at_ms: i64,
    pub created_at_ms: i64,
    pub segments_total: i32,
}

fn row_map(r: &Row) -> rusqlite::Result<DownloadRow> {
    Ok(DownloadRow {
        id: r.get("id")?,
        url: r.get("url")?,
        file_name: r.get("file_name")?,
        output_uri: r.get("output_uri")?,
        output_path: r.get("output_path")?,
        status: r.get("status")?,
        total_bytes: r.get("total_bytes")?,
        downloaded_bytes: r.get("downloaded_bytes")?,
        supports_ranges: r.get::<_, i64>("supports_ranges")? != 0,
        etag: r.get("etag")?,
        last_modified: r.get("last_modified")?,
        connections: r.get("connections")?,
        priority: r.get("priority")?,
        per_item_speed_bps: r.get("per_item_speed_bps")?,
        expected_sha256: r.get("expected_sha256")?,
        actual_sha256: r.get("actual_sha256")?,
        headers_json: r.get("headers_json")?,
        jar_json: r.get("jar_json")?,
        proxy: r.get("proxy")?,
        error: r.get("error")?,
        message: r.get("message")?,
        scheduled_at_ms: r.get("scheduled_at_ms")?,
        created_at_ms: r.get("created_at_ms")?,
        segments_total: r.get("segments_total")?,
    })
}

const COLS: &str = "id,url,file_name,output_uri,output_path,status,total_bytes,downloaded_bytes,\
supports_ranges,etag,last_modified,connections,priority,per_item_speed_bps,expected_sha256,\
actual_sha256,headers_json,proxy,error,message,scheduled_at_ms,created_at_ms,segments_total,\
jar_json";

impl Db {
    pub fn open(path: &Path) -> Result<Self, String> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(path).map_err(|e| format!("SQLite: {e}"))?;
        // synchronous=NORMAL de propósito (A5): a durabilidade do progresso
        // vem da ORDEM sync_data(arquivo) -> UPDATE(done), não do fsync do
        // WAL. Com NORMAL, uma queda de energia pode perder o último UPDATE
        // — direção segura (retomada rebaixa e baixa de novo o que o DB não
        // provar). FULL fsyncaria o WAL a cada flush de progresso sem ganho
        // de integridade: o perigo era o DB dizer done de bytes fora do
        // disco, e isso a ordem acima + validação na retomada eliminam.
        conn.execute_batch(
            "PRAGMA journal_mode=WAL;
             PRAGMA synchronous=NORMAL;
             CREATE TABLE IF NOT EXISTS downloads(
               id TEXT PRIMARY KEY, url TEXT NOT NULL, file_name TEXT NOT NULL,
               output_uri TEXT, output_path TEXT, status TEXT NOT NULL,
               total_bytes INTEGER NOT NULL DEFAULT -1,
               downloaded_bytes INTEGER NOT NULL DEFAULT 0,
               supports_ranges INTEGER NOT NULL DEFAULT 0,
               etag TEXT, last_modified TEXT,
               connections INTEGER NOT NULL DEFAULT 4,
               priority INTEGER NOT NULL DEFAULT 0,
               per_item_speed_bps INTEGER NOT NULL DEFAULT 0,
               expected_sha256 TEXT, actual_sha256 TEXT,
               headers_json TEXT NOT NULL DEFAULT '{}', jar_json TEXT NOT NULL DEFAULT '{}',
               proxy TEXT,
               error TEXT, message TEXT,
               scheduled_at_ms INTEGER NOT NULL DEFAULT 0,
               created_at_ms INTEGER NOT NULL,
               segments_total INTEGER NOT NULL DEFAULT 0);
             CREATE TABLE IF NOT EXISTS chunks(
               download_id TEXT NOT NULL, idx INTEGER NOT NULL,
               start_bytes INTEGER NOT NULL, end_bytes INTEGER NOT NULL,
               done_bytes INTEGER NOT NULL DEFAULT 0,
               PRIMARY KEY(download_id, idx));
             CREATE TABLE IF NOT EXISTS logs(
               id INTEGER PRIMARY KEY AUTOINCREMENT,
               download_id TEXT NOT NULL, ts INTEGER NOT NULL, message TEXT NOT NULL);",
        )
        .map_err(|e| format!("SQLite schema: {e}"))?;
        // Migração tolerante para bancos criados antes da coluna jar_json.
        let _ = conn.execute(
            "ALTER TABLE downloads ADD COLUMN jar_json TEXT NOT NULL DEFAULT '{}'",
            [],
        );
        Ok(Db {
            conn: Mutex::new(conn),
        })
    }

    pub fn insert_download(&self, row: &DownloadRow) -> Result<(), String> {
        let c = self.conn.lock().unwrap();
        c.execute(
            &format!("INSERT INTO downloads({COLS}) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24)"),
            params![
                row.id, row.url, row.file_name, row.output_uri, row.output_path, row.status,
                row.total_bytes, row.downloaded_bytes, row.supports_ranges as i64, row.etag,
                row.last_modified, row.connections, row.priority, row.per_item_speed_bps,
                row.expected_sha256, row.actual_sha256, row.headers_json, row.proxy, row.error,
                row.message, row.scheduled_at_ms, row.created_at_ms, row.segments_total,
                row.jar_json
            ],
        )
        .map_err(|e| format!("SQLite insert: {e}"))?;
        Ok(())
    }

    pub fn get(&self, id: &str) -> Result<Option<DownloadRow>, String> {
        let c = self.conn.lock().unwrap();
        c.query_row(
            &format!("SELECT {COLS} FROM downloads WHERE id=?1"),
            params![id],
            row_map,
        )
        .optional()
        .map_err(|e| format!("SQLite get: {e}"))
    }

    pub fn list(&self) -> Result<Vec<DownloadRow>, String> {
        let c = self.conn.lock().unwrap();
        let mut stmt = c
            .prepare(&format!(
                "SELECT {COLS} FROM downloads ORDER BY priority DESC, created_at_ms DESC"
            ))
            .map_err(|e| format!("SQLite list: {e}"))?;
        let rows = stmt
            .query_map([], row_map)
            .map_err(|e| format!("SQLite list: {e}"))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    /// Próximos itens elegíveis para ocupar um slot do limite de simultâneos:
    /// fila (QUEUED) e agendados já vencidos, maior prioridade primeiro.
    pub fn next_runnable(&self, limit: i32) -> Result<Vec<DownloadRow>, String> {
        let c = self.conn.lock().unwrap();
        let now = now_ms();
        let mut stmt = c
            .prepare(&format!(
                "SELECT {COLS} FROM downloads \
                 WHERE status='QUEUED' OR (status='SCHEDULED' AND scheduled_at_ms<=?1) \
                 ORDER BY priority DESC, created_at_ms ASC LIMIT ?2"
            ))
            .map_err(|e| format!("SQLite next: {e}"))?;
        let rows = stmt
            .query_map(params![now, limit], row_map)
            .map_err(|e| format!("SQLite next: {e}"))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    /// Claim atômico para o agendador: QUEUED (ou SCHEDULED vencido) vira
    /// DOWNLOADING num único UPDATE condicional. Retorna true só se
    /// exatamente 1 linha mudou — se pause/cancel/delete venceu a corrida
    /// entre a listagem de candidatos e aqui, o claim falha e nada é
    /// disparado (download pausado/cancelado nunca ressuscita pelo tick).
    pub fn claim_runnable(&self, id: &str) -> Result<bool, String> {
        let c = self.conn.lock().unwrap();
        let changed = c
            .execute(
                "UPDATE downloads SET status='DOWNLOADING' WHERE id=?1 AND \
                 (status='QUEUED' OR (status='SCHEDULED' AND scheduled_at_ms<=?2))",
                params![id, now_ms()],
            )
            .map_err(|e| format!("SQLite claim: {e}"))?;
        Ok(changed == 1)
    }

    /// Transição de status condicional: só grava `to` se o status atual
    /// estiver em `from`. Retorna true se exatamente 1 linha mudou. É a
    /// peça que torna pause/cancel/delete vs worker determinísticos:
    /// quem grava primeiro vence, o outro não sobrescreve.
    pub fn transition_status(&self, id: &str, from: &[&str], to: &str) -> Result<bool, String> {
        if from.is_empty() {
            return Ok(false);
        }
        let placeholders: Vec<String> = (0..from.len()).map(|i| format!("?{}", i + 3)).collect();
        let sql = format!(
            "UPDATE downloads SET status=?1 WHERE id=?2 AND status IN ({})",
            placeholders.join(",")
        );
        let mut values: Vec<Box<dyn rusqlite::ToSql>> =
            vec![Box::new(to.to_string()), Box::new(id.to_string())];
        for s in from {
            values.push(Box::new(s.to_string()));
        }
        let refs: Vec<&dyn rusqlite::ToSql> = values.iter().map(|b| b.as_ref()).collect();
        let c = self.conn.lock().unwrap();
        let changed = c
            .execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| format!("SQLite transition: {e}"))?;
        Ok(changed == 1)
    }

    /// Transição condicional + limpeza de erro (+ URL nova opcional) num
    /// único UPDATE: resume/update_url nunca gravam QUEUED por cima de um
    /// estado que venceu a corrida (DOWNLOADING em andamento, linha
    /// removida pelo delete), e o tick nunca claima com a URL velha entre
    /// a troca de status e a troca de URL. True se 1 linha mudou.
    pub fn conditional_requeue(
        &self,
        id: &str,
        from: &[&str],
        to: &str,
        url: Option<&str>,
    ) -> Result<bool, String> {
        if from.is_empty() {
            return Ok(false);
        }
        let placeholders: Vec<String> = (0..from.len()).map(|i| format!("?{}", i + 4)).collect();
        let sql = format!(
            "UPDATE downloads SET status=?1, error=NULL, url=COALESCE(?2, url) \
             WHERE id=?3 AND status IN ({})",
            placeholders.join(",")
        );
        let mut values: Vec<Box<dyn rusqlite::ToSql>> = vec![
            Box::new(to.to_string()),
            Box::new(url.map(|u| u.to_string())),
            Box::new(id.to_string()),
        ];
        for s in from {
            values.push(Box::new(s.to_string()));
        }
        let refs: Vec<&dyn rusqlite::ToSql> = values.iter().map(|b| b.as_ref()).collect();
        let c = self.conn.lock().unwrap();
        let changed = c
            .execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| format!("SQLite requeue: {e}"))?;
        Ok(changed == 1)
    }

    /// Atualização pontual de colunas escalares (a lista é fixa e interna).
    pub fn set_fields(
        &self,
        id: &str,
        status: Option<&str>,
        total_bytes: Option<i64>,
        downloaded_bytes: Option<i64>,
        supports_ranges: Option<bool>,
        etag: Option<Option<String>>,
        last_modified: Option<Option<String>>,
        error: Option<Option<String>>,
        message: Option<Option<String>>,
        actual_sha256: Option<Option<String>>,
        segments_total: Option<i32>,
        url: Option<&str>,
    ) -> Result<(), String> {
        let mut sets: Vec<String> = Vec::new();
        let c = self.conn.lock().unwrap();
        // Monta um único UPDATE com placeholders posicionais.
        let mut values: Vec<Box<dyn rusqlite::ToSql>> = Vec::new();
        let push = |sets: &mut Vec<String>, values: &mut Vec<Box<dyn rusqlite::ToSql>>, v: Box<dyn rusqlite::ToSql>| {
            values.push(v);
            sets.push(format!("?{}", values.len()));
        };
        let mut cols: Vec<&str> = Vec::new();
        macro_rules! add {
            ($col:literal, $val:expr) => {{
                push(&mut sets, &mut values, $val);
                cols.push($col);
            }};
        }
        if let Some(v) = status { add!("status", Box::new(v.to_string())); }
        if let Some(v) = total_bytes { add!("total_bytes", Box::new(v)); }
        if let Some(v) = downloaded_bytes { add!("downloaded_bytes", Box::new(v)); }
        if let Some(v) = supports_ranges { add!("supports_ranges", Box::new(v as i64)); }
        if let Some(v) = etag { add!("etag", Box::new(v)); }
        if let Some(v) = last_modified { add!("last_modified", Box::new(v)); }
        if let Some(v) = error { add!("error", Box::new(v)); }
        if let Some(v) = message { add!("message", Box::new(v)); }
        if let Some(v) = actual_sha256 { add!("actual_sha256", Box::new(v)); }
        if let Some(v) = segments_total { add!("segments_total", Box::new(v)); }
        if let Some(v) = url { add!("url", Box::new(v.to_string())); }
        if cols.is_empty() {
            return Ok(());
        }
        let assignments: Vec<String> = cols
            .iter()
            .zip(sets.iter())
            .map(|(c, p)| format!("{c}={p}"))
            .collect();
        values.push(Box::new(id.to_string()));
        let sql = format!(
            "UPDATE downloads SET {} WHERE id=?{}",
            assignments.join(", "),
            values.len()
        );
        let refs: Vec<&dyn rusqlite::ToSql> = values.iter().map(|b| b.as_ref()).collect();
        c.execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| format!("SQLite update: {e}"))?;
        Ok(())
    }

    /// Persiste o jar de cookies coletado no probe/redirects.
    pub fn set_jar_json(&self, id: &str, jar_json: &str) -> Result<(), String> {
        let c = self.conn.lock().unwrap();
        c.execute(
            "UPDATE downloads SET jar_json=?1 WHERE id=?2",
            params![jar_json, id],
        )
        .map_err(|e| format!("SQLite jar: {e}"))?;
        Ok(())
    }

    pub fn delete(&self, id: &str) -> Result<(), String> {
        let c = self.conn.lock().unwrap();
        c.execute("DELETE FROM downloads WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        c.execute("DELETE FROM chunks WHERE download_id=?1", params![id])
            .map_err(|e| e.to_string())?;
        c.execute("DELETE FROM logs WHERE download_id=?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn replace_chunks(&self, id: &str, chunks: &[ChunkInfo]) -> Result<(), String> {
        let mut c = self.conn.lock().unwrap();
        let tx = c.transaction().map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM chunks WHERE download_id=?1", params![id])
            .map_err(|e| e.to_string())?;
        for ch in chunks {
            tx.execute(
                "INSERT INTO chunks(download_id,idx,start_bytes,end_bytes,done_bytes) VALUES(?1,?2,?3,?4,?5)",
                params![id, ch.idx, ch.start_bytes, ch.end_bytes, ch.done_bytes],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())
    }

    pub fn load_chunks(&self, id: &str) -> Result<Vec<ChunkInfo>, String> {
        let c = self.conn.lock().unwrap();
        let mut stmt = c
            .prepare("SELECT idx,start_bytes,end_bytes,done_bytes FROM chunks WHERE download_id=?1 ORDER BY idx")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![id], |r| {
                Ok(ChunkInfo {
                    idx: r.get(0)?,
                    start_bytes: r.get(1)?,
                    end_bytes: r.get(2)?,
                    done_bytes: r.get(3)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn update_chunk_done(&self, id: &str, idx: i32, done: i64) -> Result<(), String> {
        let c = self.conn.lock().unwrap();
        c.execute(
            "UPDATE chunks SET done_bytes=?1 WHERE download_id=?2 AND idx=?3",
            params![done, id, idx],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn log(&self, id: &str, message: &str) {
        if let Ok(c) = self.conn.lock() {
            let _ = c.execute(
                "INSERT INTO logs(download_id,ts,message) VALUES(?1,?2,?3)",
                params![id, now_ms(), message],
            );
        }
    }

    pub fn recent_logs(&self, id: &str, limit: i32) -> Vec<String> {
        let c = match self.conn.lock() {
            Ok(c) => c,
            Err(_) => return Vec::new(),
        };
        let mut stmt = match c.prepare(
            "SELECT ts,message FROM logs WHERE download_id=?1 ORDER BY id DESC LIMIT ?2",
        ) {
            Ok(s) => s,
            Err(_) => return Vec::new(),
        };
        let rows = stmt.query_map(params![id, limit], |r| {
            Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?))
        });
        let mut out = Vec::new();
        if let Ok(rows) = rows {
            for r in rows.flatten() {
                out.push(format!("[{}] {}", r.0, r.1));
            }
        }
        out.reverse();
        out
    }

    pub fn segments_done(&self, id: &str) -> i32 {
        let c = match self.conn.lock() {
            Ok(c) => c,
            Err(_) => return 0,
        };
        c.query_row(
            "SELECT COUNT(*) FROM chunks WHERE download_id=?1 AND done_bytes>=(end_bytes-start_bytes+1)",
            params![id],
            |r| r.get::<_, i32>(0),
        )
        .unwrap_or(0)
    }
}

pub fn row_to_snapshot(row: &DownloadRow, db: &Db) -> DownloadSnapshot {
    DownloadSnapshot {
        id: row.id.clone(),
        url: row.url.clone(),
        file_name: row.file_name.clone(),
        status: row.status.clone(),
        total_bytes: row.total_bytes,
        downloaded_bytes: row.downloaded_bytes,
        speed_bps: 0,
        eta_seconds: -1,
        supports_ranges: row.supports_ranges,
        etag: row.etag.clone(),
        last_modified: row.last_modified.clone(),
        connections: row.connections,
        connections_active: 0,
        priority: row.priority,
        per_item_speed_bps: row.per_item_speed_bps,
        error: row.error.clone(),
        message: row.message.clone(),
        output_uri: row.output_uri.clone(),
        output_path: row.output_path.clone(),
        expected_sha256: row.expected_sha256.clone(),
        actual_sha256: row.actual_sha256.clone(),
        headers_json: row.headers_json.clone(),
        created_at_ms: row.created_at_ms,
        scheduled_at_ms: row.scheduled_at_ms,
        segments_total: row.segments_total,
        segments_done: db.segments_done(&row.id),
        log_text: db.recent_logs(&row.id, 30).join("\n"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(id: &str, status: &str, scheduled_at_ms: i64) -> DownloadRow {
        DownloadRow {
            id: id.to_string(),
            url: "http://127.0.0.1/file.bin".to_string(),
            file_name: "file.bin".to_string(),
            output_uri: None,
            output_path: None,
            status: status.to_string(),
            total_bytes: -1,
            downloaded_bytes: 0,
            supports_ranges: false,
            etag: None,
            last_modified: None,
            connections: 1,
            priority: 0,
            per_item_speed_bps: 0,
            expected_sha256: None,
            actual_sha256: None,
            headers_json: "{}".to_string(),
            jar_json: "{}".to_string(),
            proxy: None,
            error: None,
            message: None,
            scheduled_at_ms,
            created_at_ms: 0,
            segments_total: 0,
        }
    }

    fn temp_db(name: &str) -> Db {
        let path = std::env::temp_dir().join(format!(
            "fluxdl-db-test-{}-{name}.db",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        Db::open(&path).unwrap()
    }

    #[test]
    fn claim_is_atomic_and_never_resurrects() {
        let db = temp_db("claim");
        db.insert_download(&row("q", "QUEUED", 0)).unwrap();
        assert!(db.claim_runnable("q").unwrap(), "primeiro claim vence");
        assert!(!db.claim_runnable("q").unwrap(), "segundo claim perde");
        assert_eq!(db.get("q").unwrap().unwrap().status, "DOWNLOADING");

        // Pausado/cancelado/concluído: claim nunca ressuscita.
        for status in ["PAUSED", "CANCELLED", "COMPLETED", "FAILED"] {
            let id = format!("x-{status}");
            db.insert_download(&row(&id, status, 0)).unwrap();
            assert!(!db.claim_runnable(&id).unwrap(), "{status} não pode ser claimado");
            assert_eq!(db.get(&id).unwrap().unwrap().status, status);
        }

        // Agendado: só depois de vencer.
        db.insert_download(&row("s-future", "SCHEDULED", now_ms() + 60_000)).unwrap();
        assert!(!db.claim_runnable("s-future").unwrap());
        db.insert_download(&row("s-due", "SCHEDULED", now_ms() - 1)).unwrap();
        assert!(db.claim_runnable("s-due").unwrap());

        // Inexistente (delete venceu a corrida): claim falha sem erro.
        assert!(!db.claim_runnable("sumiu").unwrap());
    }

    #[test]
    fn transition_status_only_from_allowed() {
        let db = temp_db("transition");
        db.insert_download(&row("a", "DOWNLOADING", 0)).unwrap();
        // Pause vence: COMPLETED tardio do worker não sobrescreve PAUSED.
        assert!(db.transition_status("a", &["QUEUED", "DOWNLOADING"], "PAUSED").unwrap());
        assert!(!db.transition_status("a", &["DOWNLOADING", "VERIFYING"], "COMPLETED").unwrap());
        assert_eq!(db.get("a").unwrap().unwrap().status, "PAUSED");
        assert!(!db.transition_status("sumiu", &["QUEUED"], "PAUSED").unwrap());
    }
}
