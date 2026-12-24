//! Persistência em SQLite: downloads, segmentos e log de eventos.
//! O Rust é a única fonte da verdade — a interface só exibe fotografias.

use rusqlite::{params, Connection, OptionalExtension, Row};
use std::path::Path;
use std::sync::{Mutex, MutexGuard};

use crate::model::{
    now_ms, redact_headers_json, redact_secrets, redact_url, ChunkInfo, CoreError,
    DownloadSnapshot,
};

pub struct Db {
    conn: Mutex<Connection>,
}

/// Cursor de paginação da fila: posição do último item examinado na
/// ordem (prioridade efetiva DESC, created_at_ms ASC, id ASC).
#[derive(Clone, Debug)]
pub struct RunnableCursor {
    pub effective_priority: i64,
    pub created_at_ms: i64,
    pub id: String,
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
    pub error_code: Option<String>,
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
        error_code: r.get("error_code")?,
        message: r.get("message")?,
        scheduled_at_ms: r.get("scheduled_at_ms")?,
        created_at_ms: r.get("created_at_ms")?,
        segments_total: r.get("segments_total")?,
    })
}

const COLS: &str = "id,url,file_name,output_uri,output_path,status,total_bytes,downloaded_bytes,\
supports_ranges,etag,last_modified,connections,priority,per_item_speed_bps,expected_sha256,\
actual_sha256,headers_json,proxy,error,error_code,message,scheduled_at_ms,created_at_ms,segments_total,\
jar_json";

/// Versão atual do schema. Migrações futuras entram como degraus
/// (`if version < 2 { ... }`), nunca reescrevendo o degrau anterior.
const SCHEMA_VERSION: i64 = 2;

/// Migração por degraus a partir do `user_version` gravado:
/// - banco novo (0) e banco antigo sem versão (0) sobem degrau a degrau;
/// - banco de versão futura (> atual) NÃO é rebaixado; só as tabelas e
///   índices `IF NOT EXISTS` são garantidos — quem escreveu é mais novo;
/// - dentro do degrau, colunas novas entram de forma tolerante (erro de
///   "coluna já existe" ignorado) e os índices só são criados DEPOIS,
///   também tolerantes: índice sobre coluna que um banco muito antigo
///   não tem não pode impedir o app de abrir.
fn migrate(conn: &Connection) -> Result<(), CoreError> {
    let version: i64 = conn
        .query_row("PRAGMA user_version", [], |r| r.get(0))
        .map_err(|e| CoreError::database(format!("SQLite user_version: {e}")))?;
    if version < 1 {
        for alter in [
            "ALTER TABLE downloads ADD COLUMN jar_json TEXT NOT NULL DEFAULT '{}'",
            "ALTER TABLE downloads ADD COLUMN priority INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE downloads ADD COLUMN created_at_ms INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE downloads ADD COLUMN segments_total INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE downloads ADD COLUMN scheduled_at_ms INTEGER NOT NULL DEFAULT 0",
        ] {
            let _ = conn.execute(alter, []);
        }
        conn.execute_batch("PRAGMA user_version=1;")
            .map_err(|e| CoreError::database(format!("SQLite user_version=1: {e}")))?;
    }
    if version < 2 {
        // Código tipado do erro persistido junto da mensagem. Só
        // "coluna duplicada" é tolerado (crash entre ALTER e PRAGMA):
        // outra falha NÃO sobe a versão — error_code é obrigatório em
        // toda query e subir sem a coluna tijolava a lista pra sempre.
        match conn.execute("ALTER TABLE downloads ADD COLUMN error_code TEXT", []) {
            Ok(_) => {}
            Err(e) if e.to_string().contains("duplicate column") => {}
            Err(e) => {
                return Err(CoreError::database(format!(
                    "SQLite migração v2 (error_code): {e}"
                )));
            }
        }
        conn.execute_batch("PRAGMA user_version=2;")
            .map_err(|e| CoreError::database(format!("SQLite user_version=2: {e}")))?;
    }
    // Índices FORA do degrau de versão, tentados a cada abertura:
    // antes, um índice que falhasse na migração (coluna ausente num
    // banco muito antigo, disco cheio) nunca era retentado, porque o
    // user_version já tinha subido — a fila/logs ficavam sem índice
    // para sempre, em silêncio. IF NOT EXISTS + tolerante: banco de
    // versão futura sem a coluna não impede o app de abrir.
    for index in [
        "CREATE INDEX IF NOT EXISTS idx_logs_download_id \
         ON logs(download_id, id DESC)",
        "CREATE INDEX IF NOT EXISTS idx_downloads_runnable \
         ON downloads(status, priority DESC, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS idx_downloads_list \
         ON downloads(priority DESC, created_at_ms DESC)",
    ] {
        let _ = conn.execute(index, []);
    }
    Ok(())
}

