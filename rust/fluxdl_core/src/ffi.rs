//! Ponte UniFFI: objeto `Engine` + callback de progresso para o Kotlin.

use std::sync::Arc;

use crate::engine::{free_space_for_path_str, CoreEngine, ProgressSink};
use crate::model::{
    redact_secrets, ChunkInfo, CoreError, DownloadSnapshot, DownloadSpec, ErrorKind,
    ProbeOutcome, ProbeResult,
};

/// Erros exportados (mapeados como exceção selada no Kotlin).
/// O campo chama-se `msg`: `message` colidiria com `Throwable.message`
/// no código Kotlin gerado pelo UniFFI.
#[derive(uniffi::Error, Debug)]
pub enum EngineError {
    Io { code: String, msg: String },
    Http { code: String, msg: String },
    Invalid { code: String, msg: String },
    Database { code: String, msg: String },
    NotFound { code: String, msg: String },
    Conflict { code: String, msg: String },
}

impl std::fmt::Display for EngineError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            EngineError::Io { msg, .. }
            | EngineError::Http { msg, .. }
            | EngineError::Invalid { msg, .. }
            | EngineError::Database { msg, .. }
            | EngineError::NotFound { msg, .. }
            | EngineError::Conflict { msg, .. } => write!(f, "{msg}"),
        }
    }
}

impl std::error::Error for EngineError {}

/// Categoria vem do tipo (`CoreError.kind`), decidida na origem —
/// nenhuma classificação por substring da mensagem. A redação de
/// segredos continua como última linha de defesa (C2).
fn map_err(err: CoreError) -> EngineError {
    let msg = redact_secrets(&err.msg);
    let code = err.code().to_string();
    match err.kind {
        ErrorKind::Io => EngineError::Io { code, msg },
        ErrorKind::Http => EngineError::Http { code, msg },
        ErrorKind::Invalid => EngineError::Invalid { code, msg },
        ErrorKind::Database => EngineError::Database { code, msg },
        ErrorKind::NotFound => EngineError::NotFound { code, msg },
        ErrorKind::Conflict => EngineError::Conflict { code, msg },
    }
}

/// Callback do Kotlin: recebe fotografias (máx. 4/s por download).
#[uniffi::export(callback_interface)]
pub trait DownloadListener: Send + Sync {
    fn on_snapshot(&self, snapshot: DownloadSnapshot);
}

/// Callback do Kotlin para fornecer o Cookie (CookieManager) de uma URL do hop
/// durante o probe (inclui hosts finais de redirect, como um CDN).
#[uniffi::export(callback_interface)]
pub trait CookieProvider: Send + Sync {
    fn cookie_for_url(&self, url: String) -> Option<String>;
}

struct ListenerAdapter(Arc<dyn DownloadListener>);

impl ProgressSink for ListenerAdapter {
    fn on_snapshot(&self, snapshot: &DownloadSnapshot) {
        // Callback do Kotlin protegido (C5): exceção/panic do listener
        // nunca derruba o worker que emite o snapshot.
        let listener = self.0.clone();
        let snapshot = snapshot.clone();
        if std::panic::catch_unwind(std::panic::AssertUnwindSafe(move || {
            listener.on_snapshot(snapshot);
        }))
        .is_err()
        {
            // Sem o payload do panic: ele pode conter segredo.
            eprintln!("fluxdl: callback de snapshot falhou (panic contido)");
        }
    }
}

/// Fachada UniFFI sobre o `CoreEngine`.
#[derive(uniffi::Object)]
pub struct Engine {
    core: Arc<CoreEngine>,
}

#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new(
        db_path: String,
        listener: Box<dyn DownloadListener>,
    ) -> Result<Arc<Self>, EngineError> {
        let adapter: Arc<dyn ProgressSink> =
            Arc::new(ListenerAdapter(Arc::from(listener)));
        let core = CoreEngine::new(&db_path, Some(adapter)).map_err(map_err)?;
        Ok(Arc::new(Engine { core }))
    }

    pub fn add_download(
        &self,
        spec: crate::model::DownloadSpec,
        fd: i32,
    ) -> Result<String, EngineError> {
        let fd = if fd >= 0 { Some(fd) } else { None };
        self.core.add_download(spec, fd).map_err(map_err)
    }

    pub fn probe(&self, spec: crate::model::DownloadSpec) -> Result<ProbeResult, EngineError> {
        self.core.probe_spec(&spec).map_err(map_err)
    }

    pub fn probe_with_cookies(
        &self,
        spec: DownloadSpec,
        provider: Box<dyn CookieProvider>,
    ) -> ProbeOutcome {
        self.core
            .probe_spec_outcome_with_provider(&spec, Some(&*provider))
    }

    pub fn pause_download(&self, id: String) -> Result<(), EngineError> {
        self.core.pause_download(&id).map_err(map_err)
    }

    pub fn resume_download(&self, id: String, fd: i32) -> Result<(), EngineError> {
        let fd = if fd >= 0 { Some(fd) } else { None };
        self.core.resume_download(&id, fd).map_err(map_err)
    }

    pub fn cancel_download(&self, id: String) -> Result<(), EngineError> {
        self.core.cancel_download(&id).map_err(map_err)
    }

    pub fn retry_download(&self, id: String, fd: i32) -> Result<(), EngineError> {
        let fd = if fd >= 0 { Some(fd) } else { None };
        self.core.retry_download(&id, fd).map_err(map_err)
    }

    pub fn update_url(
        &self,
        id: String,
        new_url: String,
        fd: i32,
        start_paused: bool,
    ) -> Result<(), EngineError> {
        let fd = if fd >= 0 { Some(fd) } else { None };
        self.core
            .update_url(&id, &new_url, fd, start_paused)
            .map_err(map_err)
    }

    pub fn update_url_restart(
        &self,
        id: String,
        new_url: String,
        fd: i32,
        start_paused: bool,
    ) -> Result<(), EngineError> {
        let fd = if fd >= 0 { Some(fd) } else { None };
        self.core
            .update_url_restart(&id, &new_url, fd, start_paused)
            .map_err(map_err)
    }

    /// Bloqueia até o worker parar (ack, teto de 10 s no motor) antes de
    /// remover registro/arquivo: ao retornar Ok, nenhum byte mais é
    /// escrito e o Kotlin pode apagar o output com segurança. Chamar fora
    /// da thread de UI (o repositório já chama em Dispatchers.IO). Em
    /// timeout retorna erro sem apagar nada; repetir o delete depois.
    pub fn delete_download(&self, id: String, delete_file: bool) -> Result<(), EngineError> {
        self.core.delete_download(&id, delete_file).map_err(map_err)
    }

    pub fn list_downloads(&self) -> Vec<DownloadSnapshot> {
        self.core.list_downloads()
    }

    pub fn get_download(&self, id: String) -> Option<DownloadSnapshot> {
        self.core.get_download(&id)
    }

    pub fn chunk_map(&self, id: String) -> Vec<ChunkInfo> {
        self.core.chunk_map(&id)
    }

    pub fn set_limits(
        &self,
        max_concurrent: i32,
        global_speed_bps: i64,
        proxy: Option<String>,
    ) {
        self.core.set_limits(max_concurrent, global_speed_bps, proxy);
    }

    pub fn shutdown(&self) {
        self.core.shutdown();
    }
}

/// Espaço livre (bytes) no volume do caminho informado (-1 = desconhecido).
#[uniffi::export]
pub fn free_space_for_path(path: String) -> i64 {
    free_space_for_path_str(&path)
}