impl Db {
    pub fn open(path: &Path) -> Result<Self, CoreError> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(path).map_err(|e| CoreError::database(format!("SQLite: {e}")))?;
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
               error TEXT, error_code TEXT, message TEXT,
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
        .map_err(|e| CoreError::database(format!("SQLite schema: {e}")))?;
        migrate(&conn)?;
        Ok(Db {
            conn: Mutex::new(conn),
        })
    }

    /// Conexão tolerante a poison (B5 rodada 4, B6b rodada 5):
    /// panic de worker segurando o lock envenenava o Mutex e todo
    /// acesso seguinte — inclusive a transição FAILED do pai —
    /// panificava no unwrap, prendendo o download em DOWNLOADING.
    ///
    /// Recuperar exige desfazer transação manual aberta: só a
    /// transação do rusqlite (`c.transaction()`) desfaz no Drop
    /// durante o unwind (o `Transaction` dropa antes do guard do
    /// Mutex). O fill de `next_runnable_page` usa SAVEPOINT manual
    /// (`fluxdl_fill_ids`) sem objeto guard: panic no meio dele
    /// deixava savepoint + transação implícita abertos, e a conexão
    /// recuperada escreveria sem commit para sempre (escritas
    /// invisíveis a outra conexão e perdidas no fechamento). Por
    /// isso, ao adquirir o lock, se a conexão não está em
    /// autocommit, ROLLBACK antes de devolver o guard: descarta o
    /// que ficou aberto (ids temporários e qualquer escrita não
    /// commitada — por definição não confirmada) e devolve a
    /// conexão limpa. Vale também sem poison: cobre o RELEASE que
    /// falhou junto com o ROLLBACK TO do fill. Na operação correta
    /// a conexão SEMPRE está em autocommit ao adquirir o lock
    /// (transação legítima só existe com o guard já segurado, e o
    /// Mutex exclui outro acesso), então transação aberta aqui é
    /// vazamento por construção. ROLLBACK falhando é ignorado: o
    /// próximo acesso tenta de novo pelo mesmo caminho.
    fn conn(&self) -> MutexGuard<'_, Connection> {
        let guard = self
            .conn
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if !guard.is_autocommit() {
            let _ = guard.execute_batch("ROLLBACK");
        }
        guard
    }

    pub fn insert_download(&self, row: &DownloadRow) -> Result<(), CoreError> {
        let c = self.conn();
        c.execute(
            &format!("INSERT INTO downloads({COLS}) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25)"),
            params![
                row.id, row.url, row.file_name, row.output_uri, row.output_path, row.status,
                row.total_bytes, row.downloaded_bytes, row.supports_ranges as i64, row.etag,
                row.last_modified, row.connections, row.priority, row.per_item_speed_bps,
                row.expected_sha256, row.actual_sha256, row.headers_json, row.proxy, row.error,
                row.error_code, row.message, row.scheduled_at_ms, row.created_at_ms, row.segments_total,
                row.jar_json
            ],
        )
        .map_err(|e| CoreError::database(format!("SQLite insert: {e}")))?;
        Ok(())
    }

    pub fn get(&self, id: &str) -> Result<Option<DownloadRow>, CoreError> {
        let c = self.conn();
        c.query_row(
            &format!("SELECT {COLS} FROM downloads WHERE id=?1"),
            params![id],
            row_map,
        )
        .optional()
        .map_err(|e| CoreError::database(format!("SQLite get: {e}")))
    }

    pub fn list(&self) -> Result<Vec<DownloadRow>, CoreError> {
        let c = self.conn();
        let mut stmt = c
            .prepare(&format!(
                "SELECT {COLS} FROM downloads ORDER BY priority DESC, created_at_ms DESC"
            ))
            .map_err(|e| CoreError::database(format!("SQLite list: {e}")))?;
        let rows = stmt
            .query_map([], row_map)
            .map_err(|e| CoreError::database(format!("SQLite list: {e}")))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| CoreError::database(e.to_string()))?);
        }
        Ok(out)
    }

    /// Próximos itens elegíveis para ocupar um slot do limite de simultâneos:
    /// fila (QUEUED) e agendados já vencidos, maior prioridade primeiro —
    /// com AGING (B5): quem espera ganha +1 de prioridade efetiva a cada
    /// 10 min inteiros de espera, teto +3 (fórmula discreta abaixo, igual
    /// a este comentário). Prioridade é -1..=1, então um item antigo de
    /// prioridade baixa (-1+3=2) eventualmente passa na frente de itens
    /// novos de prioridade alta (1): chegada contínua de prioridade alta
    /// não deixa o antigo parado para sempre. Para SCHEDULED, a espera
    /// conta do vencimento, não da criação (agendar pra daqui a 1h não
    /// é "esperar na fila"); `scheduled_at_ms` NULL em banco legado conta
    /// como vencido na criação (COALESCE). Empate de prioridade efetiva:
    /// mais antigo primeiro, id como desempate final estável (cursor).
    pub fn next_runnable(&self, limit: i32) -> Result<Vec<DownloadRow>, CoreError> {
        Ok(self
            .next_runnable_page(limit, now_ms(), None, false, &[], &[])?
            .into_iter()
            .map(|(row, _)| row)
            .collect())
    }

    /// Uma página da fila elegível, com cursor (B5). Sem isto, uma
    /// janela fixa de candidatos (slots*4) cheia de itens sem
    /// destino/excluindo escondia todo o resto da fila para sempre.
    ///
    /// - Cursor: (prioridade efetiva, created_at_ms, id) do último item
    ///   da página anterior; a próxima página é estritamente depois dele
    ///   na ordem (efetiva DESC, created ASC, id ASC). `now` é fixo por
    ///   tick para a prioridade efetiva não mudar entre páginas. Sem
    ///   `NOT IN` crescente de ids já vistos.
    /// - Elegibilidade no SQL quando `require_target`: só entra quem tem
    ///   `output_path` ou id em `pending_ids` (fd SAF em memória, snapshot
    ///   do tick) e não está em `deleting_ids` (snapshot fixo do tick,
    ///   não cresce por página). Item sem destino não consome a janela.
    /// - Retorna também a prioridade efetiva de cada linha (o cursor da
    ///   próxima página sai dela, sem recalcular no Rust).
    pub fn next_runnable_page(
        &self,
        limit: i32,
        now: i64,
        cursor: Option<&RunnableCursor>,
        require_target: bool,
        pending_ids: &[String],
        deleting_ids: &[String],
    ) -> Result<Vec<(DownloadRow, i64)>, CoreError> {
        let c = self.conn();
        // Prioridade efetiva discreta: +1 a cada 10 min inteiros, teto +3.
        let eff = "(priority + MIN(3, MAX(0, (?1 - CASE WHEN status='SCHEDULED' \
                    THEN COALESCE(scheduled_at_ms, created_at_ms) \
                    ELSE created_at_ms END) / 600000)))";
        let mut values: Vec<Box<dyn rusqlite::ToSql>> = vec![Box::new(now)];
        let mut next_param = 2usize;
        let mut eligibility = String::new();
        // pending/deleting vão para tabelas temporárias, NÃO para
        // placeholders `IN (?2,?3,...)`: sem teto, uma fila com
        // milhares de fds SAF pendentes estourava o limite de
        // variáveis do SQLite (999 em builds antigos) e o tick inteiro
        // falhava — nenhum download começava. A conexão é única
        // (Mutex), então as temporárias são privadas deste tick e são
        // limpas ao fim, mesmo em erro.
        let mut temp_filled = false;
        if require_target {
            let fill = |table: &str, ids: &[String]| -> Result<(), CoreError> {
                c.execute_batch(&format!(
                    "CREATE TEMP TABLE IF NOT EXISTS {table}(id TEXT PRIMARY KEY); \
                     DELETE FROM {table};"
                ))
                .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
                // Milhares de INSERTs numa transação só (savepoint:
                // funciona dentro ou fora de transação externa):
                // fora dela cada insert era um commit implícito
                // segurando o Mutex do DB contra os workers.
                c.execute_batch("SAVEPOINT fluxdl_fill_ids")
                    .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
                let inserted = (|| -> Result<(), CoreError> {
                    let mut stmt = c
                        .prepare(&format!(
                            "INSERT OR IGNORE INTO {table}(id) VALUES (?1)"
                        ))
                        .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
                    for id in ids {
                        stmt.execute(params![id])
                            .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
                    }
                    Ok(())
                })();
                match inserted {
                    Ok(()) => match c.execute_batch("RELEASE fluxdl_fill_ids") {
                        Ok(()) => Ok(()),
                        Err(e) => {
                            // RELEASE falhando deixaria o savepoint (e
                            // a transação implícita) aberto na conexão
                            // única: toda escrita seguinte entraria
                            // nela sem commit. Desfaz e libera antes
                            // de propagar o erro original.
                            let _ = c.execute_batch(
                                "ROLLBACK TO fluxdl_fill_ids; \
                                 RELEASE fluxdl_fill_ids;",
                            );
                            Err(CoreError::database(format!("SQLite next: {e}")))
                        }
                    },
                    Err(e) => {
                        let _ = c.execute_batch(
                            "ROLLBACK TO fluxdl_fill_ids; \
                             RELEASE fluxdl_fill_ids;",
                        );
                        Err(e)
                    }
                }
            };
            temp_filled = true;
            if let Err(e) = fill("fluxdl_pending_ids", pending_ids)
                .and_then(|()| fill("fluxdl_deleting_ids", deleting_ids))
            {
                let _ = c.execute_batch(
                    "DELETE FROM fluxdl_pending_ids; DELETE FROM fluxdl_deleting_ids;",
                );
                return Err(e);
            }
            if pending_ids.is_empty() {
                eligibility.push_str(" AND output_path IS NOT NULL");
            } else {
                eligibility.push_str(
                    " AND (output_path IS NOT NULL OR id IN \
                     (SELECT id FROM fluxdl_pending_ids))",
                );
            }
            if !deleting_ids.is_empty() {
                eligibility
                    .push_str(" AND id NOT IN (SELECT id FROM fluxdl_deleting_ids)");
            }
        }
        let mut cursor_sql = String::new();
        if let Some(cur) = cursor {
            let (p_eff, p_created, p_id) = (next_param, next_param + 1, next_param + 2);
            next_param += 3;
            cursor_sql = format!(
                " AND ({eff} < ?{p_eff} \
                   OR ({eff} = ?{p_eff} AND created_at_ms > ?{p_created}) \
                   OR ({eff} = ?{p_eff} AND created_at_ms = ?{p_created} AND id > ?{p_id}))"
            );
            values.push(Box::new(cur.effective_priority));
            values.push(Box::new(cur.created_at_ms));
            values.push(Box::new(cur.id.clone()));
        }
        let limit_param = next_param;
        values.push(Box::new(limit));
        let result = (|| -> Result<Vec<(DownloadRow, i64)>, CoreError> {
            let mut stmt = c
                .prepare(&format!(
                    "SELECT {COLS}, {eff} AS eff_priority FROM downloads \
                     WHERE (status='QUEUED' OR (status='SCHEDULED' \
                       AND COALESCE(scheduled_at_ms, created_at_ms) <= ?1))\
                     {eligibility}{cursor_sql} \
                     ORDER BY eff_priority DESC, created_at_ms ASC, id ASC LIMIT ?{limit_param}"
                ))
                .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
            let refs: Vec<&dyn rusqlite::ToSql> =
                values.iter().map(|b| b.as_ref()).collect();
            let rows = stmt
                .query_map(rusqlite::params_from_iter(refs), |r| {
                    Ok((row_map(r)?, r.get::<_, i64>("eff_priority")?))
                })
                .map_err(|e| CoreError::database(format!("SQLite next: {e}")))?;
            let mut out = Vec::new();
            for r in rows {
                out.push(r.map_err(|e| CoreError::database(e.to_string()))?);
            }
            Ok(out)
        })();
        if temp_filled {
            let _ = c.execute_batch(
                "DELETE FROM fluxdl_pending_ids; DELETE FROM fluxdl_deleting_ids;",
            );
        }
        result
    }

    /// Claim atômico para o agendador: QUEUED (ou SCHEDULED vencido) vira
    /// DOWNLOADING num único UPDATE condicional. Retorna true só se
    /// exatamente 1 linha mudou — se pause/cancel/delete venceu a corrida
    /// entre a listagem de candidatos e aqui, o claim falha e nada é
    /// disparado (download pausado/cancelado nunca ressuscita pelo tick).
    pub fn claim_runnable(&self, id: &str) -> Result<bool, CoreError> {
        let c = self.conn();
        let changed = c
            .execute(
                "UPDATE downloads SET status='DOWNLOADING' WHERE id=?1 AND \
                 (status='QUEUED' OR (status='SCHEDULED' AND COALESCE(scheduled_at_ms, created_at_ms)<=?2))",
                params![id, now_ms()],
            )
            .map_err(|e| CoreError::database(format!("SQLite claim: {e}")))?;
        Ok(changed == 1)
    }

    /// Transição de status condicional: só grava `to` se o status atual
    /// estiver em `from`. Retorna true se exatamente 1 linha mudou. É a
    /// peça que torna pause/cancel/delete vs worker determinísticos:
    /// quem grava primeiro vence, o outro não sobrescreve.
    pub fn transition_status(&self, id: &str, from: &[&str], to: &str) -> Result<bool, CoreError> {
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
        let c = self.conn();
        let changed = c
            .execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| CoreError::database(format!("SQLite transition: {e}")))?;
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
    ) -> Result<bool, CoreError> {
        if from.is_empty() {
            return Ok(false);
        }
        let placeholders: Vec<String> = (0..from.len()).map(|i| format!("?{}", i + 4)).collect();
        let sql = format!(
            "UPDATE downloads SET status=?1, error=NULL, error_code=NULL, url=COALESCE(?2, url) \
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
        let c = self.conn();
        let changed = c
            .execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| CoreError::database(format!("SQLite requeue: {e}")))?;
        Ok(changed == 1)
    }

    /// Recomeço do zero pelo link novo (link expirado sem prova de
    /// mesmo arquivo): URL nova + progresso/chunks/validadores/jar
    /// limpos numa transação só, e só a partir de estado parado —
    /// nunca por cima de worker rodando (o motor também recusa com
    /// task viva). Sem isto, manter pedaços de outra versão com o
    /// mesmo tamanho misturaria arquivos em silêncio. True se mudou.
    pub fn reset_for_new_url(
        &self,
        id: &str,
        new_url: &str,
        from: &[&str],
        to_status: &str,
    ) -> Result<bool, CoreError> {
        if from.is_empty() {
            return Ok(false);
        }
        let placeholders: Vec<String> =
            (0..from.len()).map(|i| format!("?{}", i + 4)).collect();
        let sql = format!(
            "UPDATE downloads SET status=?3, url=?1, \
             total_bytes=-1, downloaded_bytes=0, supports_ranges=0, \
             etag=NULL, last_modified=NULL, actual_sha256=NULL, \
             error=NULL, error_code=NULL, message=NULL, jar_json='{{}}', \
             scheduled_at_ms=0, segments_total=0 \
             WHERE id=?2 AND status IN ({})",
            placeholders.join(",")
        );
        let mut values: Vec<Box<dyn rusqlite::ToSql>> = vec![
            Box::new(new_url.to_string()),
            Box::new(id.to_string()),
            Box::new(to_status.to_string()),
        ];
        for status in from {
            values.push(Box::new(status.to_string()));
        }
        let refs: Vec<&dyn rusqlite::ToSql> =
            values.iter().map(|b| b.as_ref()).collect();
        let mut c = self.conn();
        let tx = c.transaction().map_err(|e| CoreError::database(e.to_string()))?;
        let changed = tx
            .execute(&sql, rusqlite::params_from_iter(refs))
            .map_err(|e| CoreError::database(format!("SQLite reset url: {e}")))?;
        if changed != 1 {
            return Ok(false);
        }
        tx.execute(
            "DELETE FROM chunks WHERE download_id=?1",
            rusqlite::params![id],
        )
        .map_err(|e| CoreError::database(format!("SQLite reset chunks: {e}")))?;
        tx.commit().map_err(|e| CoreError::database(e.to_string()))?;
        Ok(true)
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
    ) -> Result<(), CoreError> {
        let mut sets: Vec<String> = Vec::new();
        let c = self.conn();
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
        // Erro/mensagem redigidos na escrita: a mensagem do reqwest pode
        // embutir a URL com token ou a credencial do proxy (C2).
        if let Some(v) = error { add!("error", Box::new(v.map(|m| redact_secrets(&m)))); }
        if let Some(v) = message { add!("message", Box::new(v.map(|m| redact_secrets(&m)))); }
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
            .map_err(|e| CoreError::database(format!("SQLite update: {e}")))?;
        Ok(())
    }

    /// Código tipado do erro atual (None limpa). Separado de
    /// `set_fields` pra não quebrar os chamadores posicionais.
    /// Erro + código atômicos (um UPDATE): FAILED nunca grava
    /// mensagem nova com código velho se o processo morrer no meio.
    pub fn set_error_with_code(
        &self,
        id: &str,
        error: &str,
        code: &str,
        clear_message: bool,
    ) -> Result<(), CoreError> {
        let c = self.conn()?;
        if clear_message {
            c.execute(
                "UPDATE downloads SET error=?1, error_code=?2, message=NULL WHERE id=?3",
                params![error, code, id],
            )
        } else {
            c.execute(
                "UPDATE downloads SET error=?1, error_code=?2 WHERE id=?3",
                params![error, code, id],
            )
        }
        .map_err(|e| CoreError::database(format!("SQLite erro+código: {e}")))?;
        Ok(())
    }

    pub fn set_error_code(&self, id: &str, code: Option<&str>) -> Result<(), CoreError> {
        let c = self.conn();
        c.execute("UPDATE downloads SET error_code=?1 WHERE id=?2", params![code, id])
            .map_err(|e| CoreError::database(format!("SQLite error_code: {e}")))?;
        Ok(())
    }

    /// Persiste o jar de cookies coletado no probe/redirects.
    pub fn set_jar_json(&self, id: &str, jar_json: &str) -> Result<(), CoreError> {
        let c = self.conn();
        c.execute(
            "UPDATE downloads SET jar_json=?1 WHERE id=?2",
            params![jar_json, id],
        )
        .map_err(|e| CoreError::database(format!("SQLite jar: {e}")))?;
        Ok(())
    }

    pub fn delete(&self, id: &str) -> Result<(), CoreError> {
        // Transacional (C6): ou some tudo (download, chunks, logs), ou
        // nada — queda no meio não deixa órfãos apontando para um id morto.
        let mut c = self.conn();
        let tx = c.transaction().map_err(|e| CoreError::database(e.to_string()))?;
        tx.execute("DELETE FROM downloads WHERE id=?1", params![id])
            .map_err(|e| CoreError::database(e.to_string()))?;
        tx.execute("DELETE FROM chunks WHERE download_id=?1", params![id])
            .map_err(|e| CoreError::database(e.to_string()))?;
        tx.execute("DELETE FROM logs WHERE download_id=?1", params![id])
            .map_err(|e| CoreError::database(e.to_string()))?;
        tx.commit().map_err(|e| CoreError::database(e.to_string()))
    }

    pub fn replace_chunks(&self, id: &str, chunks: &[ChunkInfo]) -> Result<(), CoreError> {
        let mut c = self.conn();
        let tx = c.transaction().map_err(|e| CoreError::database(e.to_string()))?;
        tx.execute("DELETE FROM chunks WHERE download_id=?1", params![id])
            .map_err(|e| CoreError::database(e.to_string()))?;
        for ch in chunks {
            tx.execute(
                "INSERT INTO chunks(download_id,idx,start_bytes,end_bytes,done_bytes) VALUES(?1,?2,?3,?4,?5)",
                params![id, ch.idx, ch.start_bytes, ch.end_bytes, ch.done_bytes],
            )
            .map_err(|e| CoreError::database(e.to_string()))?;
        }
        tx.commit().map_err(|e| CoreError::database(e.to_string()))
    }

    pub fn load_chunks(&self, id: &str) -> Result<Vec<ChunkInfo>, CoreError> {
        let c = self.conn();
        let mut stmt = c
            .prepare("SELECT idx,start_bytes,end_bytes,done_bytes FROM chunks WHERE download_id=?1 ORDER BY start_bytes, idx")
            .map_err(|e| CoreError::database(e.to_string()))?;
        let rows = stmt
            .query_map(params![id], |r| {
                Ok(ChunkInfo {
                    idx: r.get(0)?,
                    start_bytes: r.get(1)?,
                    end_bytes: r.get(2)?,
                    done_bytes: r.get(3)?,
                })
            })
            .map_err(|e| CoreError::database(e.to_string()))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| CoreError::database(e.to_string()))?);
        }
        Ok(out)
    }

    /// Divisão de cauda (ciclo 6) numa transação só: encurta o segmento
    /// dono, insere a metade final como segmento novo e atualiza o
    /// total de segmentos. Ou a grade nova inteira vale, ou a velha —
    /// queda no meio nunca deixa buraco/sobreposição para a retomada.
    pub fn split_chunk(
        &self,
        id: &str,
        idx: i32,
        new_end: i64,
        new_chunk: &ChunkInfo,
        segments_total: i32,
    ) -> Result<(), CoreError> {
        let mut c = self.conn();
        let tx = c.transaction().map_err(|e| CoreError::database(e.to_string()))?;
        let changed = tx
            .execute(
                "UPDATE chunks SET end_bytes=?1 WHERE download_id=?2 AND idx=?3 AND end_bytes>?1",
                params![new_end, id, idx],
            )
            .map_err(|e| CoreError::database(e.to_string()))?;
        if changed != 1 {
            return Err(CoreError::database("segmento mudou durante a divisão"));
        }
        tx.execute(
            "INSERT INTO chunks(download_id,idx,start_bytes,end_bytes,done_bytes) VALUES(?1,?2,?3,?4,0)",
            params![id, new_chunk.idx, new_chunk.start_bytes, new_chunk.end_bytes],
        )
        .map_err(|e| CoreError::database(e.to_string()))?;
        tx.execute(
            "UPDATE downloads SET segments_total=?1 WHERE id=?2",
            params![segments_total, id],
        )
        .map_err(|e| CoreError::database(e.to_string()))?;
        tx.commit().map_err(|e| CoreError::database(e.to_string()))
    }

    pub fn update_chunk_done(&self, id: &str, idx: i32, done: i64) -> Result<(), CoreError> {
        let c = self.conn();
        c.execute(
            "UPDATE chunks SET done_bytes=?1 WHERE download_id=?2 AND idx=?3",
            params![done, id, idx],
        )
        .map_err(|e| CoreError::database(e.to_string()))?;
        Ok(())
    }

    pub fn log(&self, id: &str, message: &str) {
        // Redação na escrita (C2): segredo nunca chega ao disco pelo log.
        // Teto de tamanho e poda por download (C6): log é diagnóstico,
        // não pode crescer sem limite num download com retry eterno.
        const MAX_LOG_CHARS: usize = 500;
        const KEEP_LOGS_PER_DOWNLOAD: i64 = 200;
        let redacted = redact_secrets(message);
        let capped: String = redacted.chars().take(MAX_LOG_CHARS).collect();
        {
            let c = self.conn();
            let _ = c.execute(
                "INSERT INTO logs(download_id,ts,message) VALUES(?1,?2,?3)",
                params![id, now_ms(), capped],
            );
            let _ = c.execute(
                "DELETE FROM logs WHERE download_id=?1 AND id NOT IN \
                 (SELECT id FROM logs WHERE download_id=?1 ORDER BY id DESC LIMIT ?2)",
                params![id, KEEP_LOGS_PER_DOWNLOAD],
            );
        }
    }

    pub fn recent_logs(&self, id: &str, limit: i32) -> Vec<String> {
        let c = self.conn();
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
        match rows {
            Ok(rows) => {
                for r in rows {
                    match r {
                        Ok(r) => {
                            // Logs antigos (antes da redação na
                            // escrita) também saem mascarados.
                            out.push(format!(
                                "[{}] {}",
                                r.0,
                                redact_secrets(&r.1)
                            ));
                        }
                        Err(e) => {
                            eprintln!("recent_logs({id}): linha ilegível: {e}")
                        }
                    }
                }
            }
            Err(e) => eprintln!("recent_logs({id}): consulta falhou: {e}"),
        }
        out.reverse();
        out
    }

    /// segments_done dos ids da página, em lote: a lista de
    /// snapshots fazia 2 consultas extras POR item a cada emissão.
    /// Filtrado pelos ids pedidos (antes varria chunks/logs de
    /// TODOS os downloads, inclusive os fora da lista, segurando o
    /// Mutex). Lotes de 400 placeholders: abaixo do limite de
    /// variáveis de builds antigos do SQLite (999). Erro de linha/
    /// consulta vai para eprintln best-effort (pode não chegar ao
    /// logcat no Android), nunca engolido por flatten().
    pub fn segments_done_map(
        &self,
        ids: &[String],
    ) -> std::collections::HashMap<String, i32> {
        let mut out = std::collections::HashMap::new();
        if ids.is_empty() {
            return out;
        }
        let c = self.conn();
        for batch in ids.chunks(400) {
            let placeholders = vec!["?"; batch.len()].join(",");
            let sql = format!(
                "SELECT download_id, COUNT(*) FROM chunks \
                 WHERE download_id IN ({placeholders}) \
                 AND done_bytes>=(end_bytes-start_bytes+1) \
                 GROUP BY download_id"
            );
            let mut stmt = match c.prepare(&sql) {
                Ok(stmt) => stmt,
                Err(e) => {
                    eprintln!("segments_done_map: prepare falhou: {e}");
                    continue;
                }
            };
            let values: Vec<Box<dyn rusqlite::ToSql>> = batch
                .iter()
                .map(|id| Box::new(id.clone()) as Box<dyn rusqlite::ToSql>)
                .collect();
            let refs: Vec<&dyn rusqlite::ToSql> =
                values.iter().map(|b| b.as_ref()).collect();
            let rows = stmt.query_map(
                rusqlite::params_from_iter(refs),
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, i32>(1)?)),
            );
            match rows {
                Ok(rows) => {
                    for row in rows {
                        match row {
                            Ok(row) => {
                                out.insert(row.0, row.1);
                            }
                            Err(e) => eprintln!(
                                "segments_done_map: linha ilegível: {e}"
                            ),
                        }
                    }
                }
                Err(e) => {
                    eprintln!("segments_done_map: consulta falhou: {e}")
                }
            }
        }
        out
    }

    /// Últimos `limit` logs de cada download da página (window
    /// function filtrada pelos ids — antes varria a tabela logs
    /// inteira a cada list_downloads), já redigidos e em ordem
    /// cronológica por id. Erros em eprintln best-effort (pode não
    /// chegar ao logcat no Android), nunca flatten() mudo.
    pub fn recent_logs_map(
        &self,
        limit: i32,
        ids: &[String],
    ) -> std::collections::HashMap<String, String> {
        let mut grouped: std::collections::HashMap<String, Vec<String>> =
            std::collections::HashMap::new();
        if ids.is_empty() {
            return std::collections::HashMap::new();
        }
        let c = self.conn();
        for batch in ids.chunks(400) {
            // ?1 = limit; ids começam em ?2.
            let placeholders: Vec<String> = (0..batch.len())
                .map(|i| format!("?{}", i + 2))
                .collect();
            let sql = format!(
                "SELECT download_id, ts, message FROM (\
                   SELECT download_id, ts, message, id, \
                     ROW_NUMBER() OVER (PARTITION BY download_id \
                       ORDER BY id DESC) AS rn \
                   FROM logs WHERE download_id IN ({})) \
                 WHERE rn <= ?1 ORDER BY download_id, id ASC",
                placeholders.join(",")
            );
            let mut stmt = match c.prepare(&sql) {
                Ok(stmt) => stmt,
                Err(e) => {
                    eprintln!("recent_logs_map: prepare falhou: {e}");
                    continue;
                }
            };
            let mut values: Vec<Box<dyn rusqlite::ToSql>> =
                vec![Box::new(limit)];
            for id in batch {
                values.push(Box::new(id.clone()));
            }
            let refs: Vec<&dyn rusqlite::ToSql> =
                values.iter().map(|b| b.as_ref()).collect();
            let rows = stmt.query_map(
                rusqlite::params_from_iter(refs),
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, i64>(1)?,
                        r.get::<_, String>(2)?,
                    ))
                },
            );
            match rows {
                Ok(rows) => {
                    for row in rows {
                        match row {
                            Ok(row) => grouped
                                .entry(row.0)
                                .or_default()
                                .push(format!(
                                    "[{}] {}",
                                    row.1,
                                    redact_secrets(&row.2)
                                )),
                            Err(e) => eprintln!(
                                "recent_logs_map: linha ilegível: {e}"
                            ),
                        }
                    }
                }
                Err(e) => {
                    eprintln!("recent_logs_map: consulta falhou: {e}")
                }
            }
        }
        grouped
            .into_iter()
            .map(|(id, lines)| (id, lines.join("\n")))
            .collect()
    }

    pub fn segments_done(&self, id: &str) -> i32 {
        let c = self.conn();
        c.query_row(
            "SELECT COUNT(*) FROM chunks WHERE download_id=?1 AND done_bytes>=(end_bytes-start_bytes+1)",
            params![id],
            |r| r.get::<_, i32>(0),
        )
        .unwrap_or(0)
    }
}

pub fn row_to_snapshot(row: &DownloadRow, db: &Db) -> DownloadSnapshot {
    row_to_snapshot_with(row, db.segments_done(&row.id), db.recent_logs(&row.id, 30).join("\n"))
}

/// Como `row_to_snapshot`, mas com segmentos/logs já buscados em lote
/// (listagem): nenhuma consulta por item.
pub fn row_to_snapshot_with(
    row: &DownloadRow,
    segments_done: i32,
    log_text: String,
) -> DownloadSnapshot {
    // Snapshot sem segredos (C2): a URL sai com token/userinfo mascarados
    // (o motor continua usando a URL real do DB), headers sensíveis
    // mascarados e erro/mensagem/log redigidos. A UI só exibe.
    DownloadSnapshot {
        id: row.id.clone(),
        url: redact_url(&row.url),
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
        error: row.error.as_deref().map(redact_secrets),
        error_code: row.error_code.clone(),
        message: row.message.as_deref().map(redact_secrets),
        output_uri: row.output_uri.clone(),
        output_path: row.output_path.clone(),
        expected_sha256: row.expected_sha256.clone(),
        actual_sha256: row.actual_sha256.clone(),
        headers_json: redact_headers_json(&row.headers_json),
        created_at_ms: row.created_at_ms,
        scheduled_at_ms: row.scheduled_at_ms,
        segments_total: row.segments_total,
        segments_done,
        log_text,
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
            error_code: None,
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
    fn poisoned_conn_with_open_savepoint_rolls_back_and_next_write_commits() {
        // B6b: panic no fill de next_runnable_page deixa o SAVEPOINT
        // manual (sem objeto guard) + transação implícita abertos e
        // envenena o Mutex. Sem o ROLLBACK na recuperação, a conexão
        // escreveria sem commit para sempre: a escrita seguinte
        // ficaria invisível a outra conexão. Aqui o panic é
        // simulado segurando o lock com savepoint aberto e uma
        // escrita não commitada dentro dele.
        let path = std::env::temp_dir().join(format!(
            "fluxdl-db-test-{}-poison-savepoint.db",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        let db = std::sync::Arc::new(Db::open(&path).unwrap());
        let panicking = db.clone();
        let handle = std::thread::spawn(move || {
            let c = panicking.conn.lock().unwrap();
            c.execute_batch(
                "SAVEPOINT fluxdl_fill_ids; \
                 INSERT INTO downloads(id,url,file_name,status,created_at_ms) \
                 VALUES('ghost','http://127.0.0.1/x','x','QUEUED',0);",
            )
            .unwrap();
            panic!("panic simulado no fill (B6b)");
        });
        assert!(handle.join().is_err(), "a thread deveria ter panicado");
        // Escrita seguinte pela API normal: recupera o poison,
        // desfaz o savepoint aberto e commita de verdade.
        db.insert_download(&row("real", "QUEUED", 0)).unwrap();
        assert!(
            db.get("ghost").unwrap().is_none(),
            "escrita não commitada do panic sobreviveu ao ROLLBACK"
        );
        // Visível de OUTRA conexão: prova commit, não só leitura na
        // mesma conexão dentro de transação aberta.
        let other = Connection::open(&path).unwrap();
        let count: i64 = other
            .query_row(
                "SELECT COUNT(*) FROM downloads WHERE id='real'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(count, 1, "escrita pós-poison não commitou");
        drop(other);
        drop(db);
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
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
    fn queue_aging_prevents_starvation_and_pages() {
        let db = temp_db("aging");
        let now = now_ms();
        let mut mk = |id: &str, priority: i32, created_at_ms: i64| {
            let mut r = row(id, "QUEUED", 0);
            r.priority = priority;
            r.created_at_ms = created_at_ms;
            db.insert_download(&r).unwrap();
        };
        // Antigo de prioridade baixa esperando 40 min: aging +3 (teto)
        // põe ele na frente de prioridade alta recém-chegada.
        mk("old-low", -1, now - 40 * 60_000);
        mk("new-high", 1, now);
        mk("new-mid", 0, now);
        // Jovem de prioridade baixa continua atrás da alta.
        mk("young-low", -1, now);
        let ids: Vec<String> = db
            .next_runnable(10)
            .unwrap()
            .into_iter()
            .map(|r| r.id)
            .collect();
        assert_eq!(ids[0], "old-low", "aging não furou a fila: {ids:?}");
        assert_eq!(ids[1], "new-high", "{ids:?}");
        assert!(
            ids.iter().position(|i| i == "young-low")
                > ids.iter().position(|i| i == "new-high"),
            "jovem de prioridade baixa furou sem esperar: {ids:?}"
        );
        // Paginação por cursor: página 2 continua depois da página 1,
        // sem repetir nem pular, com o mesmo `now` fixo do tick.
        let page1 = db.next_runnable_page(2, now, None, false, &[], &[]).unwrap();
        assert_eq!(
            page1.iter().map(|(r, _)| r.id.as_str()).collect::<Vec<_>>(),
            vec!["old-low", "new-high"]
        );
        let (last, eff) = page1.last().unwrap();
        let cursor = RunnableCursor {
            effective_priority: *eff,
            created_at_ms: last.created_at_ms,
            id: last.id.clone(),
        };
        let page2: Vec<String> = db
            .next_runnable_page(2, now, Some(&cursor), false, &[], &[])
            .unwrap()
            .into_iter()
            .map(|(r, _)| r.id)
            .collect();
        assert_eq!(page2, vec!["new-mid".to_string(), "young-low".to_string()]);
        // Elegibilidade no SQL: sem output_path e fora de pending, nada
        // entra; com o id em pending (fd SAF), só ele entra.
        let none = db.next_runnable_page(10, now, None, true, &[], &[]).unwrap();
        assert!(none.is_empty(), "sem destino não é elegível: {none:?}");
        let pending: Vec<String> = db
            .next_runnable_page(10, now, None, true, &["young-low".to_string()], &[])
            .unwrap()
            .into_iter()
            .map(|(r, _)| r.id)
            .collect();
        assert_eq!(pending, vec!["young-low".to_string()]);
        // Excluindo (snapshot do tick) sai mesmo estando em pending.
        let deleting = db
            .next_runnable_page(
                10,
                now,
                None,
                true,
                &["young-low".to_string()],
                &["young-low".to_string()],
            )
            .unwrap();
        assert!(deleting.is_empty());
    }

    #[test]
    fn scheduled_aging_counts_from_due_not_creation() {
        let db = temp_db("aging-sched");
        let now = now_ms();
        // Criado há 2h mas venceu agora: sem bônus de aging.
        let mut sched = row("sched", "SCHEDULED", now - 1_000);
        sched.priority = 0;
        sched.created_at_ms = now - 2 * 60 * 60_000;
        db.insert_download(&sched).unwrap();
        let mut high = row("high", "QUEUED", 0);
        high.priority = 1;
        high.created_at_ms = now;
        db.insert_download(&high).unwrap();
        let ids: Vec<String> = db
            .next_runnable(10)
            .unwrap()
            .into_iter()
            .map(|r| r.id)
            .collect();
        assert_eq!(ids, vec!["high".to_string(), "sched".to_string()]);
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

    #[test]
    fn log_prunes_and_redacts() {
        let db = temp_db("log-prune");
        db.insert_download(&row("a", "QUEUED", 0)).unwrap();
        for i in 0..260 {
            db.log("a", &format!("evento {i} token=segredo{i}"));
        }
        let logs = db.recent_logs("a", 1000);
        assert_eq!(logs.len(), 200, "poda mantém no máximo 200 por download");
        assert!(logs.last().unwrap().contains("evento 259"), "{logs:?}");
        assert!(
            logs.iter().all(|l| !l.contains("segredo")),
            "segredo vazou no log: {logs:?}"
        );
        // Outro download não é afetado pela poda deste.
        db.insert_download(&row("b", "QUEUED", 0)).unwrap();
        db.log("b", "oi");
        assert_eq!(db.recent_logs("b", 10).len(), 1);
        assert_eq!(db.recent_logs("a", 1000).len(), 200);
    }

    #[test]
    fn migration_steps_and_future_version_preserved() {
        let path = std::env::temp_dir().join(format!(
            "fluxdl-db-test-{}-migration.db",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        // Banco "antigo": versão 0, sem índices e sem jar_json.
        {
            let conn = Connection::open(&path).unwrap();
            conn.execute_batch(
                "CREATE TABLE downloads(
                   id TEXT PRIMARY KEY, url TEXT NOT NULL, file_name TEXT NOT NULL,
                   output_uri TEXT, output_path TEXT, status TEXT NOT NULL,
                   total_bytes INTEGER NOT NULL DEFAULT -1,
                   downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                   supports_ranges INTEGER NOT NULL DEFAULT 0,
                   etag TEXT, last_modified TEXT,
                   connections INTEGER NOT NULL DEFAULT 4,
                   per_item_speed_bps INTEGER NOT NULL DEFAULT 0,
                   expected_sha256 TEXT, actual_sha256 TEXT,
                   headers_json TEXT NOT NULL DEFAULT '{}',
                   proxy TEXT, error TEXT, message TEXT);
                 CREATE TABLE chunks(
                   download_id TEXT NOT NULL, idx INTEGER NOT NULL,
                   start_bytes INTEGER NOT NULL, end_bytes INTEGER NOT NULL,
                   done_bytes INTEGER NOT NULL DEFAULT 0,
                   PRIMARY KEY(download_id, idx));
                 CREATE TABLE logs(
                   id INTEGER PRIMARY KEY AUTOINCREMENT,
                   download_id TEXT NOT NULL, ts INTEGER NOT NULL,
                   message TEXT NOT NULL);
                 PRAGMA user_version=0;",
            )
            .unwrap();
        }
        let db = Db::open(&path).unwrap();
        {
            let c = db.conn.lock().unwrap();
            let version: i64 = c
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .unwrap();
            assert_eq!(version, 2, "degraus 0->1->2 deveriam gravar user_version=2");
            let indexes: i64 = c
                .query_row(
                    "SELECT COUNT(*) FROM sqlite_master \
                     WHERE type='index' AND name LIKE 'idx_%'",
                    [],
                    |r| r.get(0),
                )
                .unwrap();
            assert_eq!(indexes, 3, "índices criados após a migração tolerante");
        }
        drop(db);
        // Versão futura não é rebaixada por binário antigo.
        {
            let conn = Connection::open(&path).unwrap();
            conn.execute_batch("PRAGMA user_version=99;").unwrap();
        }
        let db = Db::open(&path).unwrap();
        let c = db.conn.lock().unwrap();
        let version: i64 = c
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(version, 99, "versão futura não pode ser rebaixada");
    }

    #[test]
    fn indexes_exist() {
        let db = temp_db("indexes");
        let c = db.conn.lock().unwrap();
        for index in [
            "idx_logs_download_id",
            "idx_downloads_runnable",
            "idx_downloads_list",
        ] {
            let count: i64 = c
                .query_row(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name=?1",
                    params![index],
                    |r| r.get(0),
                )
                .unwrap();
            assert_eq!(count, 1, "índice {index} ausente");
        }
        // A consulta de logs recentes usa o índice (não varre a tabela).
        let mut stmt = c
            .prepare(
                "EXPLAIN QUERY PLAN SELECT ts,message FROM logs \
                 WHERE download_id=?1 ORDER BY id DESC LIMIT ?2",
            )
            .unwrap();
        let plan: Vec<String> = stmt
            .query_map(params!["a", 30], |r| r.get::<_, String>(3))
            .unwrap()
            .flatten()
            .collect();
        assert!(
            plan.iter().any(|line| line.contains("idx_logs_download_id")),
            "plano sem índice: {plan:?}"
        );
    }

    #[test]
    fn runnable_page_with_thousands_of_pending_ids() {
        // Regressão: pending/deleting como placeholders IN estourava o
        // limite de variáveis do SQLite e derrubava o tick inteiro.
        let db = temp_db("pending-many");
        let now = now_ms();
        let mut r = row("alvo", "QUEUED", 0);
        r.created_at_ms = now;
        db.insert_download(&r).unwrap();
        let pending: Vec<String> = (0..3000).map(|i| format!("pend-{i}")).collect();
        let mut pending = pending;
        pending.push("alvo".to_string());
        let deleting: Vec<String> = (0..3000).map(|i| format!("del-{i}")).collect();
        let page = db
            .next_runnable_page(10, now, None, true, &pending, &deleting)
            .unwrap();
        assert_eq!(page.len(), 1);
        assert_eq!(page[0].0.id, "alvo");
        // Temporárias limpas: tick seguinte sem pending não enxerga o alvo.
        let page = db.next_runnable_page(10, now, None, true, &[], &[]).unwrap();
        assert!(page.is_empty());
    }

    #[test]
    fn batch_maps_only_return_requested_ids() {
        // Mapas da listagem filtrados pela página: id fora da lista
        // não entra (antes varria logs/chunks de todos).
        let db = temp_db("batch-maps");
        for id in ["a", "b"] {
            db.insert_download(&row(id, "QUEUED", 0)).unwrap();
            db.log(id, &format!("log de {id}"));
            db.replace_chunks(
                id,
                &[ChunkInfo {
                    idx: 0,
                    start_bytes: 0,
                    end_bytes: 9,
                    done_bytes: 10,
                }],
            )
            .unwrap();
        }
        let ids = vec!["a".to_string()];
        let logs = db.recent_logs_map(30, &ids);
        assert!(logs["a"].contains("log de a"), "{logs:?}");
        assert!(!logs.contains_key("b"), "{logs:?}");
        let segments = db.segments_done_map(&ids);
        assert_eq!(segments.get("a"), Some(&1));
        assert!(!segments.contains_key("b"), "{segments:?}");
        assert!(db.recent_logs_map(30, &[]).is_empty());
        assert!(db.segments_done_map(&[]).is_empty());
    }

    #[test]
    fn index_missing_after_migration_is_recreated_on_open() {
        // Índice que falhou/apagado depois da migração volta na
        // próxima abertura, mesmo com user_version já em 1.
        let path = std::env::temp_dir().join(format!(
            "fluxdl-db-test-{}-index-retry.db",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        {
            let db = Db::open(&path).unwrap();
            let c = db.conn.lock().unwrap();
            c.execute_batch("DROP INDEX idx_downloads_runnable;").unwrap();
        }
        let db = Db::open(&path).unwrap();
        let c = db.conn.lock().unwrap();
        let count: i64 = c
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master \
                 WHERE type='index' AND name='idx_downloads_runnable'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(count, 1, "índice não foi retentado na abertura");
    }

    #[test]
    fn snapshot_has_no_secrets() {
        let db = temp_db("snapshot-redact");
        let mut r = row("a", "FAILED", 0);
        r.url = "https://user:senha@cdn.example.com/f.bin?token=abc123&v=2".to_string();
        r.headers_json =
            r#"{"Authorization":"Bearer abc","Cookie":"sid=1","Accept":"*/*"}"#.to_string();
        r.error = Some("rede: https://cdn.example.com/f?token=abc123".to_string());
        db.insert_download(&r).unwrap();
        db.log("a", "falhou com Authorization: Bearer abc");
        let snap = row_to_snapshot(&db.get("a").unwrap().unwrap(), &db);
        assert!(!snap.url.contains("abc123") && !snap.url.contains("senha"), "{}", snap.url);
        assert!(snap.url.contains("token=***"), "{}", snap.url);
        assert!(!snap.headers_json.contains("abc"), "{}", snap.headers_json);
        assert!(!snap.error.unwrap().contains("abc123"));
        assert!(!snap.log_text.contains("Bearer abc"), "{}", snap.log_text);
        // O DB continua com os valores reais (o motor precisa deles).
        assert!(db.get("a").unwrap().unwrap().url.contains("abc123"));
    }
}
