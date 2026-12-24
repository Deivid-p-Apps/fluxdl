//! Motor de download: fila com prioridade, segmentos dinâmicos, retomada
//! validada, retry com espera exponencial, limites de velocidade e SHA-256.

use futures_util::{FutureExt, StreamExt};
use reqwest::header::{
    HeaderMap, HeaderName, HeaderValue, ACCEPT_RANGES, CONTENT_RANGE, ETAG, IF_RANGE,
    LAST_MODIFIED, LOCATION, RANGE, RETRY_AFTER,
};
use reqwest::{Client, Method, Proxy};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock, Weak};
use std::time::{Duration, Instant};
use tokio::runtime::{Handle, Runtime};
use tokio::sync::Notify;

use crate::db::{row_to_snapshot, row_to_snapshot_with, Db, DownloadRow, RunnableCursor};
use crate::ffi::CookieProvider;
use crate::model::{
    now_ms, redact_secrets, sanitize_file_name, status as st,
    url_contains_redacted_marker, ChunkInfo, DownloadSnapshot, DownloadSpec,
    CoreError, ProbeOutcome, ProbeResult,
};
use crate::ratelimit::{wait_cancelled, RateLimiter};
use crate::target::{SyncOutcome, Target};

/// Destino das fotografias de progresso (adaptado pela ponte UniFFI / testes).
pub trait ProgressSink: Send + Sync {
    fn on_snapshot(&self, snapshot: &DownloadSnapshot);
}

#[derive(Clone)]
struct Limits {
    max_concurrent: i32,
    global_bps: i64,
    proxy: Option<String>,
}

/// Validador da versão que o probe confirmou, para as requisições Range
/// (A4): `if_range` é o valor do header If-Range (ETag forte, ou
/// Last-Modified quando não há ETag forte — RFC 9110 §13.1.5 proíbe ETag
/// fraco no If-Range); `etag` é o ETag esperado, para detectar servidor
/// que ignora o If-Range e responde 206 de outra versão.
#[derive(Clone, Default)]
struct RangeValidator {
    if_range: Option<String>,
    etag: Option<String>,
}

/// Erro sentinela: a versão no servidor mudou no meio do download
/// (200 em resposta a If-Range, ou ETag divergente num 206). O
/// run_download reinicia limpo (re-probe + do zero), com teto de
/// reinícios — nunca mistura bytes de duas versões.
const VERSION_CHANGED: &str = "VERSION_CHANGED";

/// Teto de comprimento de URL aceita (C7): links assinados reais cabem
/// com folga; acima disso é abuso/erro de colagem, não download.
const MAX_URL_LEN: usize = 8192;

/// Teto de frequência do fdatasync que autoriza persistir progresso (A5):
/// no máximo ~4 syncs/s por arquivo, qualquer que seja o número de
/// conexões. Entre syncs o progresso vive só em memória; queda de energia
/// perde no máximo o que foi baixado nesse intervalo (rebaixado na
/// retomada), nunca corrompe.
const PROGRESS_SYNC_INTERVAL: Duration = Duration::from_millis(250);

/// Coalescência de escrita (ciclo 6): pedaços de rede acumulam em
/// memória por worker até este teto DURO e viram um único write_at;
/// pedaço grande com buffer vazio escreve direto, sem copiar para um
/// Vec do tamanho dele. Benchmark reproduzível em
/// `examples/bench_write_coalesce.rs` (256 MiB pré-alocados, 7 rodadas,
/// ordem alternada, page cache, sem fsync): nesta VM em 2026-12-22,
/// pedaços de 16 KiB levaram mediana de 97,2 ms/16.384 writes direto
/// contra 61,4 ms/2.048 writes coalescendo a 128 KiB. É medida de
/// syscall/cópia na VM, não promessa de ganho no aparelho. O done só
/// conta DEPOIS do write_at: buffer descartado (cancel/fatal) nunca
/// vira progresso persistido (A5 intacto). Memória: no máximo
/// 128 KiB de buffer por conexão ativa.
const WRITE_COALESCE_BYTES: usize = 128 * 1024;
/// Persistência/emit só são tentados a cada tanto escrito por worker:
/// o sync já é limitado a ~4/s por arquivo; tentar a cada 256 KiB por
/// worker era lock+relógio à toa em conexão rápida.
const FLUSH_CHECK_BYTES: i64 = 512 * 1024;
/// Divisão de cauda (ciclo 6): worker ocioso sem segmento livre divide
/// o segmento em andamento com maior restante, se sobrar pelo menos
/// isto e cada metade ficar com pelo menos metade disso. Abaixo disso
/// o custo de nova requisição/grade não compensa.
const TAIL_SPLIT_MIN_REMAINING: i64 = 4 * 1024 * 1024;
/// Teto de segmentos vivos por execução: grade inicial gigante (arquivo
/// de TB) não ganha divisão — o gargalo lá não é a cauda.
const TAIL_SPLIT_MAX_CHUNKS: usize = 2048;
/// Clientes HTTP compartilhados em cache (por proxy):
/// pool/TLS reusados entre downloads e probes. Teto pequeno com
/// despejo do menos recente: proxy trocado não acumula pool para sempre.
const CLIENT_CACHE_MAX: usize = 4;
/// Teto declarado de downloads simultâneos (alinhado à UI 1..=8):
/// simultâneos × conexões por item é o total de sockets do motor.
/// Slots livres nunca passam daqui, então a página do tick
/// (slots*4) tem no máximo 32 candidatos.
const MAX_CONCURRENT: i32 = 8;
/// Orçamento GLOBAL de conexões segmentadas simultâneas: sem ele,
/// 8 downloads × 32 conexões = 256 sockets (mais buffers de escrita
/// de 128 KiB por worker) disputando fd/memória/bateria. Workers
/// além do orçamento esperam ANTES de reivindicar segmento (não
/// seguram chunk parado) e acordam em cancel/fatal/conclusão.
const MAX_ACTIVE_SEGMENT_WORKERS: usize = 64;
/// Teto de segmentos da grade inicial: arquivo de 1 TB gerava
/// ~16 mil chunks (grade no DB, claim linear, mapa na UI). Com o
/// teto, o segmento cresce além de 64 MiB só quando necessário.
const MAX_PARTITION_CHUNKS: i64 = 4096;
/// Teto de candidatos examinados num tick (B5): a elegibilidade já
/// filtra sem-destino/excluindo no SQL, então isto só limita o dano
/// de uma fila gigante de itens que falham no claim/abertura — o
/// próximo tick continua DO CURSOR preservado entre ticks
/// (`tick_cursor`), então nem a cabeça que sempre falha esconde o
/// resto para sempre.
const TICK_MAX_EXAMINED: i32 = 512;

/// Política de retry (B4). Falhas consecutivas sem progresso real têm
/// teto curto; progresso real (retido no arquivo) zera o contador
/// consecutivo, mas NÃO o orçamento total da execução — servidor que
/// entrega migalhas e cai para sempre, ou responde faixas de 1 byte,
/// não mantém o download (nem o slot) vivo indefinidamente. Os
/// orçamentos são por execução (claim): pausar/retomar manualmente
/// concede orçamento novo, reinício por VERSION_CHANGED não.
const MAX_CONSECUTIVE_FAILURES: u32 = 5;
const MAX_TOTAL_FAILURES: u32 = 100;
const MAX_UNPRODUCTIVE_REQUESTS: u32 = 120;
/// Avanço retido a partir daqui é progresso real: zera as falhas
/// consecutivas. Abaixo disso é migalha — não reseta nada.
const MEANINGFUL_PROGRESS_BYTES: i64 = 64 * 1024;
/// Abaixo disso uma resposta bem-sucedida mas incompleta conta como
/// requisição improdutiva no orçamento anti-migalha.
const UNPRODUCTIVE_PROGRESS_BYTES: i64 = 16 * 1024;
const RETRY_BASE_DELAY: Duration = Duration::from_secs(1);
const RETRY_MAX_DELAY: Duration = Duration::from_secs(30);
/// Teto do Retry-After honrado: servidor pedindo horas não prende o
/// slot; esperamos no máximo isto e tentamos de novo (com jitter).
const RETRY_AFTER_CAP: Duration = Duration::from_secs(120);
/// Prefixo da mensagem de espera no snapshot (campo `message` já
/// existente — nenhuma mudança de FFI). Quem limpa confere o prefixo
/// para não apagar mensagem de outro evento.
const RETRY_WAIT_MESSAGE_PREFIX: &str = "aguardando para tentar de novo";

/// Erro de uma tentativa de download/probe, já classificado para a
/// política de retry: permanente falha na hora, transitório espera
/// (Retry-After quando o servidor mandou), sentinela é fluxo de
/// controle dos ciclos anteriores (VERSION_CHANGED/RANGE_IGNORED).
enum AttemptError {
    /// Fatal carrega o CoreError inteiro: a categoria da origem
    /// (io/http/invalid) sobrevive até o error_code persistido —
    /// erro de escrita/disco não grava mais "http" (auditoria).
    Fatal(CoreError),
    Retryable {
        message: String,
        kind: crate::model::ErrorKind,
        retry_after: Option<Duration>,
        /// 429/503: o servidor está limitando/sobrecarregado — a
        /// espera calculada vira cooldown compartilhado do download
        /// inteiro, mesmo sem Retry-After. Flag estrutural, nunca
        /// inferida da mensagem.
        shared_cooldown: bool,
    },
    Sentinel(String),
}

impl AttemptError {
    fn retryable(message: String) -> Self {
        Self::retryable_kind(message, crate::model::ErrorKind::Http)
    }

    fn retryable_kind(message: String, kind: crate::model::ErrorKind) -> Self {
        AttemptError::Retryable {
            message,
            kind,
            retry_after: None,
            shared_cooldown: false,
        }
    }

    fn http(status: reqwest::StatusCode, headers: &HeaderMap) -> Self {
        let code = status.as_u16();
        if is_fatal_http_code(code) {
            AttemptError::Fatal(CoreError::http(format!("HTTP {code}")))
        } else {
            AttemptError::Retryable {
                message: format!("HTTP {code}"),
                kind: crate::model::ErrorKind::Http,
                retry_after: retry_after_from_headers(headers),
                shared_cooldown: matches!(code, 429 | 503),
            }
        }
    }

    fn kind(&self) -> crate::model::ErrorKind {
        match self {
            AttemptError::Fatal(e) => e.kind,
            AttemptError::Retryable { kind, .. } => *kind,
            AttemptError::Sentinel(_) => crate::model::ErrorKind::Http,
        }
    }

    fn code(&self) -> &'static str {
        self.kind().code()
    }

    fn message(&self) -> &str {
        match self {
            AttemptError::Fatal(e) => &e.msg,
            AttemptError::Retryable { message: m, .. }
            | AttemptError::Sentinel(m) => m,
        }
    }
}

/// Contador de falhas consecutivas de um laço de retry (um por
/// segmento, um no single, um no probe). O orçamento total e o
/// anti-migalha vivem no TaskCtl, compartilhados pela execução.
#[derive(Default)]
struct RetryState {
    consecutive: u32,
}

struct ChunkState {
    idx: i32,
    start: i64,
    /// Fim inclusivo. Atômico porque a divisão de cauda ENCURTA o
    /// segmento em andamento: o dono relê o fim a cada pedaço e para
    /// de escrever/contar além do novo fim; a metade final vira um
    /// segmento novo para o worker ocioso.
    end: AtomicI64,
    done: AtomicI64,
    running: Mutex<bool>,
    /// Serializa "contar bytes escritos" do dono com "encurtar o fim"
    /// do divisor: sem ele, o divisor leria um done velho e cortaria
    /// abaixo de bytes já contados (sobreposição contada em dobro).
    /// Segurado só na contabilidade, nunca durante o write_at.
    account_lock: Mutex<()>,
}

impl ChunkState {
    fn end(&self) -> i64 {
        self.end.load(Ordering::Relaxed)
    }
    fn len(&self) -> i64 {
        self.end() - self.start + 1
    }
    fn remaining(&self) -> i64 {
        (self.len() - self.done.load(Ordering::Relaxed)).max(0)
    }
    fn is_done(&self) -> bool {
        self.done.load(Ordering::Relaxed) >= self.len()
    }
}

/// Lock tolerante a poison: panic de worker segurando um destes
/// locks envenena o Mutex; quem sobrevive (pai aguardando handles,
/// outros workers, guard de claim, UI no poll de Detalhes, tick
/// pós-claim) precisa ler/escrever mesmo assim para registrar o
/// erro e parar — `unwrap()` aqui transformava o panic de um filho
/// em panic do pai/sobreviventes/UI (B5 rodada 4, B6a rodada 5:
/// varredura de TODOS os locks de produção do motor).
///
/// Por que recuperar é seguro em cada família (análise da rodada 5,
/// não troca mecânica):
/// - Escalares/Option de atribuição única (`retry_not_before`,
///   `last_emit`, `tick_cursor`, `ctl.target`, `ctl.chunks`,
///   `running`, `split_lock`/`account_lock`/`done_lock`/`lifecycle`
///   como `Mutex<()>`): panic segurando-os não deixa valor
///   meio-escrito — a atribuição ou aconteceu ou não; no pior caso
///   lê-se o valor anterior (cooldown velho, grade velha), que os
///   caminhos seguintes já toleram. `lifecycle_lock` interrompido
///   no meio de resume/update/delete: o que vale é o estado já
///   commitado no DB e as transições condicionais; travar para
///   sempre com `unwrap()` seria estritamente pior.
/// - Coleções (`tasks`, `pending_targets`, `deleting`, `clients`,
///   grade `states`): cada operação sob o lock é um insert/remove/
///   get/clear único (alocação que falha aborta o processo, não
///   unwind) ou leitura com closure trivial/`is_stale_path` (só
///   metadata). Panic ali deixa a coleção como estava antes da
///   operação — consistente. `clients`: remove+push de reordenação
///   pode, no limite, perder a entrada do cache (recria na próxima).
/// - `meter`: três atribuições sequenciais sem ponto de panic entre
///   elas; mesmo um trio meio-atualizado só erra a velocidade de um
///   snapshot e se corrige na janela seguinte (>= 0,8 s).
/// - `limits`: três atribuições sem panic entre elas; pior caso é
///   mistura de limites velho/novo por um tick.
/// - `runtime`: `take()`/leitura de handle; panic no
///   `shutdown_background` já encontra `None` — consistente.
/// - Contador de conexões: geração+contagem sob o mesmo lock (ver
///   `ConnCounter`); recuperar não ressuscita contagem velha.
/// Fora daqui: `Db::conn()` tem recuperação própria com ROLLBACK
/// (B6b, db.rs), `RateLimiter::next_ns` e `Target::last_sync`
/// recuperam nos seus módulos. `tick_lock` é do Tokio (sem poison).
/// Locks em código de teste seguem `unwrap()`: poison ali é falha
/// do teste, e deve aparecer como falha.
fn lock_recover<'a, T>(mutex: &'a Mutex<T>) -> MutexGuard<'a, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Açúcar para `lock_recover(&mutex)` nos pontos de chamada:
/// `mutex.lock_recover()` deixa a varredura de poison auditável por
/// grep (nenhum `.lock().unwrap()` de produção resta no motor).
trait LockRecover<T> {
    fn lock_recover(&self) -> MutexGuard<'_, T>;
}

impl<T> LockRecover<T> for Mutex<T> {
    fn lock_recover(&self) -> MutexGuard<'_, T> {
        lock_recover(self)
    }
}

/// Posse de um segmento reivindicado por um worker segmentado.
/// O Drop libera `running` e o contador de conexões em QUALQUER
/// saída — sucesso, erro, cancel e panic com unwind. Sem ele, o
/// reset manual após `download_chunk` era pulado no unwind: o chunk
/// ficava `running=true` para sempre, nenhum sobrevivente podia
/// reivindicá-lo, a cauda não dividia abaixo de 4 MiB e o worker
/// vivo dormia na espera de cauda até pausa manual (B5).
struct ChunkClaimGuard {
    chunk: Arc<ChunkState>,
    ctl: Arc<TaskCtl>,
    /// Geração do contador no claim: se uma fase/execução nova já
    /// zerou o contador (abort do pai é assíncrono — este Drop pode
    /// rodar DEPOIS de a nova execução reivindicar conexões),
    /// decrementar roubaria uma conexão da contagem nova e o
    /// snapshot subcontaria. Geração velha = não decrementa.
    conn_generation: u64,
}

impl ChunkClaimGuard {
    fn new(chunk: Arc<ChunkState>, ctl: Arc<TaskCtl>) -> Self {
        let conn_generation = ctl.conn_claim();
        ChunkClaimGuard {
            chunk,
            ctl,
            conn_generation,
        }
    }
}

impl Drop for ChunkClaimGuard {
    fn drop(&mut self) {
        *lock_recover(&self.chunk.running) = false;
        self.ctl.conn_release(self.conn_generation);
    }
}

/// Gancho SÓ de teste (B5): id do download cujo worker segmentado
/// de índice 1 é forçado a panicar após reivindicar um chunk,
/// segurando o lock de `first_error` (o agravante do poison).
/// Escopado por id (rodada 5): testes rodam em paralelo no mesmo
/// processo e um global por índice contaminaria qualquer outro
/// download segmentado vivo durante o teste; por id, só o download
/// do próprio teste panica. O teste arma/desarma via guard Drop,
/// então nem um panic do `block_on` deixa o gancho ligado. Não
/// existe no binário de produção (`cfg(test)`).
#[cfg(test)]
static TEST_PANIC_DOWNLOAD: Mutex<Option<String>> = Mutex::new(None);

/// Conexões ativas exibidas no snapshot, com geração. O abort de
/// worker filho é assíncrono: o `ChunkClaimGuard` de uma execução
/// abortada pode dropar DEPOIS de a execução seguinte do mesmo ctl
/// já ter reivindicado conexões — decrementar aí roubaria da
/// contagem nova (snapshot subcontando). Geração+contagem sob um
/// lock só (claim/drop/snapshot, nunca por byte): reset de fase/
/// execução sobe a geração e zera; release de geração velha é
/// ignorado. Sem a corrida check→decrement de dois atômicos.
#[derive(Default)]
struct ConnCounter {
    generation: u64,
    active: i32,
}

struct TaskCtl {
    cancel: AtomicBool,
    /// Acorda quem dorme esperando (sono, stream, rate limiter) quando
    /// `cancel` liga — sem polling (B3).
    cancel_notify: Notify,
    running: AtomicBool,
    /// Ack de término do worker para o delete aguardar (B2): sinalizado em
    /// toda transição running true -> false.
    done_cv: Condvar,
    done_lock: Mutex<()>,
    downloaded: AtomicI64,
    active_conns: Mutex<ConnCounter>,
    last_emit: Mutex<Instant>,
    meter: Mutex<(Instant, i64, f64)>,
    chunks: Mutex<Option<Arc<Mutex<Vec<Arc<ChunkState>>>>>>,
    target: Mutex<Option<Arc<Target>>>,
    /// Último reinício por VERSION_CHANGED roda sem If-Range: servidor que
    /// responde 200 a Range+If-Range sem ter mudado (ignora os dois) cai
    /// no fallback single em vez de falhar. Limpo a cada claim (clear_cancel).
    suppress_if_range: AtomicBool,
    /// Destino por caminho foi apagado/substituído e reaberto: o progresso
    /// persistido não tem lastro no arquivo novo (nem a parte dentro do
    /// tamanho dele — pode ser lixo de outro arquivo). O próximo
    /// run_inner consome a marca e recomeça do zero.
    target_replaced: AtomicBool,
    /// Orçamento total de falhas transitórias da execução (B4):
    /// progresso real zera o contador consecutivo do laço, nunca este.
    retry_total_failures: AtomicU64,
    /// Requisições bem-sucedidas mas improdutivas (faixa de migalha)
    /// da execução: teto anti-loop de progresso mínimo.
    retry_unproductive: AtomicU64,
    /// Quantos laços estão esperando retry agora (mensagem do
    /// snapshot é posta pelo primeiro e limpa pelo último).
    retry_waiters: AtomicU64,
    /// A mensagem de espera já está no snapshot (posse entre
    /// workers: quem põe é o primeiro a esperar >= 1 s).
    retry_message_shown: AtomicBool,
    /// Cooldown compartilhado de 429/503: nenhum worker deste
    /// download pede de novo antes deste instante, mesmo os que não
    /// receberam o 429 — não martelar servidor limitando.
    retry_not_before: Mutex<Option<Instant>>,
    /// Erro fatal em um worker para os outros sem cancelar o
    /// download inteiro (cancel impediria a transição FAILED).
    fatal_stop: AtomicBool,
    fatal_notify: Notify,
    /// Serializa só quem divide cauda: permite soltar o lock da grade
    /// durante a transação SQLite sem dois divisores disputarem idx/
    /// candidato. Workers comuns não passam por este lock.
    split_lock: Mutex<()>,
}

impl TaskCtl {
    fn new(downloaded: i64) -> Self {
        TaskCtl {
            cancel: AtomicBool::new(false),
            cancel_notify: Notify::new(),
            running: AtomicBool::new(false),
            done_cv: Condvar::new(),
            done_lock: Mutex::new(()),
            downloaded: AtomicI64::new(downloaded),
            active_conns: Mutex::new(ConnCounter::default()),
            // checked_sub: `Instant::now() - 300ms` panica num boot
            // com menos de 300 ms de relógio monotônico — e dentro
            // do `or_insert_with` do ctl_for isso envenenaria o
            // lock de `tasks` (recuperável, mas evitável).
            last_emit: Mutex::new(
                Instant::now()
                    .checked_sub(Duration::from_millis(300))
                    .unwrap_or_else(Instant::now),
            ),
            meter: Mutex::new((Instant::now(), downloaded, 0.0)),
            chunks: Mutex::new(None),
            target: Mutex::new(None),
            suppress_if_range: AtomicBool::new(false),
            target_replaced: AtomicBool::new(false),
            retry_total_failures: AtomicU64::new(0),
            retry_unproductive: AtomicU64::new(0),
            retry_waiters: AtomicU64::new(0),
            retry_message_shown: AtomicBool::new(false),
            retry_not_before: Mutex::new(None),
            fatal_stop: AtomicBool::new(false),
            fatal_notify: Notify::new(),
            split_lock: Mutex::new(()),
        }
    }

    /// Reivindica uma conexão no snapshot; devolve a geração para o
    /// release casar (ver `ConnCounter`).
    fn conn_claim(&self) -> u64 {
        let mut counter = self.active_conns.lock_recover();
        counter.active += 1;
        counter.generation
    }

    /// Solta uma conexão reivindicada — só se a geração ainda é a
    /// corrente; guard de fase/execução abortada dropando tarde não
    /// decrementa a contagem nova. Saturado em 0 por cinto.
    fn conn_release(&self, generation: u64) {
        let mut counter = self.active_conns.lock_recover();
        if counter.generation == generation {
            counter.active = (counter.active - 1).max(0);
        }
    }

    /// Fronteira de fase/execução: zera a contagem e invalida os
    /// guards ainda vivos da fase anterior (abort assíncrono).
    fn conn_reset(&self) {
        let mut counter = self.active_conns.lock_recover();
        counter.generation = counter.generation.wrapping_add(1);
        counter.active = 0;
    }

    /// Modo single: uma conexão só, em geração nova (invalida guard
    /// segmentado tardio da fase anterior). Devolve a geração para
    /// o fechamento casar — um single velho terminando depois de a
    /// fase nova começar não zera a contagem dela.
    fn conn_set_single(&self) -> u64 {
        let mut counter = self.active_conns.lock_recover();
        counter.generation = counter.generation.wrapping_add(1);
        counter.active = 1;
        counter.generation
    }

    fn conn_clear_single(&self, generation: u64) {
        let mut counter = self.active_conns.lock_recover();
        if counter.generation == generation {
            counter.active = 0;
        }
    }

    fn conn_active(&self) -> i32 {
        self.active_conns.lock_recover().active
    }

    /// Liga o cancelamento e acorda todos os esperadores na hora.
    fn request_cancel(&self) {
        self.cancel.store(true, Ordering::Relaxed);
        self.cancel_notify.notify_waiters();
    }

    fn clear_cancel(&self) {
        self.cancel.store(false, Ordering::Relaxed);
        self.suppress_if_range.store(false, Ordering::Relaxed);
        // Execução nova (claim): orçamento de retry novo. Reinício
        // por VERSION_CHANGED não passa por aqui — o orçamento dele
        // continua o da execução que já estava rodando.
        self.retry_total_failures.store(0, Ordering::Relaxed);
        self.retry_unproductive.store(0, Ordering::Relaxed);
        self.retry_waiters.store(0, Ordering::Relaxed);
        self.retry_message_shown.store(false, Ordering::Relaxed);
        *self.retry_not_before.lock_recover() = None;
        self.fatal_stop.store(false, Ordering::Relaxed);
        // Execução nova: guard de conexão da execução anterior
        // (abort assíncrono) dropando tarde não decrementa a nova.
        self.conn_reset();
    }

    /// Registra uma falha transitória no orçamento total da
    /// execução. False quando o teto estourou: quem chama falha de
    /// vez com a mensagem honesta, sem nova espera.
    fn note_total_failure(&self) -> bool {
        self.retry_total_failures.fetch_add(1, Ordering::Relaxed) < MAX_TOTAL_FAILURES as u64
    }

    /// Registra uma requisição improdutiva (sucesso de migalha).
    /// False quando o teto anti-migalha estourou.
    fn note_unproductive(&self) -> bool {
        self.retry_unproductive.fetch_add(1, Ordering::Relaxed)
            < MAX_UNPRODUCTIVE_REQUESTS as u64
    }

    /// Empurra o cooldown compartilhado (429/503) para pelo menos
    /// `delay` a partir de agora; nunca encurta um já maior.
    fn push_retry_cooldown(&self, delay: Duration) {
        let until = Instant::now() + delay;
        let mut slot = self.retry_not_before.lock_recover();
        if slot.is_none_or(|current| until > current) {
            *slot = Some(until);
        }
    }

    fn retry_cooldown_remaining(&self) -> Option<Duration> {
        let slot = self.retry_not_before.lock_recover();
        slot.and_then(|until| until.checked_duration_since(Instant::now()))
            .filter(|d| !d.is_zero())
    }

    fn request_fatal_stop(&self) {
        self.fatal_stop.store(true, Ordering::Relaxed);
        self.fatal_notify.notify_waiters();
    }

    async fn wait_fatal_stop(&self) {
        // Mesmo padrão do wait_cancelled: confere a flag antes e
        // depois de registrar o interesse, sem perder o notify.
        loop {
            if self.fatal_stop.load(Ordering::Relaxed) {
                return;
            }
            let notified = self.fatal_notify.notified();
            tokio::pin!(notified);
            if notified.as_mut().enable() {
                continue;
            }
            if self.fatal_stop.load(Ordering::Relaxed) {
                return;
            }
            notified.await;
        }
    }

    fn cancelled(&self) -> bool {
        self.cancel.load(Ordering::Relaxed)
    }

    async fn wait_cancelled(&self) {
        wait_cancelled(&self.cancel, &self.cancel_notify).await
    }

    /// Marca o worker como parado e acorda quem aguarda o ack (delete).
    /// Tolerante a poison: roda também no Drop durante unwind de panic,
    /// onde um segundo panic abortaria o processo.
    fn mark_stopped(&self) {
        self.running.store(false, Ordering::Relaxed);
        let _guard = self.done_lock.lock_recover();
        self.done_cv.notify_all();
    }

    /// Aguarda (thread síncrona do FFI) o worker terminar, com teto.
    /// True se parou; false se o teto estourou com o worker ainda vivo.
    fn wait_stopped(&self, timeout: Duration) -> bool {
        let deadline = Instant::now() + timeout;
        let mut guard = self.done_lock.lock_recover();
        while self.running.load(Ordering::Relaxed) {
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return false;
            }
            // Fatias curtas como cinto de segurança: mesmo se um notify se
            // perder, o ack é percebido em no máximo 100 ms.
            let slice = remaining.min(Duration::from_millis(100));
            let (g, _) = self
                .done_cv
                .wait_timeout(guard, slice)
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            guard = g;
        }
        true
    }
}

/// Guard de término do worker: garante o ack (`mark_stopped`) e a chamada
/// do tick em QUALQUER saída de `run_download` — retorno normal, erro ou
/// panic com unwind. Sem ele, um panic no worker deixava `running=true`
/// para sempre: o delete esperava o teto inteiro e o slot nunca liberava.
struct WorkerStopGuard {
    ctl: Arc<TaskCtl>,
    on_stop: Option<Box<dyn FnOnce() + Send>>,
}

impl WorkerStopGuard {
    fn new(ctl: Arc<TaskCtl>, on_stop: impl FnOnce() + Send + 'static) -> Self {
        WorkerStopGuard {
            ctl,
            on_stop: Some(Box::new(on_stop)),
        }
    }
}

impl Drop for WorkerStopGuard {
    fn drop(&mut self) {
        // Geração nova: filho abortado dropando o guard depois
        // (abort assíncrono) não decrementa a execução seguinte.
        self.ctl.conn_reset();
        self.ctl.mark_stopped();
        if let Some(on_stop) = self.on_stop.take() {
            on_stop();
        }
    }
}

pub struct CoreEngine {
    db: Db,
    sink: Option<Arc<dyn ProgressSink>>,
    runtime: Mutex<Option<Runtime>>,
    stopped: AtomicBool,
    tasks: Mutex<HashMap<String, Arc<TaskCtl>>>,
    pending_targets: Mutex<HashMap<String, Arc<Target>>>,
    limits: Mutex<Limits>,
    global_limiter: Arc<RateLimiter>,
    /// Serializa o tick: dois ticks simultâneos não podem contar os mesmos
    /// slots livres e claimar downloads além do limite de simultâneos.
    tick_lock: tokio::sync::Mutex<()>,
    /// Tick já enfileirado aguardando o tick_lock: spawn_tick
    /// coalesce em vez de acumular tarefas (hammer de
    /// resume/update_url criava uma fila de ticks disputando DB e
    /// runtime com o worker que o delete aguarda no ack).
    tick_queued: AtomicBool,
    /// Cursor da fila preservado ENTRE ticks quando o teto de
    /// examinados (TICK_MAX_EXAMINED) é atingido: sem isto, cada tick
    /// recomeçava do topo e uma cabeça de 512 itens que sempre falham
    /// no claim/abertura escondia o resto da fila para sempre. Ao
    /// esgotar a fila (ou encher os slots), volta a None e o próximo
    /// tick recomeça pela prioridade.
    tick_cursor: Mutex<Option<RunnableCursor>>,
    /// Tombstones de exclusão em andamento: o delete marca o id ANTES de
    /// esperar o ack e só limpa depois de remover a linha. Resume/
    /// update_url/tick respeitam a marca, então nenhum worker novo nasce
    /// escrevendo enquanto o delete remove registro/arquivo. Ids nunca são
    /// reutilizados (`new_id`), então o conjunto dispensa geração.
    deleting: Mutex<HashSet<String>>,
    /// Serializa o trecho crítico marcar-tombstone × checar-e-reenfileirar:
    /// sem ele, um resume poderia checar o tombstone (ausente), o delete
    /// marcar e transicionar, e o resume gravar QUEUED por cima depois.
    /// Nunca segurado durante espera de ack nem chamada async.
    lifecycle_lock: Mutex<()>,
    counter: AtomicU64,
    /// Cache de clientes HTTP compartilhados (ciclo 6): chave = proxy
    /// normalizado. O cliente NÃO carrega header nem
    /// cookie de download nenhum — credenciais vão por requisição no
    /// send_following, com a allowlist cross-host do ciclo 5; o que se
    /// compartilha é só pool de conexões e sessão TLS. Ordem = uso
    /// recente (último = mais recente), despejo pela frente.
    clients: Mutex<Vec<(Option<String>, Arc<Client>)>>,
    /// Permissões do orçamento global de workers segmentados.
    segment_permits: Arc<tokio::sync::Semaphore>,
    self_weak: OnceLock<Weak<CoreEngine>>,
}

impl Drop for CoreEngine {
    fn drop(&mut self) {
        // Não pode derrubar Runtime sincronamente se o último Arc cair dentro
        // de um contexto async (ex.: fim de um #[tokio::test]): shutdown_background
        // não bloqueia e é seguro em qualquer contexto. Idempotente com shutdown().
        self.stopped.store(true, Ordering::Relaxed);
        for ctl in self.tasks.lock_recover().values() {
            ctl.request_cancel();
        }
        self.clients.lock_recover().clear();
        if let Some(rt) = self.runtime.lock_recover().take() {
            rt.shutdown_background();
        }
    }
}

impl CoreEngine {
    pub fn new(db_path: &str, sink: Option<Arc<dyn ProgressSink>>) -> Result<Arc<Self>, CoreError> {
        let db = Db::open(std::path::Path::new(db_path))?;
        // Um processo que morreu no meio: DOWNLOADING volta para a fila.
        if let Ok(rows) = db.list() {
            for r in &rows {
                if r.status == st::DOWNLOADING || r.status == st::VERIFYING {
                    let _ = db.set_fields(
                        &r.id,
                        Some(st::QUEUED),
                        None, None, None, None, None, None, None, None, None, None,
                    );
                }
            }
        }
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .enable_all()
            .build()
            .map_err(|e| CoreError::io(format!("runtime tokio: {e}")))?;
        let engine = Arc::new(CoreEngine {
            db,
            sink,
            runtime: Mutex::new(Some(runtime)),
            stopped: AtomicBool::new(false),
            tasks: Mutex::new(HashMap::new()),
            pending_targets: Mutex::new(HashMap::new()),
            limits: Mutex::new(Limits {
                max_concurrent: 3,
                global_bps: 0,
                proxy: None,
            }),
            global_limiter: Arc::new(RateLimiter::new(0)),
            tick_lock: tokio::sync::Mutex::new(()),
            tick_queued: AtomicBool::new(false),
            tick_cursor: Mutex::new(None),
            deleting: Mutex::new(HashSet::new()),
            lifecycle_lock: Mutex::new(()),
            counter: AtomicU64::new(0),
            clients: Mutex::new(Vec::new()),
            segment_permits: Arc::new(tokio::sync::Semaphore::new(
                MAX_ACTIVE_SEGMENT_WORKERS,
            )),
            self_weak: OnceLock::new(),
        });
        let _ = engine.self_weak.set(Arc::downgrade(&engine));
        // Agendador: usa Weak para não formar ciclo com o runtime; para quando
        // o engine é encerrado (shutdown) ou não há mais referências fortes.
        if let (Some(handle), Some(weak)) =
            (engine.runtime_handle(), engine.self_weak.get().cloned())
        {
            handle.spawn(async move {
                loop {
                    tokio::time::sleep(Duration::from_millis(400)).await;
                    let me = match weak.upgrade() {
                        Some(me) => me,
                        None => break,
                    };
                    if me.stopped.load(Ordering::Relaxed) {
                        break;
                    }
                    // Panic num tick (ex.: no fill das tabelas
                    // temporárias do DB, B6b) não pode matar o
                    // agendador para sempre: sem ele nenhum download
                    // é claimado de novo na sessão. O tick seguinte
                    // reexamina a fila (cursor perdido só recomeça
                    // do topo); locks envenenados se recuperam
                    // (lock_recover / Db::conn com ROLLBACK).
                    // Residual honesto: panic entre o CAS de
                    // `running` e o spawn do worker deixaria aquele
                    // ctl marcado rodando sem worker — o delete
                    // estouraria o teto do ack; fechar isso pede
                    // guard de claim no tick, fora desta rodada.
                    if std::panic::AssertUnwindSafe(me.tick())
                        .catch_unwind()
                        .await
                        .is_err()
                    {
                        eprintln!("tick: panic capturado; agendador segue");
                    }
                }
            });
        }
        Ok(engine)
    }

    fn me(&self) -> Option<Arc<Self>> {
        self.self_weak.get().and_then(|w| w.upgrade())
    }

    fn runtime_handle(&self) -> Option<Handle> {
        if self.stopped.load(Ordering::Relaxed) {
            return None;
        }
        self.runtime
            .lock_recover()
            .as_ref()
            .map(|rt| rt.handle().clone())
    }

    /// Cliente HTTP compartilhado por proxy: reusa pool de conexões e
    /// TLS entre probe e download (e entre downloads) com a mesma
    /// configuração, em vez de pagar handshake novo a cada um. Seguro
    /// entre downloads porque nenhum header/cookie mora no cliente —
    /// tudo vai por requisição (send_following + allowlist do ciclo 5)
    /// e o jar é por download. Proxy diferente = cliente diferente
    /// (nunca vaza rota de um download para outro). O timeout total
    /// curto do probe vai por requisição, não no cliente. Erro de
    /// construção (proxy inválido) não entra no cache.
    fn shared_client(&self, proxy: Option<&str>) -> Result<Arc<Client>, CoreError> {
        let key = proxy
            .map(|p| p.trim().to_string())
            .filter(|p| !p.is_empty());
        {
            let mut cache = self.clients.lock_recover();
            if let Some(pos) = cache.iter().position(|(k, _)| *k == key) {
                let entry = cache.remove(pos);
                let client = entry.1.clone();
                cache.push(entry);
                return Ok(client);
            }
        }
        // Construir fora do lock: build_client pode demorar (TLS) e não
        // pode segurar quem só quer reusar. Corrida de dois builds para
        // a mesma chave é inofensiva: o segundo a chegar reusa o que já
        // entrou e descarta o seu.
        let built = Arc::new(build_client(key.as_deref())?);
        let mut cache = self.clients.lock_recover();
        if let Some((_, existing)) = cache.iter().find(|(k, _)| *k == key) {
            return Ok(existing.clone());
        }
        cache.push((key, built.clone()));
        while cache.len() > CLIENT_CACHE_MAX {
            cache.remove(0);
        }
        Ok(built)
    }

    fn spawn_tick(&self) {
        if self
            .tick_queued
            .compare_exchange(false, true, Ordering::Relaxed, Ordering::Relaxed)
            .is_err()
        {
            // Já há tick enfileirado: ele enxerga o estado novo ao
            // rodar. Quem spawnar durante a execução dele enfileira
            // outro (a marca cai antes do tick começar).
            return;
        }
        if let (Some(handle), Some(me)) = (self.runtime_handle(), self.me()) {
            handle.spawn(async move {
                me.tick_queued.store(false, Ordering::Relaxed);
                if !me.stopped.load(Ordering::Relaxed) {
                    me.tick().await;
                }
            });
        } else {
            self.tick_queued.store(false, Ordering::Relaxed);
        }
    }

    // ---------- fotografias / progresso ----------

    fn ctl_for(&self, id: &str, downloaded: i64) -> Arc<TaskCtl> {
        let mut map = self.tasks.lock_recover();
        map.entry(id.to_string())
            .or_insert_with(|| Arc::new(TaskCtl::new(downloaded)))
            .clone()
    }

    fn snapshot_for(&self, id: &str) -> Option<DownloadSnapshot> {
        let row = self.db.get(id).ok()??;
        Some(self.snapshot_for_row(row_to_snapshot(&row, &self.db)))
    }

    /// Sobrepõe velocidade/conexões vivas do ctl numa fotografia já
    /// montada (individual ou em lote, sem reconsultar o DB por item).
    fn snapshot_for_row(&self, mut snap: DownloadSnapshot) -> DownloadSnapshot {
        let id = snap.id.clone();
        let id = id.as_str();
        if let Some(ctl) = self.tasks.lock_recover().get(id).cloned() {
            let dl = ctl.downloaded.load(Ordering::Relaxed);
            if dl > snap.downloaded_bytes {
                snap.downloaded_bytes = dl;
            }
            // Velocidade por janela deslizante simples (última medição >= 0,8 s).
            let mut meter = ctl.meter.lock_recover();
            let now = Instant::now();
            let elapsed = now.duration_since(meter.0).as_secs_f64();
            if elapsed >= 0.8 {
                let delta = (snap.downloaded_bytes - meter.1).max(0) as f64;
                meter.2 = delta / elapsed;
                meter.0 = now;
                meter.1 = snap.downloaded_bytes;
            }
            snap.speed_bps = meter.2 as i64;
            snap.connections_active = ctl.conn_active();
            drop(meter);
        }
        if snap.speed_bps > 0 && snap.total_bytes > snap.downloaded_bytes {
            snap.eta_seconds =
                (snap.total_bytes - snap.downloaded_bytes) / snap.speed_bps.max(1);
        }
        snap
    }

    fn emit_force(&self, id: &str) {
        // Sem sink não há quem receba: snapshot_for consultaria o DB
        // à toa em todo evento (contenção no caminho do worker/ack).
        let Some(sink) = &self.sink else { return };
        if let Some(snap) = self.snapshot_for(id) {
            sink.on_snapshot(&snap);
        }
    }

    /// No máximo 4 atualizações por segundo por item.
    fn emit_throttled(&self, ctl: &TaskCtl, id: &str) {
        if self.sink.is_none() {
            return;
        }
        {
            let mut last = ctl.last_emit.lock_recover();
            if last.elapsed() < Duration::from_millis(250) {
                return;
            }
            *last = Instant::now();
        }
        self.emit_force(id);
    }

    /// Espera de retry cancelável com mensagem honesta no snapshot
    /// (campo `message`, sem mudança de FFI): a UI mostra que está
    /// aguardando e por quanto tempo, em vez de parecer travada.
    /// Vários workers esperando: o primeiro põe a mensagem, o
    /// último limpa — e só limpa se ela ainda for a de espera.
    /// Retorna false se cancelado ou se um erro fatal parou a
    /// execução enquanto esperava (quem chama sai sem pedir de novo).
    async fn wait_retry(&self, id: &str, ctl: &TaskCtl, delay: Duration, reason: &str) -> bool {
        if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
            return false;
        }
        if delay.is_zero() {
            return true;
        }
        ctl.retry_waiters.fetch_add(1, Ordering::Relaxed);
        // Espera sub-segundo (freio anti-flood) não vira mensagem nem
        // log: seria escrita no DB a cada faixa curta.
        if delay >= Duration::from_secs(1)
            && !ctl.retry_message_shown.swap(true, Ordering::Relaxed)
        {
            let secs = delay.as_secs_f64().ceil() as u64;
            let msg = format!(
                "{RETRY_WAIT_MESSAGE_PREFIX} em {secs}s ({reason})"
            );
            let _ = self.db.set_fields(
                id, None, None, None, None, None, None, None,
                Some(Some(msg)), None, None, None,
            );
            self.db.log(
                id,
                &format!("{reason}; aguardando {secs}s para tentar de novo"),
            );
            self.emit_force(id);
        }
        tokio::select! {
            _ = ctl.wait_cancelled() => {}
            _ = ctl.wait_fatal_stop() => {}
            _ = tokio::time::sleep(delay) => {}
        }
        let last = ctl.retry_waiters.fetch_sub(1, Ordering::Relaxed) == 1;
        if last && ctl.retry_message_shown.swap(false, Ordering::Relaxed) {
            if let Ok(Some(row)) = self.db.get(id) {
                if row
                    .message
                    .as_deref()
                    .is_some_and(|m| m.starts_with(RETRY_WAIT_MESSAGE_PREFIX))
                {
                    let _ = self.db.set_fields(
                        id, None, None, None, None, None, None, None,
                        Some(None), None, None, None,
                    );
                    self.emit_force(id);
                }
            }
        }
        !ctl.cancelled() && !ctl.fatal_stop.load(Ordering::Relaxed)
    }

    /// Decide e executa a espera após uma falha transitória (B4).
    /// `gained` é o avanço RETIDO nesta tentativa: progresso real
    /// zera as consecutivas e espera só o freio curto; migalha ou
    /// zero conta como falha consecutiva com backoff exponencial +
    /// jitter, honrando Retry-After. Retry-After e 429/503 (mesmo
    /// sem Retry-After) viram cooldown compartilhado do download
    /// inteiro, de pelo menos a espera calculada aqui — os outros
    /// workers não martelam o servidor que acabou de limitar.
    /// Err = orçamento estourado (consecutivo ou total): mensagem
    /// final honesta, sem espera.
    /// Ok(false) = cancelado/fatal durante a espera.
    async fn retry_after_failure(
        &self,
        id: &str,
        ctl: &TaskCtl,
        state: &mut RetryState,
        message: &str,
        kind: crate::model::ErrorKind,
        retry_after: Option<Duration>,
        shared_cooldown: bool,
        gained: i64,
    ) -> Result<bool, CoreError> {
        if !ctl.note_total_failure() {
            return Err(CoreError::new(kind, format!(
                "{message} (limite de {MAX_TOTAL_FAILURES} falhas nesta execução atingido; retome manualmente para tentar de novo)"
            )));
        }
        if gained >= MEANINGFUL_PROGRESS_BYTES {
            state.consecutive = 0;
            // Caiu depois de progredir de verdade: retoma logo, mas
            // sem martelar — e Retry-After continua valendo inteiro.
            let delay = retry_after
                .unwrap_or_default()
                .max(Duration::from_millis(250));
            if shared_cooldown || retry_after.is_some() {
                ctl.push_retry_cooldown(delay);
            }
            return Ok(self.wait_retry(id, ctl, delay, message).await);
        }
        state.consecutive += 1;
        let delay = retry_delay(state.consecutive, retry_after, jitter_unit());
        // Cooldown antes de qualquer retorno: mesmo se este laço
        // estourou o teto de consecutivas, os outros workers
        // respeitam a espera que o servidor impôs.
        if shared_cooldown || retry_after.is_some() {
            ctl.push_retry_cooldown(delay);
        }
        if state.consecutive >= MAX_CONSECUTIVE_FAILURES {
            return Err(CoreError::new(kind, format!(
                "{message} (falhou {MAX_CONSECUTIVE_FAILURES} vezes seguidas sem progresso)"
            )));
        }
        Ok(self.wait_retry(id, ctl, delay, message).await)
    }

    /// Resposta bem-sucedida mas incompleta (faixa curta respeitada,
    /// stream que fechou antes do fim): progresso real zera as
    /// consecutivas; migalha conta no orçamento anti-migalha e
    /// espera o freio anti-flood. Err = teto de migalhas estourado.
    async fn retry_after_short_response(
        &self,
        id: &str,
        ctl: &TaskCtl,
        state: &mut RetryState,
        gained: i64,
    ) -> Result<bool, CoreError> {
        if gained >= MEANINGFUL_PROGRESS_BYTES {
            state.consecutive = 0;
            return Ok(self
                .wait_retry(
                    id,
                    ctl,
                    Duration::from_millis(tiny_progress_delay_ms(gained)),
                    "continuando download",
                )
                .await);
        }
        if gained < UNPRODUCTIVE_PROGRESS_BYTES && !ctl.note_unproductive() {
            return Err(CoreError::io(format!(
                "servidor entrega progresso mínimo repetido ({MAX_UNPRODUCTIVE_REQUESTS} respostas de menos de {} KiB nesta execução); download interrompido para não ficar em loop",
                UNPRODUCTIVE_PROGRESS_BYTES / 1024
            )));
        }
        // Migalha não zera consecutivas nem conta como falha: só o
        // freio anti-flood e o orçamento acima limitam o loop.
        Ok(self
            .wait_retry(
                id,
                ctl,
                Duration::from_millis(tiny_progress_delay_ms(gained)),
                "continuando download",
            )
            .await)
    }

    /// Antes de pedir de novo, respeita o cooldown compartilhado de
    /// 429/503 deste download. Em laço: dorme o restante, relê e
    /// repete até zerar — outro worker pode ESTENDER o cooldown
    /// enquanto este dorme (novo 429/503), e a extensão vale para
    /// quem já estava esperando, não só para quem chegar depois.
    /// Cancel/fatal acordam a espera na hora (wait_retry) e saem
    /// com false, sem pedir de novo.
    async fn wait_retry_cooldown(&self, id: &str, ctl: &TaskCtl) -> bool {
        loop {
            if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
                return false;
            }
            match ctl.retry_cooldown_remaining() {
                Some(delay) => {
                    if !self
                        .wait_retry(id, ctl, delay, "servidor pediu para aguardar")
                        .await
                    {
                        return false;
                    }
                }
                None => return true,
            }
        }
    }

    /// Persiste o done de um segmento SOMENTE depois de sincronizar o
    /// arquivo (A5): o DB nunca afirma done de bytes que uma queda de
    /// energia apagaria. O snapshot (done/downloaded) é capturado ANTES do
    /// sync — ler depois incluiria bytes escritos por outros workers
    /// durante o sync, que ele não cobriu — e só esse snapshot é
    /// persistido, e só se o sync confirmou: sync falhando ou barrado
    /// pelo teto de frequência não autoriza persistir progresso novo
    /// (direção segura; o próximo flush persiste). Com `force` (segmento
    /// concluído) o teto é menor, para uma rajada de segmentos terminando
    /// juntos não virar um fdatasync por segmento; o fechamento de
    /// verdade (pausa/conclusão) sincroniza sem teto nos seus caminhos.
    fn persist_chunk_progress(
        &self,
        id: &str,
        ctl: &TaskCtl,
        target: &Target,
        chunk: &ChunkState,
        force: bool,
    ) {
        let done_snapshot = chunk.done.load(Ordering::Relaxed);
        let downloaded_snapshot = ctl.downloaded.load(Ordering::Relaxed);
        let interval = if force {
            Duration::from_millis(50)
        } else {
            PROGRESS_SYNC_INTERVAL
        };
        if target.sync_throttled(interval) != SyncOutcome::Synced {
            return;
        }
        let _ = self.db.update_chunk_done(id, chunk.idx, done_snapshot);
        let _ = self.db.set_fields(
            id,
            None,
            None,
            Some(downloaded_snapshot),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
        );
    }

    /// Mesmo contrato para o modo single: downloaded_bytes só avança no DB
    /// atrás de um sync_data confirmado. O chamador passa o snapshot de
    /// antes da chamada; com `force` (fechamento no total) o sync é sem
    /// teto, mas falha de sync continua não autorizando persistir.
    fn persist_single_progress(&self, id: &str, target: &Target, downloaded: i64, force: bool) {
        let synced = if force {
            target.sync()
        } else {
            target.sync_throttled(PROGRESS_SYNC_INTERVAL) == SyncOutcome::Synced
        };
        if !synced {
            return;
        }
        let _ = self.db.set_fields(
            id,
            None,
            None,
            Some(downloaded),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
        );
    }

    // ---------- fila / agendador ----------

    async fn tick(&self) {
        // Um tick por vez: contar slots e claimar é uma seção crítica,
        // senão dois ticks veem os mesmos slots livres e estouram o limite.
        let _tick_guard = self.tick_lock.lock().await;
        let running = self
            .tasks
            .lock_recover()
            .values()
            .filter(|c| c.running.load(Ordering::Relaxed))
            .count() as i32;
        let max_concurrent = self.limits.lock_recover().max_concurrent;
        let mut slots = max_concurrent - running;
        if slots <= 0 {
            return;
        }
        let handle = match self.runtime_handle() {
            Some(h) => h,
            None => return,
        };
        // Pagina a fila por cursor (B5): uma janela fixa slots*4 cheia
        // de itens sem destino/excluindo escondia o resto da fila para
        // sempre. Elegibilidade (destino/excluindo) é filtrada no SQL
        // com snapshots fixos deste tick; o cursor avança página a
        // página sem NOT IN crescente; teto de examinados por tick
        // limita o dano de fila gigante. Erro de DB não é silencioso.
        let batch = slots.saturating_mul(4).max(4);
        let tick_now = now_ms();
        let pending_ids: Vec<String> = self
            .pending_targets
            .lock_recover()
            .iter()
            .filter(|(_, t)| !t.is_stale_path())
            .map(|(id, _)| id.clone())
            .collect();
        let deleting_ids: Vec<String> =
            self.deleting.lock_recover().iter().cloned().collect();
        // Retoma de onde o tick anterior parou se ele bateu no teto;
        // senão começa do topo (prioridade efetiva manda).
        let mut cursor: Option<RunnableCursor> =
            self.tick_cursor.lock_recover().take();
        let mut examined: i32 = 0;
        let mut cap_hit = false;
        loop {
            if slots <= 0 {
                break;
            }
            if examined >= TICK_MAX_EXAMINED {
                eprintln!(
                    "tick: teto de {TICK_MAX_EXAMINED} candidatos examinados \
                     atingido com {slots} slot(s) livre(s); próximo tick continua"
                );
                cap_hit = true;
                break;
            }
            let page_limit = batch.min(TICK_MAX_EXAMINED - examined);
            let candidates = match self.db.next_runnable_page(
                page_limit,
                tick_now,
                cursor.as_ref(),
                true,
                &pending_ids,
                &deleting_ids,
            ) {
                Ok(v) => v,
                Err(e) => {
                    eprintln!("tick: falha ao paginar a fila: {e}");
                    // Preserva o cursor: o próximo tick retoma daqui em
                    // vez de reexaminar a cabeça da fila.
                    *self.tick_cursor.lock_recover() = cursor;
                    return;
                }
            };
            if candidates.is_empty() {
                break;
            }
            let batch_len = candidates.len() as i32;
            examined += batch_len;
            if let Some((last, eff)) = candidates.last() {
                cursor = Some(RunnableCursor {
                    effective_priority: *eff,
                    created_at_ms: last.created_at_ms,
                    id: last.id.clone(),
                });
            }
            for (row, _eff) in candidates {
                if slots <= 0 {
                    break;
                }
                // Exclusão em andamento: nunca claimar, mesmo que um resume
                // anterior ao tombstone tenha deixado QUEUED na linha (o
                // delete transiciona para CANCELLED e o claim condicional
                // também barraria; isto é a primeira das duas portas).
                if self.deleting.lock_recover().contains(&row.id) {
                    continue;
                }
                // Sem destino possível (aguardando o Kotlin re-fornecer o fd de
                // um download antigo): não claimar, continua na fila. Só checa
                // a possibilidade aqui; abrir o caminho vem depois do claim,
                // para um candidato obsoleto (delete venceu) não recriar arquivo.
                let has_target = self
                    .pending_targets
                    .lock_recover()
                    .get(&row.id)
                    .is_some_and(|t| !t.is_stale_path())
                    || row.output_path.is_some();
                if !has_target {
                    continue;
                }
                let ctl = self.ctl_for(&row.id, row.downloaded_bytes);
                // Reserva o slot no ctl antes do claim: quem pausa/cancela/
                // deleta a partir daqui enxerga running=true e o delete aguarda
                // o ack mesmo se o worker ainda nem nasceu.
                if ctl
                    .running
                    .compare_exchange(false, true, Ordering::Relaxed, Ordering::Relaxed)
                    .is_err()
                {
                    continue;
                }
                // Claim atômico no DB (B1): só dispara se QUEUED/SCHEDULED
                // vencido virou DOWNLOADING nesta transação. Se pause/cancel/
                // delete gravou primeiro, o claim falha e nada ressuscita —
                // e o cancel de quem não foi claimado não é limpo.
                match self.db.claim_runnable(&row.id) {
                    Ok(true) => {}
                    _ => {
                        ctl.mark_stopped();
                        continue;
                    }
                }
                // Claimado: agora sim limpa um cancel antigo (pausa anterior já
                // retomada). Se pause/cancel/delete entrar depois daqui, ele
                // grava o status definitivo + liga o cancel, e o run_inner
                // confere status/cancel antes de escrever qualquer byte.
                ctl.clear_cancel();
                let target = match self.target_for_row(&row.id, &row) {
                    Some(t) => t,
                    None => {
                        // Destino sumiu entre a checagem e a abertura: devolve
                        // para a fila só se ainda for nosso claim (DOWNLOADING);
                        // se pause/cancel/delete venceu, o status dele fica.
                        let _ = self.db.transition_status(&row.id, &[st::DOWNLOADING], st::QUEUED);
                        ctl.mark_stopped();
                        continue;
                    }
                };
                *ctl.target.lock_recover() = Some(target);
                let me = match self.me() {
                    Some(m) => m,
                    None => {
                        ctl.mark_stopped();
                        return;
                    }
                };
                if self.stopped.load(Ordering::Relaxed) {
                    ctl.mark_stopped();
                    return;
                }
                let id = row.id.clone();
                handle.spawn(async move {
                    me.run_download(id).await;
                });
                slots -= 1;
            }
            if batch_len < page_limit {
                break;
            }
        }
        // Só o teto preserva o cursor entre ticks. Fila esgotada ou
        // slots cheios: próximo tick recomeça do topo, para a
        // prioridade efetiva (com aging) decidir de novo.
        if cap_hit {
            *self.tick_cursor.lock_recover() = cursor;
        }
    }

    fn target_for_row(&self, id: &str, row: &DownloadRow) -> Option<Arc<Target>> {
        // O clone é ligado ANTES do `if let`: o guard temporário do
        // scrutinee viveria durante todo o bloco, e o caminho stale abaixo
        // precisa travar `pending_targets` de novo para remover o cache —
        // com `Mutex` não-reentrante isso era deadlock determinístico
        // (tick travado segurando o tick_lock, status DOWNLOADING para
        // sempre) em toda retomada com arquivo apagado/substituído.
        let pending = self.pending_targets.lock_recover().get(id).cloned();
        if let Some(t) = pending {
            if !t.is_stale_path() {
                return Some(t);
            }
            // Arquivo apagado/substituído no mesmo processo: o cache aponta
            // para o inode removido — escrever nele some do caminho e o
            // len() aprovaria done velho. Descarta e reabre o caminho, e
            // marca o ctl: o progresso persistido inteiro perde o lastro
            // (arquivo novo pode ter lixo dentro do tamanho "provado"),
            // então o próximo run_inner recomeça do zero. Sem caminho
            // (fd SAF) não há o que reabrir.
            self.pending_targets.lock_recover().remove(id);
            let ctl = self.tasks.lock_recover().get(id).cloned();
            if let Some(ctl) = ctl {
                ctl.target_replaced.store(true, Ordering::Relaxed);
            }
        }
        if let Some(path) = &row.output_path {
            if let Ok(t) = Target::open_path(std::path::Path::new(path)) {
                let arc = Arc::new(t);
                self.pending_targets
                    .lock_recover()
                    .insert(id.to_string(), arc.clone());
                return Some(arc);
            }
        }
        None
    }

    // ---------- API pública ----------

    pub fn set_limits(&self, max_concurrent: i32, global_speed_bps: i64, proxy: Option<String>) {
        {
            let mut l = self.limits.lock_recover();
            // Teto alinhado à UI (1..=8): simultâneos × conexões por item é o
            // total de sockets do motor; 32×32=1024 era o C7 da auditoria.
            l.max_concurrent = max_concurrent.clamp(1, MAX_CONCURRENT);
            l.global_bps = global_speed_bps.max(0);
            l.proxy = proxy;
        }
        self.global_limiter.set_limit(global_speed_bps.max(0));
        self.spawn_tick();
    }

    pub fn add_download(&self, spec: DownloadSpec, fd: Option<i32>) -> Result<String, CoreError> {
        // Validação antes de qualquer efeito (fd, arquivo de destino, linha no DB).
        if spec.url.len() > MAX_URL_LEN {
            return Err(CoreError::invalid("URL longa demais"));
        }
        if !is_http_url(&spec.url) {
            return Err(CoreError::invalid("URL inválida: use http:// ou https://"));
        }
        build_headers(&spec.headers)?;
        // SHA esperado malformado nunca conferiria: falhar na entrada
        // em vez de baixar gigabytes para só então dar FAILED.
        if let Some(sha) = spec.expected_sha256.as_deref() {
            let sha = sha.trim();
            if !sha.is_empty()
                && !(sha.len() == 64 && sha.chars().all(|c| c.is_ascii_hexdigit()))
            {
                return Err(CoreError::invalid("SHA-256 inválido: informe os 64 caracteres hexadecimais"));
            }
        }
        // BTreeMap: JSON ordenado/determinístico no DB e no snapshot.
        let sorted: std::collections::BTreeMap<&String, &String> =
            spec.headers.iter().collect();
        let headers_json =
            serde_json::to_string(&sorted).map_err(|e| CoreError::invalid(format!("cabeçalhos: {e}")))?;
        if fd.is_none() && spec.output_path.is_none() {
            return Err(CoreError::invalid("sem destino: informe output_path ou um fd válido"));
        }
        let file_name = {
            let raw = if spec.file_name.trim().is_empty() {
                file_name_from_url(&spec.url)
            } else {
                spec.file_name.clone()
            };
            sanitize_file_name(&raw)
        };
        // Destino: fd destacado do Kotlin tem prioridade; senão o caminho.
        let target = if let Some(fd) = fd {
            Target::take_fd(fd)?
        } else {
            let path = spec.output_path.as_ref().ok_or_else(|| CoreError::invalid("sem destino"))?;
            Target::open_path(std::path::Path::new(path))
                .map_err(|e| CoreError::io(format!("destino: {e}")))?
        };
        let id = self.new_id();
        let now = now_ms();
        let status = if spec.start_paused {
            st::PAUSED
        } else if spec.scheduled_at_ms > now {
            st::SCHEDULED
        } else {
            st::QUEUED
        };
        let row = DownloadRow {
            id: id.clone(),
            url: spec.url.clone(),
            file_name,
            output_uri: spec.output_uri.clone(),
            output_path: spec.output_path.clone(),
            status: status.to_string(),
            total_bytes: -1,
            downloaded_bytes: 0,
            supports_ranges: false,
            etag: None,
            last_modified: None,
            connections: spec.connections.clamp(1, 32),
            priority: spec.priority.clamp(-1, 1),
            per_item_speed_bps: spec.per_item_speed_bps.max(0),
            expected_sha256: spec.expected_sha256.clone(),
            actual_sha256: None,
            headers_json,
            jar_json: "{}".to_string(),
            proxy: spec.proxy.clone(),
            error: None,
error_code: None,
            message: None,
            scheduled_at_ms: spec.scheduled_at_ms.max(0),
            created_at_ms: now,
            segments_total: 0,
        };
        if let Err(e) = self.db.insert_download(&row) {
            // `target` é descartado aqui (fecha o fd/arquivo) sem deixar pendência.
            return Err(e);
        }
        self.pending_targets
            .lock_recover()
            .insert(id.clone(), Arc::new(target));
        self.db.log(&id, "download criado");
        self.emit_force(&id);
        self.spawn_tick();
        Ok(id)
    }

    pub fn pause_download(&self, id: &str) -> Result<(), CoreError> {
        // Idempotente: pausar item que já sumiu (excluído em outra tela/
        // toque duplo) é sucesso silencioso — o objetivo já foi atingido.
        let Some(row) = self.db.get(id)? else {
            return Ok(());
        };
        // Clones ligados antes dos blocos: guard temporário de scrutinee/
        // expressão viveria durante o sync_data abaixo, segurando os locks
        // de `tasks` e de `ctl.target` por toda a duração do fdatasync.
        let ctl = self.tasks.lock_recover().get(id).cloned();
        if let Some(ctl) = ctl {
            ctl.request_cancel();
            // Grava o progresso já alcançado (o worker confirma ao sair),
            // mas só o snapshot de ANTES do sync_data e só se ele confirmou
            // (A5): downloaded persistido nunca passa dos bytes duráveis.
            // Sem target conhecido não há sync que autorize: não persiste
            // (o worker persiste o dele ao sair).
            let dl = ctl.downloaded.load(Ordering::Relaxed);
            if dl > row.downloaded_bytes {
                let target = ctl.target.lock_recover().clone();
                let synced =
                    target.is_some_and(|target| !target.is_stale_path() && target.sync());
                if synced {
                    let _ = self.db.set_fields(
                        id, None, None, Some(dl), None, None, None, None, None, None, None, None,
                    );
                }
            }
        }
        // Transição condicional (B1): pausa só grava sobre estados vivos.
        // Se o worker concluiu/falhou/cancelou primeiro, esse estado fica;
        // se a pausa grava primeiro, claim/COMPLETED tardios não sobrescrevem.
        let _ = self.db.transition_status(
            id,
            &[st::QUEUED, st::SCHEDULED, st::DOWNLOADING, st::VERIFYING],
            st::PAUSED,
        )?;
        let _ = row;
        self.emit_force(id);
        Ok(())
    }

    pub fn cancel_download(&self, id: &str) -> Result<(), CoreError> {
        // Idempotente como o pause: cancelar item já excluído é Ok.
        if self.db.get(id)?.is_none() {
            return Ok(());
        }
        if let Some(ctl) = self.tasks.lock_recover().get(id).cloned() {
            ctl.request_cancel();
        }
        let moved = self.db.transition_status(
            id,
            &[
                st::QUEUED,
                st::SCHEDULED,
                st::DOWNLOADING,
                st::VERIFYING,
                st::PAUSED,
                st::FAILED,
            ],
            st::CANCELLED,
        )?;
        // Log só quando algo transicionou: cancelar concluído/cancelado
        // não grava "cancelado" mentindo no histórico.
        if moved {
            self.db.log(id, "cancelado");
        }
        self.emit_force(id);
        Ok(())
    }

    /// Retry explícito: em COMPLETED (só chega aqui após confirmação
    /// na UI) zera progresso/grade e reenfileira pra baixar de novo;
    /// nos demais estados é o resume normal. Resume comum continua
    /// no-op em concluído (lote/notificação nunca rebaixam sozinhos).
    pub fn retry_download(&self, id: &str, fd: Option<i32>) -> Result<(), CoreError> {
        let row = self
            .db
            .get(id)?
            .ok_or_else(|| CoreError::not_found("download não encontrado"))?;
        if row.status != st::COMPLETED {
            return self.resume_download(id, fd);
        }
        let _lifecycle = self.lifecycle_lock.lock_recover();
        if self.deleting.lock_recover().contains(id) {
            return Err(CoreError::conflict("download sendo excluído"));
        }
        // Relê DENTRO do lock (crítico rodada 2): double-retry — o
        // segundo leu COMPLETED antes de esperar, mas o primeiro já
        // reenfileirou e o worker pode estar vivo; zerar o ctl aqui
        // atropelaria a execução nova. Só zera se ainda COMPLETED.
        let row = match self.db.get(id)? {
            Some(r) if r.status == st::COMPLETED => r,
            Some(_) => {
                drop(_lifecycle);
                return self.resume_download(id, fd);
            }
            None => return Err(CoreError::not_found("download não encontrado")),
        };
        if let Some(fd) = fd {
            let target = Target::take_fd(fd)?;
            self.pending_targets
                .lock_recover()
                .insert(id.to_string(), Arc::new(target));
        }
        // Estado em memória zerado ANTES de gravar QUEUED: depois do
        // reset um tick concorrente podia claimar e o zero
        // atropelava a execução nova. Em COMPLETED nenhum worker
        // roda, então zerar aqui é seguro.
        let ctl = self.ctl_for(id, 0);
        ctl.clear_cancel();
        ctl.downloaded.store(0, Ordering::Relaxed);
        *ctl.chunks.lock_recover() = None;
        let moved = self
            .db
            .reset_for_new_url(id, &row.url, &[st::COMPLETED], st::QUEUED)?;
        if !moved {
            return Ok(());
        }
        self.db.log(id, "retry em concluído confirmado: baixando de novo");
        drop(_lifecycle);
        self.emit_force(id);
        self.spawn_tick();
        Ok(())
    }

    pub fn resume_download(&self, id: &str, fd: Option<i32>) -> Result<(), CoreError> {
        // Trecho crítico sob lifecycle_lock: checar tombstone e gravar a
        // transição são atômicos em relação à marcação do delete.
        let _lifecycle = self.lifecycle_lock.lock_recover();
        if self.deleting.lock_recover().contains(id) {
            return Err(CoreError::conflict("download sendo excluído"));
        }
        let row = self.db.get(id)?.ok_or_else(|| CoreError::not_found("download não encontrado"))?;
        // Concluído: resume é no-op, NUNCA reenfileira (retomar em
        // lote/notificação/Wi-Fi com snapshot atrasado baixava de
        // novo por cima do arquivo pronto). Antes do fd: nada a
        // registrar para um item que não vai rodar.
        if row.status == st::COMPLETED {
            return Ok(());
        }
        if let Some(fd) = fd {
            let target = Target::take_fd(fd)?;
            self.pending_targets.lock_recover().insert(id.to_string(), Arc::new(target));
        }
        // Já baixando/verificando: resume é idempotente, NÃO reenfileira
        // (reenfileirar derrubaria o claim do worker vivo e travaria a
        // transição final dele para COMPLETED/FAILED).
        if row.status == st::DOWNLOADING || row.status == st::VERIFYING {
            return Ok(());
        }
        let ctl = self.ctl_for(id, row.downloaded_bytes);
        let now = now_ms();
        let status = if row.scheduled_at_ms > now {
            st::SCHEDULED
        } else {
            st::QUEUED
        };
        // Transição condicional: só reenfileira de estados parados. Se o
        // tick claimou (DOWNLOADING) ou a linha sumiu entre o get e aqui,
        // nada é sobrescrito.
        // COMPLETED fora da lista: se concluiu entre o get e aqui, a
        // transição não grava (o !moved abaixo vira no-op).
        let moved = self.db.conditional_requeue(
            id,
            &[
                st::QUEUED,
                st::SCHEDULED,
                st::PAUSED,
                st::FAILED,
                st::CANCELLED,
            ],
            status,
            None,
        )?;
        if !moved {
            return match self.db.get(id)? {
                Some(r) if r.status == st::DOWNLOADING || r.status == st::VERIFYING => Ok(()),
                Some(_) => Ok(()),
                None => Err(CoreError::not_found("download não encontrado")),
            };
        }
        // Se o worker anterior ainda está parando (pausa recém-pedida), NÃO
        // limpamos o cancel dele: deixaríamos a execução velha continuar com
        // o conteúdo antigo. O tick limpa o cancel ao claimar a nova
        // execução — que reprova Range/ETag antes de escrever qualquer byte.
        if !ctl.running.load(Ordering::Relaxed) {
            ctl.clear_cancel();
            ctl.downloaded.store(row.downloaded_bytes, Ordering::Relaxed);
        }
        drop(_lifecycle);
        self.emit_force(id);
        self.spawn_tick();
        Ok(())
    }

    /// Troca o link mantendo o progresso. Só a partir de estado
    /// PARADO (PAUSED/FAILED/CANCELLED): rodando/na fila recusa
    /// pedindo pausa — trocar URL por cima de worker vivo ou de
    /// item claimável misturaria versões (TOCTOU do fluxo guiado).
    /// `start_paused` é o gate de automação: fora da regra o item
    /// volta PAUSED esperando, sem tick baixar fora da janela.
    pub fn update_url(
        &self,
        id: &str,
        new_url: &str,
        fd: Option<i32>,
        start_paused: bool,
    ) -> Result<(), CoreError> {
        if new_url.len() > MAX_URL_LEN {
            return Err(CoreError::invalid("URL longa demais"));
        }
        // O snapshot exibe a URL com segredos mascarados (C2); salvar essa
        // versão destruiria o token real. Recusar o marcador explicitamente.
        if url_contains_redacted_marker(new_url) {
            return Err(CoreError::invalid("URL contém valor mascarado (***): cole o link completo"));
        }
        if !is_http_url(new_url) {
            return Err(CoreError::invalid("URL inválida: use http:// ou https://"));
        }
        // Mesmo trecho crítico do resume: tombstone + transição atômicos
        // em relação à marcação do delete.
        let _lifecycle = self.lifecycle_lock.lock_recover();
        if self.deleting.lock_recover().contains(id) {
            return Err(CoreError::conflict("download sendo excluído"));
        }
        let row = self.db.get(id)?.ok_or_else(|| CoreError::not_found("download não encontrado"))?;
        // Concluído não troca de link: reenfileirar baixaria de novo
        // por cima do arquivo pronto (menu/diálogo já escondem; isto
        // fecha a corrida de concluir com o diálogo aberto).
        if row.status == st::COMPLETED {
            return Err(CoreError::conflict("download já concluído: o link não pode ser atualizado"));
        }
        if !matches!(row.status.as_str(), st::PAUSED | st::FAILED | st::CANCELLED) {
            return Err(CoreError::conflict("pause o download antes de atualizar o link"));
        }
        if let Some(fd) = fd {
            let target = Target::take_fd(fd)?;
            self.pending_targets.lock_recover().insert(id.to_string(), Arc::new(target));
        }
        // Status + URL + erro num único UPDATE condicional: o tick nunca
        // claima QUEUED com a URL velha, e uma linha removida pelo delete
        // não é ressuscitada. O progresso é mantido: quem valida
        // ETag/tamanho é a retomada.
        let moved = self.db.conditional_requeue(
            id,
            &[st::PAUSED, st::FAILED, st::CANCELLED],
            if start_paused { st::PAUSED } else { st::QUEUED },
            Some(new_url),
        )?;
        if !moved {
            // Mudou de estado entre o get e a transição, ou sumiu.
            return Err(match self.db.get(id)? {
                Some(r) if r.status == st::COMPLETED => CoreError::conflict(
                    "download já concluído: o link não pode ser atualizado",
                ),
                Some(_) => {
                    CoreError::conflict("pause o download antes de atualizar o link")
                }
                None => CoreError::not_found("download não encontrado"),
            });
        }
        if let Some(ctl) = self.tasks.lock_recover().get(id).cloned() {
            // Para a execução atual (se houver): a nova só começa no tick,
            // já com a URL nova e a validação de ETag/tamanho da retomada.
            // Cancel DEPOIS de gravar QUEUED: se o worker velho ainda
            // estiver parando, o tick não claima até o ack dele
            // (running=true) e limpa o cancel só no claim da nova execução.
            ctl.request_cancel();
        }
        drop(_lifecycle);
        self.db.log(id, "URL atualizada sem perder o progresso");
        self.emit_force(id);
        self.spawn_tick();
        Ok(())
    }

    /// Atualiza o link RECOMEÇANDO do zero: usado pelo fluxo guiado
    /// quando o probe não prova que o link novo é o mesmo arquivo
    /// (tamanho/validador divergente ou ausente). Só com o download
    /// parado — rodando/na fila, recusa pedindo pausa, para nenhum
    /// byte da versão velha ser persistido por cima do reset.
    ///
    /// PAUSED/FAILED/CANCELLED não é sinônimo de worker parado: a
    /// pausa grava o status na hora (não bloqueia) e o worker ainda
    /// pode estar saindo. Nesse caso aguarda o ack de término com
    /// teto de 10 s, como o delete — o reset só acontece com
    /// `running=false` reverificado sob o lifecycle_lock, então a
    /// garantia de nunca misturar versões é a mesma; o que some é o
    /// erro espúrio "ainda está parando" logo após pausar. Bloqueia
    /// a thread chamadora: chamar fora da UI (o Kotlin já chama em
    /// Dispatchers.IO). Worker que não para no teto: erro, sem reset.
    pub fn update_url_restart(
        &self,
        id: &str,
        new_url: &str,
        fd: Option<i32>,
        start_paused: bool,
    ) -> Result<(), CoreError> {
        if new_url.len() > MAX_URL_LEN {
            return Err(CoreError::invalid("URL longa demais"));
        }
        if url_contains_redacted_marker(new_url) {
            return Err(CoreError::invalid("URL contém valor mascarado (***): cole o link completo"));
        }
        if !is_http_url(new_url) {
            return Err(CoreError::invalid("URL inválida: use http:// ou https://"));
        }
        // Primeira seção crítica: valida o estado parado e, se o
        // worker ainda está saindo, captura o ctl para aguardar o
        // ack FORA do lifecycle_lock (como o delete: segurar o lock
        // global durante a espera travaria resume/update_url/delete
        // de todos os itens). Sem request_cancel aqui: status parado
        // implica cancel já pedido pela pausa/cancelamento, ou
        // FAILED gravado pelo próprio worker a caminho da saída —
        // e um cancel tardio poderia atingir uma execução nova que
        // o usuário retomasse durante a espera.
        let (stopped_status, stopping) = {
            let _lifecycle = self.lifecycle_lock.lock_recover();
            if self.deleting.lock_recover().contains(id) {
                return Err(CoreError::conflict("download sendo excluído"));
            }
            let row = self.db.get(id)?.ok_or_else(|| CoreError::not_found("download não encontrado"))?;
            if row.status == st::COMPLETED {
                return Err(CoreError::conflict("download já concluído: o link não pode ser atualizado"));
            }
            if !matches!(row.status.as_str(), st::PAUSED | st::FAILED | st::CANCELLED) {
                return Err(CoreError::conflict("pause o download antes de recomeçar pelo link novo"));
            }
            let stopping = self
                .tasks
                .lock_recover()
                .get(id)
                .cloned()
                .filter(|ctl| ctl.running.load(Ordering::Relaxed));
            (row.status, stopping)
        };
        if let Some(ctl) = stopping {
            if !ctl.wait_stopped(Duration::from_secs(10)) {
                return Err(CoreError::conflict("o download ainda está parando; tente de novo em instantes"));
            }
        }
        // Segunda seção crítica: reverifica tudo antes do reset —
        // durante a espera o usuário pode ter retomado/cancelado/
        // excluído, e um worker novo pode ter nascido. Só reseta
        // com o mesmo estado parado e nenhum worker vivo; qualquer
        // mudança aborta sem tocar em progresso/URL.
        let _lifecycle = self.lifecycle_lock.lock_recover();
        if self.deleting.lock_recover().contains(id) {
            return Err(CoreError::conflict("download sendo excluído"));
        }
        let row = self.db.get(id)?.ok_or_else(|| CoreError::not_found("download não encontrado"))?;
        if row.status == st::COMPLETED {
            return Err(CoreError::conflict("download já concluído: o link não pode ser atualizado"));
        }
        if row.status != stopped_status {
            return Err(CoreError::conflict("o download mudou de estado; tente de novo em instantes"));
        }
        if let Some(ctl) = self.tasks.lock_recover().get(id).cloned() {
            if ctl.running.load(Ordering::Relaxed) {
                return Err(CoreError::conflict("o download ainda está parando; tente de novo em instantes"));
            }
        }
        if let Some(fd) = fd {
            let target = Target::take_fd(fd)?;
            self.pending_targets
                .lock_recover()
                .insert(id.to_string(), Arc::new(target));
        }
        let moved = self.db.reset_for_new_url(
            id,
            new_url,
            &[st::PAUSED, st::FAILED, st::CANCELLED],
            if start_paused { st::PAUSED } else { st::QUEUED },
        )?;
        if !moved {
            return Err(match self.db.get(id)? {
                Some(r) if r.status == st::COMPLETED => CoreError::conflict(
                    "download já concluído: o link não pode ser atualizado",
                ),
                Some(_) => CoreError::conflict(
                    "pause o download antes de recomeçar pelo link novo",
                ),
                None => CoreError::not_found("download não encontrado"),
            });
        }
        let ctl = self.ctl_for(id, 0);
        ctl.clear_cancel();
        ctl.downloaded.store(0, Ordering::Relaxed);
        drop(_lifecycle);
        self.db.log(
            id,
            "URL atualizada recomeçando do zero (sem prova de mesmo arquivo)",
        );
        self.emit_force(id);
        self.spawn_tick();
        Ok(())
    }

    /// Exclui o download aguardando o worker parar (B2).
    ///
    /// Contrato: sinaliza cancel, grava CANCELLED (o tick não reclama) e
    /// espera o ack de término do worker com teto de 10 s antes de remover
    /// registro/arquivo. No caminho normal, ao retornar Ok nenhum worker
    /// escreve mais neste destino e o Kotlin pode apagar o output em
    /// seguida. Exceção honesta: se a task pai panicou/foi abortada, os
    /// workers segmentados recebem cancel+abort (AbortHandles), mas o
    /// abort do Tokio é assíncrono — um write_at já em curso pode
    /// terminar depois do ack (bytes no fd/documento já apagado, sem
    /// recriar registro). Se o teto estourar com o worker vivo, retorna Err e NÃO
    /// apaga nada (o item fica CANCELLED e o delete pode ser repetido).
    /// Bloqueia a thread chamadora: chamar fora da UI (o Kotlin já chama
    /// em Dispatchers.IO). Sem worker (nunca rodou ou já parou), não espera.
    pub fn delete_download(&self, id: &str, delete_file: bool) -> Result<(), CoreError> {
        // Marca o tombstone sob lifecycle_lock ANTES de qualquer espera:
        // a partir daqui resume/update_url retornam erro e o tick não
        // claima, então nenhum worker novo nasce durante a exclusão.
        // Um resume que venceu o lock antes da marca já gravou QUEUED —
        // a transição para CANCELLED abaixo cobre esse caso, e um worker
        // que o tick tenha claimado nesse intervalo é aguardado no ack.
        // Idempotente: excluir de novo (toque duplo, item fantasma de
        // outra tela, lote repetido) é sucesso silencioso. Exclusão
        // concorrente AGUARDA a primeira terminar antes de retornar Ok:
        // retornar cedo deixaria o Kotlin apagar o arquivo com o worker
        // ainda escrevendo. Se a primeira falhar (worker não parou no
        // teto), esta tenta excluir ela mesma.
        let row = loop {
            let claimed = {
                let _lifecycle = self.lifecycle_lock.lock_recover();
                if !self.deleting.lock_recover().insert(id.to_string()) {
                    None
                } else {
                    match self.db.get(id) {
                        Ok(Some(row)) => Some(Ok(row)),
                        Ok(None) => {
                            self.deleting.lock_recover().remove(id);
                            // Já sumiu: objetivo atingido.
                            return Ok(());
                        }
                        Err(e) => {
                            self.deleting.lock_recover().remove(id);
                            Some(Err(e))
                        }
                    }
                }
            };
            match claimed {
                Some(Ok(row)) => break row,
                Some(Err(e)) => return Err(e),
                None => {
                    // Outra exclusão em andamento: espera o tombstone
                    // limpar (teto acima dos 10 s do ack do worker).
                    let deadline =
                        Instant::now() + Duration::from_secs(15);
                    while self.deleting.lock_recover().contains(id) {
                        if Instant::now() >= deadline {
                            return Err(CoreError::conflict("download ainda parando; tente excluir de novo em instantes"));
                        }
                        std::thread::sleep(Duration::from_millis(25));
                    }
                    // Tombstone limpo: se a linha sumiu, sucesso; se
                    // ficou (primeira falhou), o loop tenta de novo.
                    if self.db.get(id)?.is_none() {
                        return Ok(());
                    }
                }
            }
        };
        // Daqui em diante, todo erro limpa o tombstone: o item continua
        // existindo (CANCELLED) e o delete pode ser repetido. O guard
        // limpa também em PANIC dentro do delete_marked (lock
        // envenenado, DB): sem ele, o tombstone ficava preso para
        // sempre e resume/update_url/tick nunca mais tocavam o item,
        // sem nenhum caminho de recuperação na sessão.
        struct TombstoneGuard<'a> {
            engine: &'a CoreEngine,
            id: &'a str,
        }
        impl Drop for TombstoneGuard<'_> {
            fn drop(&mut self) {
                // into_inner: se o lock estiver envenenado (panic
                // segurando ele), o tombstone ainda sai — com `if
                // let Ok` ele ficava preso justamente no caminho de
                // panic que o guard existe para cobrir.
                self.engine.deleting.lock_recover().remove(self.id);
            }
        }
        let _guard = TombstoneGuard { engine: self, id };
        self.delete_marked(id, &row, delete_file)
    }

    /// Corpo do delete com o tombstone já marcado (ver `delete_download`).
    fn delete_marked(&self, id: &str, row: &DownloadRow, delete_file: bool) -> Result<(), CoreError> {
        let ctl = self.tasks.lock_recover().get(id).cloned();
        if let Some(ctl) = &ctl {
            ctl.request_cancel();
        }
        // CANCELLED antes de esperar: fecha a porta do claim do tick e das
        // transições tardias do worker (COMPLETED/FAILED condicionais).
        // Erro de DB é propagado, nunca engolido: sem essa transição o
        // tick poderia claimar durante a espera do ack. `false` é normal
        // para COMPLETED/CANCELLED (nada a transicionar).
        self.db.transition_status(
            id,
            &[
                st::QUEUED,
                st::SCHEDULED,
                st::DOWNLOADING,
                st::VERIFYING,
                st::PAUSED,
                st::FAILED,
            ],
            st::CANCELLED,
        )?;
        if let Some(ctl) = &ctl {
            if ctl.running.load(Ordering::Relaxed)
                && !ctl.wait_stopped(Duration::from_secs(10))
            {
                return Err(CoreError::conflict("download ainda parando; tente excluir de novo em instantes"));
            }
        }
        self.tasks.lock_recover().remove(id);
        self.pending_targets.lock_recover().remove(id);
        self.db.delete(id)?;
        if delete_file {
            if let Some(path) = &row.output_path {
                let _ = std::fs::remove_file(path);
            }
        }
        // Slot liberado pode admitir o próximo da fila já.
        self.spawn_tick();
        Ok(())
    }

    pub fn list_downloads(&self) -> Vec<DownloadSnapshot> {
        // Lote: 3 consultas no total (linhas, segmentos, logs), não
        // 3 por item — a lista é emitida a cada tick de progresso e
        // as consultas por item seguravam o Mutex do DB contra os
        // workers. Erro de listagem continua virando lista vazia na
        // FFI (sem canal de erro aqui); o eprintln é best-effort
        // (stderr nativo pode não chegar ao logcat no Android e não
        // há canal global de log no motor — db.log é por download).
        match self.db.list() {
            Ok(rows) => {
                let ids: Vec<String> =
                    rows.iter().map(|r| r.id.clone()).collect();
                let segments = self.db.segments_done_map(&ids);
                let logs = self.db.recent_logs_map(30, &ids);
                rows.iter()
                    .map(|r| {
                        self.snapshot_for_row(row_to_snapshot_with(
                            r,
                            segments.get(&r.id).copied().unwrap_or(0),
                            logs.get(&r.id).cloned().unwrap_or_default(),
                        ))
                    })
                    .collect()
            }
            Err(e) => {
                eprintln!("list_downloads: falha ao listar: {e}");
                Vec::new()
            }
        }
    }

    pub fn get_download(&self, id: &str) -> Option<DownloadSnapshot> {
        self.snapshot_for(id)
    }

    pub fn chunk_map(&self, id: &str) -> Vec<ChunkInfo> {
        let mut chunks = self.db.load_chunks(id).unwrap_or_default();
        if let Some(ctl) = self.tasks.lock_recover().get(id).cloned() {
            if let Some(states) = ctl.chunks.lock_recover().clone() {
                let states = states.lock_recover();
                for ch in &mut chunks {
                    if let Some(s) = states.iter().find(|s| s.idx == ch.idx) {
                        ch.done_bytes = s.done.load(Ordering::Relaxed);
                        ch.end_bytes = s.end();
                    }
                }
                // Segmento nascido de divisão pode ainda não estar no
                // snapshot do DB lido acima: entra pelo estado vivo.
                for s in states.iter() {
                    if !chunks.iter().any(|ch| ch.idx == s.idx) {
                        chunks.push(ChunkInfo {
                            idx: s.idx,
                            start_bytes: s.start,
                            end_bytes: s.end(),
                            done_bytes: s.done.load(Ordering::Relaxed),
                        });
                    }
                }
                chunks.sort_by_key(|ch| ch.start_bytes);
            }
        }
        chunks
    }

    pub fn probe_spec(&self, spec: &DownloadSpec) -> Result<ProbeResult, CoreError> {
        if spec.url.len() > MAX_URL_LEN {
            return Err(CoreError::invalid("URL longa demais"));
        }
        if !is_http_url(&spec.url) {
            return Err(CoreError::invalid("URL inválida: use http:// ou https://"));
        }
        let proxy = spec
            .proxy
            .clone()
            .or_else(|| self.limits.lock_recover().proxy.clone());
        let client = self.shared_client(proxy.as_deref())?;
        let headers = spec.headers.clone();
        let url = spec.url.clone();
        let handle = self.runtime_handle().ok_or_else(|| CoreError::conflict("motor encerrado"))?;
        handle.block_on(async move {
            let mut jar: CookieJar = CookieJar::new();
            probe_remote_with_jar(&client, &url, &headers, &mut jar)
                .await
                .map_err(|e| CoreError::new(e.kind(), e.message().to_string()))
        })
    }

    /// Probe tolerante a falha: devolve ProbeOutcome com final_url mesmo em
    /// erro HTTP após redirect, e consulta `provider` (CookieManager) em cada hop.
    pub fn probe_spec_outcome_with_provider(
        &self,
        spec: &DownloadSpec,
        provider: Option<&dyn CookieProvider>,
    ) -> ProbeOutcome {
        // Código real da origem (auditoria: era "invalid" pra tudo).
        let err_outcome = |msg: String, code: &str| ProbeOutcome {
            probe: None,
            error: Some(msg),
            error_code: Some(code.to_string()),
            final_url: String::new(),
            cookies_json: "{}".to_string(),
            confirmed: false,
            unconfirmed_reason: None,
        };
        if spec.url.len() > MAX_URL_LEN {
            return err_outcome("URL longa demais".to_string(), "invalid");
        }
        if !is_http_url(&spec.url) {
            return err_outcome("URL inválida: use http:// ou https://".to_string(), "invalid");
        }
        let proxy = spec
            .proxy
            .clone()
            .or_else(|| self.limits.lock_recover().proxy.clone());
        let client = match self.shared_client(proxy.as_deref()) {
            Ok(c) => c,
            Err(e) => return err_outcome(e.msg.clone(), e.code()),
        };
        let headers = spec.headers.clone();
        let url = spec.url.clone();
        let handle = match self.runtime_handle() {
            Some(h) => h,
            None => return err_outcome("motor encerrado".to_string(), "conflict"),
        };
        handle.block_on(async move {
            let mut jar: CookieJar = CookieJar::new();
            let (result, final_url) =
                probe_remote_core(&client, &url, &headers, &mut jar, provider).await;
            match result {
                Ok(internal) => ProbeOutcome {
                    final_url: internal.probe.final_url.clone(),
                    cookies_json: internal.probe.cookies_json.clone(),
                    probe: Some(internal.probe),
                    error: None,
                    error_code: None,
                    confirmed: internal.confirmed,
                    unconfirmed_reason: internal.unconfirmed_reason,
                },
                Err(err) => ProbeOutcome {
                    probe: None,
                    error: Some(err.message().to_string()),
                    error_code: Some(err.code().to_string()),
                    final_url,
                    cookies_json: serialize_jar(&jar),
                    confirmed: false,
                    unconfirmed_reason: None,
                },
            }
        })
    }

    pub fn shutdown(&self) {
        self.stopped.store(true, Ordering::Relaxed);
        for ctl in self.tasks.lock_recover().values() {
            ctl.request_cancel();
        }
        // Solta pools/TLS ociosos já: Arc em uso por uma requisição
        // terminando continua vivo só até ela acabar, mas o cache não
        // segura conexão nenhuma depois do shutdown.
        self.clients.lock_recover().clear();
        if let Some(rt) = self.runtime.lock_recover().take() {
            rt.shutdown_background();
        }
    }

    fn new_id(&self) -> String {
        let n = self.counter.fetch_add(1, Ordering::Relaxed);
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.subsec_nanos() as u64)
            .unwrap_or(0);
        format!("{}-{}-{:x}", now_ms(), n, nanos ^ (n.wrapping_mul(0x9E3779B97F4A7C15)))
    }

    // ---------- execução ----------

    /// Executa um download já claimado pelo tick (running=true e status
    /// DOWNLOADING gravados lá). Ao sair, libera o slot, sinaliza o ack
    /// para um delete que esteja aguardando e chama o tick para admitir
    /// o próximo da fila (pausado/cancelado não ocupa slot, B3).
    async fn run_download(self: &Arc<Self>, id: String) {
        let ctl = self.ctl_for(&id, 0);
        // Guard primeiro: ack + tick garantidos em qualquer saída,
        // inclusive panic com unwind dentro do run_inner.
        let engine = self.clone();
        let _stop_guard = WorkerStopGuard::new(ctl.clone(), move || engine.spawn_tick());
        // Versão mudou no meio do download (A4): reinicia limpo — zera
        // grade/progresso/validadores e o run_inner re-sonda e baixa a
        // versão nova do zero, em vez de misturar bytes. Teto de 2
        // reinícios: o 1º adota o validador novo no re-probe; o 2º roda sem
        // If-Range (servidor que responde 200 a Range+If-Range sem ter
        // mudado cai no fallback single). Mudança repetida vira FAILED
        // limpo, nunca loop infinito nem arquivo misturado.
        let mut restarts = 0u32;
        let result = loop {
            match self.run_inner(&id, &ctl).await {
                Err(e)
                    if e.msg.starts_with(VERSION_CHANGED)
                        && !ctl.cancelled()
                        && restarts < 2 =>
                {
                    restarts += 1;
                    let _ = self.db.replace_chunks(&id, &[]);
                    *ctl.chunks.lock_recover() = None;
                    ctl.downloaded.store(0, Ordering::Relaxed);
                    if let Some(target) = ctl.target.lock_recover().clone() {
                        let _ = target.set_len(0);
                    }
                    let _ = self.db.set_fields(
                        &id,
                        None,
                        Some(-1),
                        Some(0),
                        None,
                        Some(None),
                        Some(None),
                        None,
                        Some(Some(
                            "arquivo mudou no servidor: recomeçando do zero".to_string(),
                        )),
                        None,
                        Some(0),
                        None,
                    );
                    if restarts == 2 {
                        ctl.suppress_if_range.store(true, Ordering::Relaxed);
                    }
                    self.db.log(
                        &id,
                        "versão mudou durante o download (If-Range/ETag): reiniciando limpo",
                    );
                    self.emit_force(&id);
                }
                Err(e) if e.msg.starts_with(VERSION_CHANGED) => {
                    break Err(CoreError::http(
                        "arquivo mudou no servidor repetidamente durante o download; \
                         tente de novo",
                    ));
                }
                other => break other,
            }
        };
        if let Err(err) = result {
            let msg = err.msg.clone();
            if !ctl.cancelled() {
                // FAILED condicional: não sobrescreve PAUSED/CANCELLED que
                // tenham vencido a corrida no fim da execução.
                let moved = self
                    .db
                    .transition_status(&id, &[st::DOWNLOADING, st::VERIFYING], st::FAILED)
                    .unwrap_or(false);
                if moved {
                    // Mensagem de espera de retry não sobrevive ao
                    // FAILED: ela descrevia uma espera que acabou.
                    let stale_retry_message = self
                        .db
                        .get(&id)
                        .ok()
                        .flatten()
                        .and_then(|row| row.message)
                        .is_some_and(|m| m.starts_with(RETRY_WAIT_MESSAGE_PREFIX));
                    // Erro + código num UPDATE só: morte do processo
                    // no meio não deixa mensagem nova com código velho.
                    let _ = self.db.set_error_with_code(
                        &id,
                        &msg,
                        err.code(),
                        stale_retry_message,
                    );
                    self.db.log(&id, &format!("erro: {msg}"));
                    self.emit_force(&id);
                }
            }
        }
        // mark_stopped + spawn_tick: responsabilidade do _stop_guard.
    }

    async fn run_inner(self: &Arc<Self>, id: &str, ctl: &Arc<TaskCtl>) -> Result<(), CoreError> {
        // Claim do tick já gravou DOWNLOADING. Se pause/cancel/delete
        // entrou entre o claim e o nascimento do worker, o status não é
        // mais DOWNLOADING (ou o registro sumiu, ou o cancel ligou):
        // sair sem escrever byte nem sobrescrever o estado definitivo.
        let mut row = match self.db.get(id)? {
            Some(row) => row,
            None => return Ok(()),
        };
        if ctl.cancelled() || row.status != st::DOWNLOADING {
            return Ok(());
        }
        // Fase nova da execução (primeira, reinício por
        // VERSION_CHANGED ou fallback): o fatal_stop que parou os
        // workers segmentados não pode condenar esta fase.
        ctl.fatal_stop.store(false, Ordering::Relaxed);
        // Destino resolvido de novo a cada execução (não só no claim):
        // arquivo apagado/substituído entre execuções — ou entre o claim
        // e o nascimento do worker — invalida o cache por caminho, que é
        // reaberto aqui e nos caches (pending_targets + ctl.target).
        // Fallback: fd SAF que só existe no ctl e não está obsoleto.
        let target = match self.target_for_row(id, &row) {
            Some(t) => t,
            None => ctl
                .target
                .lock_recover()
                .clone()
                .filter(|t| !t.is_stale_path())
                .ok_or_else(|| CoreError::conflict("destino indisponível (aguardando o fd do Android)"))?,
        };
        *ctl.target.lock_recover() = Some(target.clone());
        let headers: HashMap<String, String> =
            serde_json::from_str(&row.headers_json).unwrap_or_default();
        let proxy = row
            .proxy
            .clone()
            .or_else(|| self.limits.lock_recover().proxy.clone());
        // Cliente compartilhado (pool/TLS reusados entre probe e
        // download e entre downloads); timeout do probe é por
        // requisição dentro do probe_remote_core.
        let client = self.shared_client(proxy.as_deref())?;
        let probe_client = client.clone();

        // DOWNLOADING já foi gravado pelo claim atômico do tick; aqui só
        // limpa o erro anterior sem tocar no status (pause/cancel que
        // entrar agora grava o dele e não é sobrescrito). Mensagem de
        // espera de retry de uma execução anterior também sai: ela
        // descrevia uma espera que não existe mais.
        let stale_retry_message = row
            .message
            .as_deref()
            .is_some_and(|m| m.starts_with(RETRY_WAIT_MESSAGE_PREFIX));
        self.db.set_fields(
            id,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(None),
            if stale_retry_message {
                Some(None)
            } else {
                None
            },
            None,
            None,
            None,
        )?;
        // Código do erro anterior sai junto da mensagem: código velho
        // contaminava a message informativa no card (auditoria).
        let _ = self.db.set_error_code(id, None);
        self.emit_force(id);

        // Jar persistido (retomada) + sondagem com coleta de Set-Cookie.
        let mut jar = load_jar(&row.jar_json);
        // Sondagem + validação de retomada (Range / ETag / Last-Modified).
        // Probe cancelável e com retry (B4): 429/503/rede espera com
        // backoff + Retry-After em vez de falhar o download na hora;
        // permanente (404/403) falha sem repetir. Pause/cancel/delete
        // não esperam o timeout do probe (até 30 s) nem a espera de
        // retry para o worker parar e liberar o slot/ack.
        // Progresso prévio (retomada): probe NÃO confirmado nunca pode
        // apagá-lo. Com progresso, fallback vira falha retryable —
        // retenta com backoff e, estourando o orçamento, falha com
        // arquivo/grade/downloaded intactos para retomada manual.
        // Erro ao ler a grade NÃO é grade vazia: tratar como vazio
        // deixava um probe não confirmado apagar progresso real.
        // Na dúvida, presume progresso (preserva e retenta).
        let had_prior_progress = row.downloaded_bytes > 0
            || self
                .db
                .load_chunks(id)
                .map(|chunks| !chunks.is_empty())
                .unwrap_or(true);
        let mut probe_retry = RetryState::default();
        let probe = loop {
            if !self.wait_retry_cooldown(id, ctl).await {
                if ctl.fatal_stop.load(Ordering::Relaxed) && !ctl.cancelled() {
                    return Err(CoreError::io("parada fatal de outro worker durante o probe"));
                }
                return Ok(());
            }
            let result = tokio::select! {
                _ = ctl.wait_cancelled() => return Ok(()),
                _ = ctl.wait_fatal_stop() => {
                    return Err(CoreError::io(
                        "parada fatal de outro worker durante o probe",
                    ))
                }
                probe = probe_remote_internal_with_jar(&probe_client, &row.url, &headers, &mut jar) => probe,
            };
            match result {
                Ok(internal) if internal.confirmed || !had_prior_progress => {
                    break internal.probe
                }
                Ok(internal) => {
                    let reason = internal
                        .unconfirmed_reason
                        .unwrap_or_else(|| "probe não confirmado".to_string());
                    let message = format!(
                        "{reason}: retomada preservada sem apagar progresso"
                    );
                    if !self
                        .retry_after_failure(
                            id,
                            ctl,
                            &mut probe_retry,
                            &message,
                            crate::model::ErrorKind::Http,
                            None,
                            false,
                            0,
                        )
                        .await?
                    {
                        return Ok(());
                    }
                }
                Err(AttemptError::Fatal(err)) => return Err(err),
                Err(AttemptError::Sentinel(message)) => return Err(CoreError::http(message)),
                Err(AttemptError::Retryable {
                    message,
                    kind,
                    retry_after,
                    shared_cooldown,
                }) => {
                    if !self
                        .retry_after_failure(
                            id,
                            ctl,
                            &mut probe_retry,
                            &message,
                            kind,
                            retry_after,
                            shared_cooldown,
                            0,
                        )
                        .await?
                    {
                        return Ok(());
                    }
                }
            }
        };
        if ctl.cancelled() {
            return Ok(());
        }
        if ctl.fatal_stop.load(Ordering::Relaxed) {
            return Err(CoreError::io("parada fatal de outro worker durante o probe"));
        }
        let jar_json = serialize_jar(&jar);
        self.db.set_jar_json(id, &jar_json)?;
        row.jar_json = jar_json;
        let final_url = if probe.final_url.is_empty() {
            row.url.clone()
        } else {
            probe.final_url.clone()
        };
        let mut downloaded = row.downloaded_bytes.max(0);
        if ctl.target_replaced.swap(false, Ordering::Relaxed) {
            // Destino apagado/substituído e reaberto (claim/run_inner):
            // nenhum byte do arquivo atual é provado pelo progresso
            // persistido — recomeça do zero em vez de validar done velho
            // contra o tamanho de um arquivo estranho. Incondicional: a
            // grade pode ter done > 0 com o agregado zerado (falha entre
            // update_chunk_done e o agregado), e o arquivo estranho pode
            // ter lixo dentro do tamanho que a grade "provaria".
            self.db.replace_chunks(id, &[])?;
            downloaded = 0;
            self.db.set_fields(
                id,
                None,
                None,
                Some(0),
                None,
                None,
                None,
                None,
                None,
                None,
                Some(0),
                None,
            )?;
            target.set_len(0)?;
            self.db.log(
                id,
                "arquivo de destino foi apagado/substituído: recomeçando do zero",
            );
        }
        // Incondicional, como target_replaced acima: a grade pode ter
        // done > 0 com o agregado zerado (falha entre update_chunk_done
        // e o agregado). Condicionar o reset a downloaded > 0 validaria
        // done da versão antiga contra o arquivo novo e misturaria
        // versões (changed) ou retomaria sem Range sobre bytes velhos.
        let had_progress = downloaded > 0
            || self
                .db
                .load_chunks(id)
                .map(|chunks| !chunks.is_empty())
                .unwrap_or(true);
        let changed = validator_changed(&row, &probe);
        if changed {
            self.db.replace_chunks(id, &[])?;
            downloaded = 0;
            // Consistência com a grade limpa: nenhum segmento ativo.
            self.db.set_fields(
                id, None, None, None, None, None, None, None, None, None, Some(0), None,
            )?;
            target.set_len(0)?;
            if had_progress {
                self.db.log(id, "remoto mudou (ETag/tamanho): recomeçando do zero");
            }
        }
        if !probe.supports_ranges {
            self.db.replace_chunks(id, &[])?;
            downloaded = 0;
            target.set_len(0)?;
            if had_progress {
                let msg = "servidor sem suporte a Range: retomada impossível, recomeçando";
                self.db.set_fields(
                    id, None, None, None, None, None, None, None,
                    Some(Some(msg.to_string())), None, Some(0), None,
                )?;
                self.db.log(id, msg);
            }
        }
        // Retomada íntegra (A5): o estado persistido só vale com lastro no
        // arquivo real. done de segmento além do tamanho em disco (arquivo
        // truncado, apagado, ou bytes que a queda de energia não gravou) é
        // rebaixado e baixado de novo; downloaded é recalculado do que é
        // provado. O custo é um metadata (len via target, vale para SAF/fd)
        // — ler o arquivo inteiro para caçar buracos de zeros custaria o
        // download todo e não distinguiria zero legítimo; quem fecha essa
        // porta é o sync_data antes de persistir done (persist_*_progress)
        // e o SHA-256 final quando configurado.
        let file_len = target.len().max(0);
        if probe.supports_ranges && probe.total_bytes > 0 {
            // Erro de leitura propaga: grade vazia presumida
            // descartaria progresso sem prova de que ele não existe.
            let persisted = self.db.load_chunks(id)?;
            if persisted.is_empty() {
                if downloaded > 0 {
                    // downloaded sem grade de segmentos não tem lastro:
                    // o segmentado reparticionaria do zero de qualquer jeito.
                    self.db
                        .log(id, "retomada sem grade de segmentos: progresso descartado");
                    downloaded = 0;
                }
            } else {
                match validate_resume_chunks(&persisted, probe.total_bytes, file_len) {
                    Some((proven, sum, demoted)) => {
                        if demoted || sum != downloaded {
                            self.db.replace_chunks(id, &proven)?;
                            if demoted {
                                self.db.log(
                                    id,
                                    &format!(
                                        "arquivo em disco tem {file_len} bytes: \
                                         segmentos sem lastro rebaixados na retomada"
                                    ),
                                );
                            }
                        }
                        downloaded = sum;
                    }
                    None => {
                        // Grade inconsistente (buraco/sobreposição/fora do
                        // total): nenhum done dela é confiável.
                        self.db.replace_chunks(id, &[])?;
                        downloaded = 0;
                        self.db
                            .log(id, "grade de segmentos inconsistente: recomeçando");
                    }
                }
            }
        } else {
            // Execução single (sem Range ou total desconhecido, ex. probe
            // 206 com Content-Range bytes 0-0/*): single não usa grade, e a grade
            // persistida de uma execução segmentada anterior NÃO pode
            // sobreviver. O single sobrescreve bytes a partir do agregado;
            // se pausar e a retomada seguinte voltar a ser segmentada, a
            // grade velha seria validada pelo tamanho e os segmentos
            // "done" misturariam as duas versões. Limpar sempre.
            self.db.replace_chunks(id, &[])?;
            *ctl.chunks.lock_recover() = None;
            if downloaded > 0 {
                let proven = proven_single_downloaded(downloaded, file_len, probe.total_bytes);
                if proven < downloaded {
                    self.db.log(
                        id,
                        &format!(
                            "arquivo em disco tem {file_len} bytes: retomada rebaixada \
                             de {downloaded} para {proven}"
                        ),
                    );
                    downloaded = proven;
                }
            }
        }
        ctl.downloaded.store(downloaded, Ordering::Relaxed);
        // Mudança detectada: o validador é só o do probe. Reter o ETag/
        // Last-Modified velho quando o probe não traz um faria o If-Range
        // da execução nova apontar para a versão anterior.
        let etag = if changed {
            probe.etag.clone()
        } else {
            probe.etag.clone().or_else(|| row.etag.clone())
        };
        let last_modified = if changed {
            probe.last_modified.clone()
        } else {
            probe
                .last_modified
                .clone()
                .or_else(|| row.last_modified.clone())
        };
        self.db.set_fields(
            id,
            None,
            Some(probe.total_bytes),
            Some(downloaded),
            Some(probe.supports_ranges),
            Some(etag.clone()),
            Some(last_modified.clone()),
            None,
            if had_progress && changed {
                Some(Some("arquivo do servidor mudou: recomeçado".to_string()))
            } else {
                None
            },
            None,
            // Single não tem segmentos: grade limpa acima, total zerado.
            if probe.supports_ranges && probe.total_bytes > 0 {
                None
            } else {
                Some(0)
            },
            None,
        )?;
        row.total_bytes = probe.total_bytes;
        row.downloaded_bytes = downloaded;
        row.supports_ranges = probe.supports_ranges;
        row.etag = etag;
        row.last_modified = last_modified;
        // Validador para If-Range/ETag nas requisições Range (A4).
        let validator = RangeValidator {
            if_range: if ctl.suppress_if_range.load(Ordering::Relaxed) {
                None
            } else {
                if_range_value(row.etag.as_deref(), row.last_modified.as_deref())
            },
            etag: row.etag.clone(),
        };

        // Espaço livre antes de escrever qualquer byte.
        if probe.total_bytes > downloaded && probe.total_bytes > 0 {
            let free = target.free_space();
            let need = probe.total_bytes - downloaded;
            if free >= 0 && free < need + 1_000_000 {
                return Err(CoreError::io(format!(
                    "espaço livre insuficiente: faltam {} bytes",
                    (need + 1_000_000 - free).max(0)
                )));
            }
        }

        let per_item = Arc::new(RateLimiter::new(row.per_item_speed_bps));
        let mut header_map = build_headers(&headers)?;
        // Requisições de download vão direto para o final_url. Credenciais
        // originais só seguem para host exato e sem downgrade https->http;
        // cookies do jar do host final (coletados no probe) são mesclados no
        // header Cookie para o host final.
        let parsed_original = reqwest::Url::parse(&row.url).ok();
        let parsed_final = reqwest::Url::parse(&final_url).ok();
        let original_scheme = parsed_original
            .as_ref()
            .map(|u| u.scheme().to_ascii_lowercase())
            .unwrap_or_default();
        let original_host = parsed_original
            .as_ref()
            .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
            .unwrap_or_default();
        let final_scheme = parsed_final
            .as_ref()
            .map(|u| u.scheme().to_ascii_lowercase())
            .unwrap_or_default();
        let final_host = parsed_final
            .as_ref()
            .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
            .unwrap_or_default();
        let final_path = parsed_final
            .as_ref()
            .map(|u| u.path().to_string())
            .unwrap_or_else(|| "/".to_string());
        let creds_allowed = is_same_host_no_downgrade(
            &original_scheme,
            &original_host,
            parsed_original
                .as_ref()
                .map(|u| effective_port(u))
                .unwrap_or(0),
            &final_scheme,
            &final_host,
            parsed_final
                .as_ref()
                .map(|u| effective_port(u))
                .unwrap_or(0),
        );
        let downgrade = original_scheme.eq_ignore_ascii_case("https")
            && final_scheme.eq_ignore_ascii_case("http");
        let mut merged_cookies: HashMap<String, String> = HashMap::new();
        if !downgrade {
            if creds_allowed {
                if let Some(text) = header_map.get("cookie").and_then(|v| v.to_str().ok()) {
                    merged_cookies.extend(parse_cookie_pairs(text));
                }
            }
            let jar_cookies = jar_cookie_pairs_for_request(
                &jar,
                &final_host,
                &final_scheme,
                &final_path,
                now_ms() / 1000,
            );
            for (k, v) in jar_cookies {
                merged_cookies.insert(k, v);
            }
        }
        if !creds_allowed {
            // Host final diferente (ou downgrade): só a allowlist viaja;
            // o Cookie abaixo é remontado só com o jar do host final.
            retain_cross_host_headers(&mut header_map, &final_scheme);
        }
        match format_cookie_header(&merged_cookies) {
            Some(value) => {
                header_map.insert(HeaderName::from_static("cookie"), value);
            }
            None => {
                let _ = header_map.remove("cookie");
            }
        }

        if probe.total_bytes == 0 {
            // Só truncar se houver cauda: provider SAF que recusa ftruncate
            // não derruba arquivo já vazio (mesmo cuidado dos outros caminhos).
            if target.len() != 0 {
                target.set_len(0)?;
            }
            ctl.downloaded.store(0, Ordering::Relaxed);
            self.db.set_fields(id, None, None, Some(0), None, None, None, None, None, None, None, None,)?;
        } else if probe.supports_ranges && probe.total_bytes > 0 {
            match self
                .download_segmented(
                    id,
                    ctl,
                    &client,
                    &header_map,
                    &target,
                    &per_item,
                    &row,
                    probe.total_bytes,
                    &final_url,
                    &validator,
                )
                .await
            {
                Ok(()) => {}
                Err(e) if e.msg.starts_with("RANGE_IGNORED") => {
                    if ctl.cancel.load(Ordering::Relaxed) {
                        return Ok(());
                    }
                    // Fallback: servidor ignorou o Range no meio do download.
                    // Zera o destino e refaz em modo single (1 conexão).
                    self.db.replace_chunks(id, &[])?;
                    *ctl.chunks.lock_recover() = None;
                    target.set_len(0)?;
                    ctl.downloaded.store(0, Ordering::Relaxed);
                    let msg = "servidor ignorou Range no meio: recomeçando em 1 conexão";
                    self.db.set_fields(
                        id, None, None, Some(0), Some(false), None, None, None,
                        Some(Some(msg.to_string())), None, Some(0), None,
                    )?;
                    self.db.log(id, msg);
                    row.supports_ranges = false;
                    row.downloaded_bytes = 0;
                    // O fatal_stop parou os workers segmentados; o
                    // fallback single é fase nova, não herda a parada.
                    ctl.fatal_stop.store(false, Ordering::Relaxed);
                    self.download_single(
                        id, ctl, &client, &header_map, &target, &per_item, &row, &final_url,
                        &validator,
                    )
                    .await?;
                }
                Err(e) => return Err(e),
            }
        } else {
            self.download_single(
                id, ctl, &client, &header_map, &target, &per_item, &row, &final_url, &validator,
            )
            .await?;
        }

        if ctl.fatal_stop.load(Ordering::Relaxed) && !ctl.cancelled() {
            // Fatal relançado durante a fase (worker segmentado que
            // errou depois do clear do fallback): concluir aqui
            // marcaria COMPLETED sobre arquivo incompleto.
            return Err(CoreError::io("parada fatal de outro worker durante o download"));
        }
        if ctl.cancel.load(Ordering::Relaxed) {
            // Pausa/cancelamento já gravaram o estado definitivo. Snapshot
            // ANTES do sync e persistência só se ele confirmou (A5): o que
            // o DB afirmar como baixado tem que estar durável no disco.
            // Sync falhando, o DB fica com o progresso anterior (seguro:
            // a retomada rebaixa o que não tiver lastro).
            let chunk_snapshot: Vec<(i32, i64)> = ctl
                .chunks
                .lock_recover()
                .clone()
                .map(|states| {
                    states
                        .lock_recover()
                        .iter()
                        .map(|s| (s.idx, s.done.load(Ordering::Relaxed)))
                        .collect()
                })
                .unwrap_or_default();
            let dl = ctl.downloaded.load(Ordering::Relaxed);
            if target.sync() {
                for (idx, done) in chunk_snapshot {
                    let _ = self.db.update_chunk_done(id, idx, done);
                }
                let _ = self.db.set_fields(id, None, None, Some(dl), None, None, None, None, None, None, None, None,);
            }
            self.emit_force(id);
            return Ok(());
        }

        if probe.total_bytes > 0 {
            // Segmentos/single já conferiram os bytes; aqui só remove uma
            // eventual cauda antiga além do total antes de verificar/concluir,
            // para o arquivo final ter exatamente total_bytes.
            if target.len() != probe.total_bytes {
                target.set_len(probe.total_bytes as u64)?;
            }
            ctl.downloaded.store(probe.total_bytes, Ordering::Relaxed);
        }

        // Conferência opcional de SHA-256.
        if let Some(expected) = &row.expected_sha256 {
            if !expected.trim().is_empty() {
                // VERIFYING condicional: se pause/cancel venceu, não
                // sobrescreve nem segue para um COMPLETED tardio.
                if !self
                    .db
                    .transition_status(id, &[st::DOWNLOADING], st::VERIFYING)?
                {
                    return Ok(());
                }
                self.emit_force(id);
                // SHA fora do worker async (spawn_blocking, A7): ler e
                // hashear gigabytes não segura thread do runtime nem
                // atrasa os outros downloads. Cancelável por bloco:
                // pause/cancel/delete em VERIFYING param a conferência
                // no próximo bloco e o ack do delete não espera o
                // arquivo inteiro. Cancelado não é erro nem COMPLETED:
                // o estado definitivo já foi gravado por quem pausou.
                let sha_target = target.clone();
                let sha_ctl = ctl.clone();
                let sha_total = probe.total_bytes;
                let actual = tokio::task::spawn_blocking(move || {
                    sha256_of_target(&sha_target, sha_total, &sha_ctl.cancel)
                })
                .await
                .map_err(|e| CoreError::io(format!("verificação SHA-256 interrompida: {e}")))??;
                let Some(actual) = actual else {
                    return Ok(());
                };
                let _ = self.db.set_fields(
                    id, None, None, None, None, None, None, None, None, Some(Some(actual.clone())),
                    None, None,
                );
                if !actual.eq_ignore_ascii_case(expected.trim()) {
                    return Err(CoreError::io(format!(
                        "SHA-256 não confere (esperado {expected}, veio {actual})"
                    )));
                }
            }
        }

        if ctl.cancelled() {
            return Ok(());
        }
        // Fechamento: sync sem teto antes do COMPLETED. Falha aqui não
        // derruba um download já conferido (provider SAF pode recusar
        // fdatasync); os bytes estão no arquivo visível, só a durabilidade
        // contra queda de energia fica por conta do sistema.
        let _ = target.sync();
        let total = if probe.total_bytes > 0 {
            probe.total_bytes
        } else {
            ctl.downloaded.load(Ordering::Relaxed)
        };
        // COMPLETED condicional (B1): pause/cancel/delete que gravou
        // primeiro vence; concluir por cima dele ressuscitaria o item.
        if !self
            .db
            .transition_status(id, &[st::DOWNLOADING, st::VERIFYING], st::COMPLETED)?
        {
            return Ok(());
        }
        self.db.set_fields(
            id,
            None,
            Some(total),
            Some(total),
            None, None, None, Some(None), Some(None), None, None, None,
        )?;
        let _ = self.db.set_error_code(id, None);
        self.db.log(id, "concluído");
        self.emit_force(id);
        Ok(())
    }

    async fn download_segmented(
        self: &Arc<Self>,
        id: &str,
        ctl: &Arc<TaskCtl>,
        client: &Client,
        header_map: &HeaderMap,
        target: &Arc<Target>,
        per_item: &Arc<RateLimiter>,
        row: &DownloadRow,
        total: i64,
        final_url: &str,
        validator: &RangeValidator,
    ) -> Result<(), CoreError> {
        // Fase nova: guard de conexão de fase anterior abortada
        // (drop tardio) não decrementa a contagem desta fase.
        ctl.conn_reset();
        // Grade de segmentos reutilizada na retomada (já validada contra o
        // arquivo em disco no run_inner, A5); refeita se ausente/inconsistente.
        let persisted = self.db.load_chunks(id)?;
        let chunks = match validate_resume_chunks(&persisted, total, target.len().max(0)) {
            Some((proven, _, _)) => proven,
            None => {
                let fresh = partition(total, row.connections);
                self.db.replace_chunks(id, &fresh)?;
                self.db.set_fields(
                    id, None, None, None, None, None, None, None, None, None,
                    Some(fresh.len() as i32), None,
                )?;
                fresh
            }
        };
        let states: Arc<Mutex<Vec<Arc<ChunkState>>>> = Arc::new(Mutex::new(
            chunks
                .into_iter()
                .map(|c| {
                    Arc::new(ChunkState {
                        idx: c.idx,
                        start: c.start_bytes,
                        end: AtomicI64::new(c.end_bytes),
                        done: AtomicI64::new(c.done_bytes),
                        running: Mutex::new(false),
                        account_lock: Mutex::new(()),
                    })
                })
                .collect(),
        ));
        *lock_recover(&ctl.chunks) = Some(states.clone());
        let conns = (row.connections.clamp(1, 32)) as usize;
        let first_error: Arc<Mutex<Option<CoreError>>> = Arc::new(Mutex::new(None));

        // Handles com cancel+abort no Drop SOMENTE enquanto armado:
        // se esta task panicar/for abortada enquanto aguarda os
        // workers, eles são sinalizados em vez de ficarem destacados
        // baixando sem pai (WorkerStopGuard marcaria parado com chunk
        // ainda vivo). O guard é DESARMADO assim que todos os handles
        // foram aguardados: sem isso (rodada 2) o Drop no fim da
        // função ligava o cancel mesmo no sucesso e o download
        // segmentado concluído nunca virava COMPLETED (preso em
        // DOWNLOADING), e o fallback RANGE_IGNORED morria junto.
        // Os handles ficam no vetor durante o await (`iter_mut`, não
        // `drain`): o handle corrente também precisa do abort se o
        // pai for abortado no meio da espera — solto do vetor, o Drop
        // dele só destacaria a task.
        // Limite honesto: abort é assíncrono (entrega no próximo
        // await) e o cancel é checado entre pedaços — um write_at já
        // em curso pode terminar depois do ack do delete. Isto é só a
        // rede do caminho de panic/abort, não uma garantia de zero
        // escrita; pausa/cancel manual não passam por aqui (os
        // workers veem o cancel, terminam, o laço completa e desarma).
        struct AbortHandles {
            handles: Vec<tokio::task::JoinHandle<()>>,
            ctl: Arc<TaskCtl>,
            armed: bool,
        }
        impl Drop for AbortHandles {
            fn drop(&mut self) {
                if !self.armed {
                    return;
                }
                self.ctl.request_cancel();
                for h in &self.handles {
                    h.abort();
                }
            }
        }
        let mut handles = AbortHandles {
            handles: Vec::new(),
            ctl: ctl.clone(),
            armed: true,
        };
        for worker_index in 0..conns {
            let me = self.clone();
            let ctl = ctl.clone();
            let client = client.clone();
            let headers = header_map.clone();
            let target = target.clone();
            let per_item = per_item.clone();
            let states = states.clone();
            let first_error = first_error.clone();
            let id_owned = id.to_string();
            let url_owned = final_url.to_string();
            let validator = validator.clone();
            handles.handles.push(tokio::spawn(async move {
                // Panic de filho é capturado AQUI, no spawn — não
                // quando o pai chega ao handle dele na espera
                // sequencial. Sem isto (B5), panic fora do índice 0
                // só ligava o fatal_stop depois de o pai aguardar os
                // handles anteriores, mas o sobrevivente podia estar
                // preso na espera de cauda (chunk do panificado
                // `running=true`, indivisível) esperando justamente
                // esse fatal_stop: deadlock até pausa manual. Com a
                // captura, o panic registra o erro e liga o
                // fatal_stop na hora, qualquer que seja o índice; o
                // ChunkClaimGuard já liberou o chunk no unwind e os
                // sobreviventes acordam (cauda/permit/stream veem
                // fatal) e terminam, destravando a espera do pai.
                // `lock_recover`: o panic pode ter envenenado o
                // first_error segurando-o.
                let result = std::panic::AssertUnwindSafe(me.worker_loop(
                    worker_index,
                    &id_owned, &ctl, &client, &headers, &target, &per_item, &states, &first_error,
                    total,
                    &url_owned,
                    &validator,
                ))
                .catch_unwind()
                .await;
                if result.is_err() {
                    {
                        let mut slot = lock_recover(&first_error);
                        if slot.is_none() {
                            *slot = Some(CoreError::io(
                                "worker de segmento interrompido inesperadamente",
                            ));
                        }
                    }
                    ctl.request_fatal_stop();
                }
            }));
        }
        for h in handles.handles.iter_mut() {
            if let Err(e) = h.await {
                // Panic de worker não é sucesso: sem isto, o erro
                // sumia e só o "segmentos incompletos" genérico (ou
                // nada, se o chunk já estava done) aparecia.
                if e.is_panic() {
                    // Rede residual: o wrapper do spawn já captura o
                    // panic do worker_loop; isto cobre panic fora
                    // dele (ex.: Drop de captura). lock_recover: o
                    // panic pode ter envenenado o first_error e o pai
                    // não pode panicar no unwrap aqui.
                    let mut slot = lock_recover(&first_error);
                    if slot.is_none() {
                        *slot = Some(CoreError::io(
                            "worker de segmento interrompido inesperadamente",
                        ));
                    }
                    ctl.request_fatal_stop();
                }
            }
        }
        // Todos os workers aguardados (sucesso, erro, panic de filho,
        // pausa/cancel manual): nenhum filho vivo para abortar e
        // nenhum cancel espúrio a ligar no Drop.
        handles.armed = false;
        if ctl.cancel.load(Ordering::Relaxed) {
            return Ok(());
        }
        if let Some(err) = lock_recover(&first_error).clone() {
            return Err(err);
        }
        // Só conclui se todos os segmentos fecharam 100%.
        let incomplete = lock_recover(&states).iter().any(|s| !s.is_done());
        if incomplete && !ctl.cancel.load(Ordering::Relaxed) {
            return Err(CoreError::io("segmentos incompletos ao final"));
        }
        Ok(())
    }

    /// Divisão de cauda (ciclo 6): escolhe o segmento EM ANDAMENTO com
    /// maior restante, encurta o fim dele pela metade do restante e
    /// cria a metade final como segmento novo, já reivindicado para
    /// quem chamou. A grade nova é persistida em transação ANTES de o
    /// fim vivo encurtar: queda entre os dois deixa grade persistida
    /// válida (contígua) e a retomada segue dela. O dono do segmento
    /// encurtado relê o fim a cada pedaço e a contabilidade dele é
    /// limitada ao novo fim (account_chunk_bytes), então nenhum byte
    /// é contado em dobro; bytes que ele já escreveu além do corte
    /// são os bytes certos nos offsets certos e o novo dono os
    /// reescreve contando uma vez só. None = nada divisível agora.
    fn try_split_tail(
        &self,
        id: &str,
        ctl: &TaskCtl,
        states: &Arc<Mutex<Vec<Arc<ChunkState>>>>,
    ) -> Option<Arc<ChunkState>> {
        // Só divisores disputam split_lock. Com ele, idx/comprimento da
        // grade ficam estáveis mesmo soltando o lock de `states` durante
        // a transação: nenhum outro caminho insere/remove segmento vivo.
        let _split = lock_recover(&ctl.split_lock);
        let (candidate, new_idx, segments_total) = {
            let states = lock_recover(states);
            if states.len() >= TAIL_SPLIT_MAX_CHUNKS {
                return None;
            }
            let candidate = states
                .iter()
                .filter(|s| *lock_recover(&s.running) && !s.is_done())
                .max_by_key(|s| s.remaining())?
                .clone();
            let new_idx = states.iter().map(|s| s.idx).max().unwrap_or(-1) + 1;
            (candidate, new_idx, states.len() as i32 + 1)
        };
        // A partir daqui a grade está livre: claim/conclusão dos outros
        // workers não esperam SQLite. account_lock continua necessário
        // até publicar o novo fim, mas ele só pausa a CONTABILIDADE do
        // dono (write_at dele segue), garantindo que o corte nunca
        // fique abaixo de bytes já contados.
        let _account = lock_recover(&candidate.account_lock);
        let done = candidate.done.load(Ordering::Relaxed);
        let (new_end, new_start) = split_point(candidate.start, done, candidate.end())?;
        let new_chunk = ChunkInfo {
            idx: new_idx,
            start_bytes: new_start,
            end_bytes: candidate.end(),
            done_bytes: 0,
        };
        self.db
            .split_chunk(id, candidate.idx, new_end, &new_chunk, segments_total)
            .ok()?;
        candidate.end.store(new_end, Ordering::Relaxed);
        let state = Arc::new(ChunkState {
            idx: new_idx,
            start: new_start,
            end: AtomicI64::new(new_chunk.end_bytes),
            done: AtomicI64::new(0),
            running: Mutex::new(true),
            account_lock: Mutex::new(()),
        });
        lock_recover(states).push(state.clone());
        Some(state)
    }

    /// Permissão do orçamento global de sockets, em fatias de
    /// 100 ms para perceber cancel/fatal enquanto espera. None =
    /// parar (cancelado, fatal ou semáforo fechado no shutdown).
    async fn acquire_segment_permit(
        &self,
        ctl: &TaskCtl,
    ) -> Option<tokio::sync::OwnedSemaphorePermit> {
        loop {
            if ctl.cancel.load(Ordering::Relaxed)
                || ctl.fatal_stop.load(Ordering::Relaxed)
            {
                return None;
            }
            match tokio::time::timeout(
                Duration::from_millis(100),
                self.segment_permits.clone().acquire_owned(),
            )
            .await
            {
                Ok(Ok(permit)) => return Some(permit),
                Ok(Err(_)) => return None,
                Err(_) => continue,
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn worker_loop(
        self: &Arc<Self>,
        worker_index: usize,
        id: &str,
        ctl: &Arc<TaskCtl>,
        client: &Client,
        headers: &HeaderMap,
        target: &Arc<Target>,
        per_item: &Arc<RateLimiter>,
        states: &Arc<Mutex<Vec<Arc<ChunkState>>>>,
        first_error: &Arc<Mutex<Option<CoreError>>>,
        total: i64,
        final_url: &str,
        validator: &RangeValidator,
    ) {
        // worker_index só é usado pelo gancho de panic de teste (B5).
        #[cfg(not(test))]
        let _ = worker_index;
        // Freio da divisão de cauda por worker: tentar no máximo a cada
        // 500 ms (divisão que falha no DB não vira martelo de transação).
        let mut last_split_try = Instant::now() - Duration::from_secs(1);
        loop {
            if ctl.cancel.load(Ordering::Relaxed) {
                return;
            }
            if lock_recover(first_error).is_some() {
                return;
            }
            if lock_recover(states).iter().all(|s| s.is_done()) {
                return;
            }
            // Orçamento global de sockets: espera permissão ANTES de
            // reivindicar segmento. Fatias de 100 ms para perceber
            // conclusão/cancel/fatal sem segurar permissão à toa. A
            // permissão é SOLTA nas esperas sem socket (cooldown/
            // backoff dentro de download_chunk, cauda sem segmento
            // abaixo): 64 workers dormindo em Retry-After famintavam
            // downloads de outro host sem usar socket nenhum. Com
            // socket aberto (inclusive espera de rate-limit no meio
            // do stream) ela fica — é orçamento de sockets.
            let mut permit = Some(loop {
                if ctl.cancel.load(Ordering::Relaxed)
                    || ctl.fatal_stop.load(Ordering::Relaxed)
                    || lock_recover(first_error).is_some()
                    || lock_recover(states).iter().all(|s| s.is_done())
                {
                    return;
                }
                match tokio::time::timeout(
                    Duration::from_millis(100),
                    self.segment_permits.clone().acquire_owned(),
                )
                .await
                {
                    Ok(Ok(permit)) => break permit,
                    Ok(Err(_)) => return, // semáforo fechado (shutdown)
                    Err(_) => continue,
                }
            });
            // Roubo de trabalho: pega o próximo segmento livre. A conexão mais
            // rápida ajuda a mais lenta pegando os segmentos que faltam.
            let claim: Option<Arc<ChunkState>> = {
                let states = lock_recover(states);
                let mut found = None;
                for s in states.iter() {
                    if s.is_done() {
                        continue;
                    }
                    let mut running = lock_recover(&s.running);
                    if !*running {
                        *running = true;
                        found = Some(s.clone());
                        break;
                    }
                }
                found
            };
            let chunk = match claim {
                Some(c) => c,
                None => {
                    // Sem segmento livre: se todos concluíram, sai. Senão
                    // é a cauda — divide o segmento em andamento com
                    // maior restante e trabalha na metade final em vez
                    // de ficar ocioso esperando o mais lento.
                    if lock_recover(states).iter().all(|s| s.is_done()) {
                        return;
                    }
                    if last_split_try.elapsed() >= Duration::from_millis(500) {
                        last_split_try = Instant::now();
                        if let Some(c) = self.try_split_tail(id, ctl, states) {
                            c
                        } else {
                            // Sem segmento e sem socket: não segura
                            // permissão dormindo na cauda.
                            drop(permit.take());
                            tokio::select! {
                                _ = ctl.wait_cancelled() => return,
                                _ = ctl.wait_fatal_stop() => return,
                                _ = tokio::time::sleep(Duration::from_millis(30)) => {}
                            }
                            continue;
                        }
                    } else {
                    drop(permit.take());
                    tokio::select! {
                        _ = ctl.wait_cancelled() => return,
                        _ = ctl.wait_fatal_stop() => return,
                        _ = tokio::time::sleep(Duration::from_millis(30)) => {}
                    }
                    continue;
                }
                }
            };
            // Guard de posse: libera running/active_conns também no
            // unwind de panic (B5); o reset manual antigo era pulado.
            let _claim_guard = ChunkClaimGuard::new(chunk.clone(), ctl.clone());
            // Bool ligado antes: o guard temporário do gancho não
            // pode viver durante o panic (envenenaria o próprio
            // gancho; o panic é segurando o first_error, só ele).
            #[cfg(test)]
            let test_panic = worker_index == 1
                && lock_recover(&TEST_PANIC_DOWNLOAD).as_deref() == Some(id);
            #[cfg(test)]
            if test_panic {
                // Panic segurando o first_error: envenena o lock, o
                // agravante do B5. O guard acima libera o chunk no
                // unwind; o wrapper do spawn registra o erro com
                // lock_recover e liga o fatal_stop.
                let _held = lock_recover(first_error);
                panic!("panic forçado de worker segmentado (teste B5)");
            }
            let res = self
                .download_chunk(
                    id, ctl, client, headers, target, per_item, &chunk, total, final_url,
                    validator, &mut permit,
                )
                .await;
            // _claim_guard solta running/active_conns ao sair do
            // escopo (inclusive no `return` abaixo e em panic).
            if let Err(e) = res {
                let mut slot = lock_recover(first_error);
                if slot.is_none() {
                    *slot = Some(e);
                }
                drop(slot);
                // Para os outros workers já: sem isto eles seguiriam
                // pedindo (e esperando retry) num download já condenado
                // pelo primeiro erro — martelando o servidor à toa.
                ctl.request_fatal_stop();
                return;
            }
        }
    }

    #[allow(clippy::too_many_arguments)]

    async fn download_chunk(
        self: &Arc<Self>,
        id: &str,
        ctl: &Arc<TaskCtl>,
        client: &Client,
        headers: &HeaderMap,
        target: &Arc<Target>,
        per_item: &Arc<RateLimiter>,
        chunk: &ChunkState,
        total: i64,
        final_url: &str,
        validator: &RangeValidator,
        permit: &mut Option<tokio::sync::OwnedSemaphorePermit>,
    ) -> Result<(), CoreError> {
        let mut retry = RetryState::default();
        loop {
            if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
                return Ok(());
            }
            let done = chunk.done.load(Ordering::Relaxed);
            if done >= chunk.len() {
                return Ok(());
            }
            // Cooldown compartilhado (429/503) é espera sem socket:
            // solta a permissão antes de dormir e readquire para a
            // tentativa. Só dorme se o cooldown já está ativo nesta
            // checagem: chamar a espera incondicionalmente abria a
            // janela de o cooldown nascer entre a checagem e o sono
            // interno, dormindo COM a permissão. Cooldown que nasce
            // depois da checagem é best-effort (a requisição sai; o
            // próximo laço respeita). O segmento continua
            // reivindicado (running) durante a readquisição — a
            // divisão de cauda pode encurtá-lo. A readquisição NÃO é
            // FIFO estrita: o acquire em fatias de 100 ms
            // (acquire_segment_permit) reenfileira quem estourou a
            // fatia atrás de quem chegou depois; na prática cada
            // fatia reembaralha a fila e fome permanente é improvável,
            // mas não é garantia de ordem.
            if ctl.retry_cooldown_remaining().is_some() {
                *permit = None;
                if !self.wait_retry_cooldown(id, ctl).await {
                    return Ok(());
                }
            }
            if permit.is_none() {
                *permit = self.acquire_segment_permit(ctl).await;
                if permit.is_none() {
                    return Ok(());
                }
            }
            let result = self
                .download_chunk_once(
                    id, ctl, client, headers, target, per_item, chunk, done, total, final_url,
                    validator,
                )
                .await;
            // Avanço retido no segmento nesta tentativa: é ele que
            // decide reset de consecutivas (progresso real) × migalha.
            let gained = chunk.done.load(Ordering::Relaxed) - done;
            match result {
                Ok(()) => {
                    if chunk.is_done() || ctl.cancelled() {
                        return Ok(());
                    }
                    if gained > 0 {
                        // Faixa curta respeitada (CDN que capa): continua
                        // pedindo o restante. Progresso real zera as
                        // consecutivas; migalha conta no teto
                        // anti-migalha em vez de loop infinito.
                        *permit = None; // backoff sem socket
                        if !self
                            .retry_after_short_response(id, ctl, &mut retry, gained)
                            .await?
                        {
                            return Ok(());
                        }
                        continue;
                    }
                    // Stream terminou antes do fim e sem progresso
                    // (queda limpa): falha transitória comum.
                    *permit = None; // backoff sem socket
                    if !self
                        .retry_after_failure(
                            id,
                            ctl,
                            &mut retry,
                            "segmento interrompido sem progresso",
                            crate::model::ErrorKind::Io,
                            None,
                            false,
                            0,
                        )
                        .await?
                    {
                        return Ok(());
                    }
                }
                Err(AttemptError::Sentinel(message)) => return Err(CoreError::http(message)),
                Err(AttemptError::Fatal(err)) => return Err(err),
                Err(AttemptError::Retryable {
                    message,
                    kind,
                    retry_after,
                    shared_cooldown,
                }) => {
                    *permit = None; // backoff/Retry-After sem socket
                    if !self
                        .retry_after_failure(
                            id,
                            ctl,
                            &mut retry,
                            &message,
                            kind,
                            retry_after,
                            shared_cooldown,
                            gained,
                        )
                        .await?
                    {
                        return Ok(());
                    }
                }
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn download_chunk_once(
        self: &Arc<Self>,
        id: &str,
        ctl: &Arc<TaskCtl>,
        client: &Client,
        headers: &HeaderMap,
        target: &Arc<Target>,
        per_item: &Arc<RateLimiter>,
        chunk: &ChunkState,
        done_at_start: i64,
        total: i64,
        final_url: &str,
        validator: &RangeValidator,
    ) -> Result<(), AttemptError> {
        let from = chunk.start + done_at_start;
        // Fim PEDIDO nesta tentativa: a divisão de cauda pode encurtar
        // o fim vivo durante a resposta; excesso/faixa se julgam pelo
        // pedido, escrita/contabilidade pelo fim vivo.
        let requested_end = chunk.end();
        let range_value = format!("bytes={from}-{requested_end}");
        // Envio cancelável: pause/cancel/delete não esperam connect/read
        // timeout para o worker parar (slot/ack do B2/B3). If-Range (A4):
        // se a versão mudou desde o probe, o servidor deve responder 200
        // com o arquivo novo inteiro em vez da faixa — detectado abaixo
        // antes de escrever qualquer byte.
        let resp = tokio::select! {
            _ = ctl.wait_cancelled() => return Ok(()),
            _ = ctl.wait_fatal_stop() => return Ok(()),
            resp = send_following(
                client,
                Method::GET,
                final_url,
                headers,
                Some(&range_value),
                validator.if_range.as_deref(),
            ) => resp.map_err(classify_send_error)?,
        };
        let resp_etag = header_str(resp.headers(), ETAG.as_str());
        if resp.status() == reqwest::StatusCode::PARTIAL_CONTENT
            && etag_diverges(validator.etag.as_deref(), resp_etag.as_deref())
        {
            // Servidor ignorou o If-Range e serviu faixa de outra versão:
            // escrever misturaria as duas no mesmo arquivo.
            return Err(AttemptError::Sentinel(format!(
                "{VERSION_CHANGED}: ETag divergente em 206 (esperado {:?}, veio {:?})",
                validator.etag, resp_etag
            )));
        }
        if resp.status() == reqwest::StatusCode::OK {
            if validator.if_range.is_some()
                && !etag_same_opaque(validator.etag.as_deref(), resp_etag.as_deref())
            {
                // 200 em resposta a Range+If-Range sem ETag igual provando
                // ser a mesma versão = a versão mudou (RFC 9110 §13.1.5).
                // Reinício limpo no run_download, nunca mistura. ETag igual
                // prova mesma versão: aí é só Range ignorado (lógica abaixo).
                return Err(AttemptError::Sentinel(format!(
                    "{VERSION_CHANGED}: 200 em resposta a If-Range (ETag da resposta: {:?})",
                    resp_etag
                )));
            }
            // Servidor respondeu 200 ao Range: o corpo é o arquivo desde o
            // byte 0. Só serve como segmento se este for o primeiro segmento
            // e nada dele tiver sido baixado; em qualquer outro caso é Range
            // ignorado e o run_inner refaz em modo single.
            if from > chunk.start || chunk.start != 0 {
                return Err(AttemptError::Sentinel("RANGE_IGNORED".to_string()));
            }
            if let Some(len) = resp.content_length() {
                if len == 0 || len > (requested_end - chunk.start + 1) as u64 {
                    return Err(AttemptError::Sentinel("RANGE_IGNORED".to_string()));
                }
            }
            // Stream com teto = tamanho do segmento (nunca o corpo inteiro
            // na memória), respeitando rate limit e cancelamento como o 206.
            // Se o corpo passar do segmento (Content-Length mentiroso ou
            // chunked sem tamanho), o excesso não é escrito nem contado:
            // vira RANGE_IGNORED e o fallback single refaz do zero.
                let mut stream = resp.bytes_stream();
            let mut since_flush: i64 = 0;
            loop {
                // Stream cancelável: servidor lento/parado não segura o worker
                // (nem o slot, nem o ack do delete) até o read timeout.
                let item = tokio::select! {
                    _ = ctl.wait_cancelled() => break,
                    _ = ctl.wait_fatal_stop() => break,
                    item = stream.next() => item,
                };
                let Some(item) = item else { break };
                let bytes = item.map_err(|e| AttemptError::retryable(format!("rede: {e}")))?;
                if !acquire_both(ctl, &self.global_limiter, per_item, bytes.len()).await {
                    break;
                }
                if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
                    break;
                }
                let offset = chunk.start + chunk.done.load(Ordering::Relaxed);
                if offset > chunk.end() {
                    // Cauda dividida encurtou o segmento até aqui:
                    // segmento fechado, resto do corpo é do novo dono.
                    break;
                }
                let remaining = (chunk.end() - offset + 1).max(0) as usize;
                let writable = remaining.min(bytes.len());
                if writable > 0 {
                target
                    .write_at(&bytes[..writable], offset as u64)
                    .map_err(|e| AttemptError::Fatal(e))?;
                    let counted = account_chunk_bytes(ctl, chunk, offset, writable as i64);
                    since_flush += counted;
                    if since_flush >= FLUSH_CHECK_BYTES {
                        since_flush = 0;
                        self.persist_chunk_progress(id, ctl, target, chunk, false);
                        self.emit_throttled(ctl, id);
                    }
                }
                if offset + bytes.len() as i64 - 1 > requested_end {
                    // Corpo além do segmento PEDIDO: Range ignorado de
                    // verdade (não confundir com fim encurtado pela
                    // divisão, que só reduz o writable). Fallback single
                    // zera grade e destino.
                    return Err(AttemptError::Sentinel("RANGE_IGNORED".to_string()));
                }
            }
            self.persist_chunk_progress(id, ctl, target, chunk, chunk.is_done());
            return Ok(());
        }
        if resp.status() != reqwest::StatusCode::PARTIAL_CONTENT {
            // 429/503 aqui carregam Retry-After; 404/403 são
            // permanentes e falham sem repetir (B4).
            return Err(AttemptError::http(resp.status(), resp.headers()));
        }
        // 206 só é aceito se a faixa declarada for exatamente a pedida:
        // faixa errada é erro recuperável, nenhum byte é escrito.
        let (range_end, _) = validate_content_range(resp.headers(), from, Some(total))
            .map_err(|e| AttemptError::retryable_kind(e.msg, e.kind))?;
        if range_end > requested_end {
            return Err(AttemptError::retryable(format!(
                "Content-Range além do segmento: faixa {from}-{range_end}, \
                 segmento termina em {requested_end}"
            )));
        }
        let mut stream = resp.bytes_stream();
        let mut since_flush: i64 = 0;
        // Buffer de escrita coalescida (ciclo 6): pedaços pequenos da
        // rede acumulam até WRITE_COALESCE_BYTES e viram um write_at.
        // done/downloaded só contam no flush, depois de escrever —
        // buffer descartado em cancel/fatal nunca vira progresso (A5).
        let mut pending: Vec<u8> = Vec::with_capacity(WRITE_COALESCE_BYTES);
        let mut pending_offset = from;
        let mut stream_result: Result<(), AttemptError> = Ok(());
        loop {
            // Stream cancelável: servidor lento/parado não segura o worker
            // (nem o slot, nem o ack do delete) até o read timeout.
            let item = tokio::select! {
                _ = ctl.wait_cancelled() => break,
                _ = ctl.wait_fatal_stop() => break,
                item = stream.next() => item,
            };
            let Some(item) = item else { break };
            let bytes = match item {
                Ok(b) => b,
                Err(e) => {
                    stream_result = Err(AttemptError::retryable(format!("rede: {e}")));
                    break;
                }
            };
            if !acquire_both(ctl, &self.global_limiter, per_item, bytes.len()).await {
                break;
            }
            if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
                break;
            }
            let offset = pending_offset + pending.len() as i64;
            if offset > range_end || offset > chunk.end() {
                break;
            }
            // Nunca escreve além da faixa declarada no Content-Range
            // nem além do fim vivo (divisão de cauda pode ter
            // encurtado durante a resposta).
            let cap = range_end.min(chunk.end());
            let take = ((cap - offset + 1).max(0) as usize).min(bytes.len());
            // Teto duro do buffer: consome o pedaço em fatias. Se o
            // buffer está vazio e o pedaço já é grande, escreve direto
            // da fatia recebida; senão enche no máximo até 128 KiB,
            // flush, e repete. Um chunk de rede gigante nunca vira um
            // Vec gigante nem cópia integral desnecessária.
            let mut input = &bytes[..take];
            let mut input_offset = offset;
            let mut write_failed = false;
            while !input.is_empty() {
                if pending.is_empty() && input.len() >= WRITE_COALESCE_BYTES {
                    if let Err(e) = target.write_at(input, input_offset as u64) {
                        stream_result = Err(AttemptError::Fatal(e));
                        write_failed = true;
                        break;
                    }
                    since_flush +=
                        account_chunk_bytes(ctl, chunk, input_offset, input.len() as i64);
                    input_offset += input.len() as i64;
                    pending_offset = input_offset;
                    break;
                }
                let room = WRITE_COALESCE_BYTES - pending.len();
                let n = room.min(input.len());
                pending.extend_from_slice(&input[..n]);
                input = &input[n..];
                input_offset += n as i64;
                if pending.len() == WRITE_COALESCE_BYTES {
                    if let Err(e) = target.write_at(&pending, pending_offset as u64) {
                        stream_result = Err(AttemptError::Fatal(e));
                        pending.clear();
                        write_failed = true;
                        break;
                    }
                    since_flush +=
                        account_chunk_bytes(ctl, chunk, pending_offset, pending.len() as i64);
                    pending.clear();
                    pending_offset = input_offset;
                }
            }
            if write_failed {
                break;
            }
            if since_flush >= FLUSH_CHECK_BYTES {
                since_flush = 0;
                self.persist_chunk_progress(id, ctl, target, chunk, false);
                self.emit_throttled(ctl, id);
            }
        }
        // Flush final só em saída normal ou erro de rede (progresso
        // retido ajuda o retry); em cancel/fatal o buffer é descartado
        // sem contar — nenhum byte novo após a parada.
        if !pending.is_empty() && !ctl.cancelled() && !ctl.fatal_stop.load(Ordering::Relaxed) {
            match target.write_at(&pending, pending_offset as u64) {
                Ok(()) => {
                    account_chunk_bytes(ctl, chunk, pending_offset, pending.len() as i64);
                }
                Err(e) => {
                    if stream_result.is_ok() {
                        stream_result = Err(AttemptError::Fatal(e));
                    }
                }
            }
        }
        self.persist_chunk_progress(id, ctl, target, chunk, chunk.is_done());
        stream_result
    }

    #[allow(clippy::too_many_arguments)]
    async fn download_single(
        self: &Arc<Self>,
        id: &str,
        ctl: &Arc<TaskCtl>,
        client: &Client,
        header_map: &HeaderMap,
        target: &Arc<Target>,
        per_item: &Arc<RateLimiter>,
        row: &DownloadRow,
        final_url: &str,
        validator: &RangeValidator,
    ) -> Result<(), CoreError> {
        // Retomada já completa (A5): downloaded provado == total conhecido
        // e o arquivo em disco cobre o total — nada a pedir (um Range
        // bytes=total- só renderia 416). Se o disco não cobre, rebaixa
        // para o tamanho real e continua daí.
        if let Some(total) = (row.total_bytes > 0).then_some(row.total_bytes) {
            if ctl.downloaded.load(Ordering::Relaxed) >= total {
                if target.len() >= total {
                    ctl.downloaded.store(total, Ordering::Relaxed);
                    return Ok(());
                }
                ctl.downloaded
                    .store(target.len().max(0).min(total), Ordering::Relaxed);
            }
        }
        let mut retry = RetryState::default();
        // Suporte a Range pode ser aprendido no caminho: probe sem suporte,
        // mas download respondendo 206 curto, passa a continuar por Range.
        let mut range_supported = row.supports_ranges;
        // Total pode ser aprendido do Content-Range quando o probe não sabia.
        let mut known_total: Option<i64> = (row.total_bytes > 0).then_some(row.total_bytes);
        // Verdadeiro quando a próxima requisição é a continuação de uma faixa
        // curta com total desconhecido: um 416 errado nesse contexto é erro
        // recuperável (não fatal), e o 416 certo confirma o EOF. Qualquer
        // resposta recebida que não seja esse 416 limpa a marca (erro de
        // envio sem resposta preserva): sem isso, uma faixa maior truncada
        // no meio deixava a marca obsoleta e um 416 posterior com total ==
        // offset parcial concluía o arquivo truncado.
        // Retomada exatamente no EOF com total desconhecido: a
        // primeira requisição já é a continuação (Range a partir do
        // offset provado em disco), então um 416 com total == offset
        // confirma o fim — sem a marca inicial ele virava HTTP 416
        // fatal e o download completo nunca concluía.
        let mut eof_confirmation_pending = known_total.is_none()
            && range_supported
            && ctl.downloaded.load(Ordering::Relaxed) > 0;
        // Tamanho mínimo já provado por um Content-Range válido
        // (max de range_end + 1): um 416 declarando total menor que isso
        // contradiz bytes que o próprio servidor já declarou existir, então
        // nunca confirma EOF — é erro recuperável.
        let mut proven_min_total: i64 = 0;
        loop {
            if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
                return Ok(());
            }
            if !self.wait_retry_cooldown(id, ctl).await {
                return Ok(());
            }
            let start = if range_supported {
                ctl.downloaded.load(Ordering::Relaxed)
            } else {
                0
            };
            // Com suporte conhecido pede Range mesmo do zero: servidor que
            // capa a faixa responde 206 curto e a continuação abaixo pede o
            // restante, em vez de aceitar a faixa como arquivo inteiro.
            let range_value = if range_supported {
                Some(format!("bytes={start}-"))
            } else {
                None
            };
            let resp = match tokio::select! {
                _ = ctl.wait_cancelled() => return Ok(()),
                _ = ctl.wait_fatal_stop() => return Ok(()),
                resp = send_following(
                    client,
                    Method::GET,
                    final_url,
                    header_map,
                    range_value.as_deref(),
                    // If-Range só acompanha Range (A4).
                    range_value.as_ref().and(validator.if_range.as_deref()),
                ) => resp,
            } {
                Ok(r) => r,
                Err(e) => match classify_send_error(e) {
                    AttemptError::Fatal(err) => return Err(err),
                    AttemptError::Sentinel(message) => return Err(CoreError::http(message)),
                    AttemptError::Retryable {
                        message,
                        kind,
                        retry_after,
                        shared_cooldown,
                    } => {
                        if !self
                            .retry_after_failure(
                                id,
                                ctl,
                                &mut retry,
                                &message,
                                kind,
                                retry_after,
                                shared_cooldown,
                                0,
                            )
                            .await?
                        {
                            return Ok(());
                        }
                        continue;
                    }
                },
            };
            let status = resp.status();
            let resp_etag = header_str(resp.headers(), ETAG.as_str());
            if (status == reqwest::StatusCode::PARTIAL_CONTENT
                || status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE)
                && etag_diverges(validator.etag.as_deref(), resp_etag.as_deref())
            {
                // If-Range ignorado e resposta de outra versão: não escrever
                // nem aceitar o 416 como prova de EOF.
                return Err(CoreError::io(format!(
                    "{VERSION_CHANGED}: ETag divergente em {} (esperado {:?}, veio {:?})",
                    status.as_u16(),
                    validator.etag,
                    resp_etag
                )));
            }
            if status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE && range_value.is_some() {
                // 416 com `Content-Range: bytes */total`, total == offset
                // pedido e total >= tamanho mínimo já provado prova que já
                // temos o arquivo inteiro — mas só em dois contextos: total
                // desconhecido com confirmação de EOF pendente (continuação
                // de faixa curta) ou total conhecido igual ao offset
                // (retomada exatamente no EOF). Com total conhecido maior
                // que o offset, um 416 declarando total == offset é
                // mentiroso: aceitar concluiria truncado ignorando o total
                // que o probe/Content-Range já provou (regressão do ciclo
                // 1). Divergindo do conhecido, é erro recuperável, nunca
                // conclusão. Fora disso, 416 continua erro — recuperável
                // quando contradiz o já provado/conhecido ou quando era a
                // confirmação esperada e veio errada; fatal nos demais
                // casos (ex.: offset além do total real sem contexto).
                let declared_total = header_str(resp.headers(), CONTENT_RANGE.as_str())
                    .and_then(|v| parse_unsatisfiable_total(&v));
                let eof_context = match known_total {
                    None => eof_confirmation_pending,
                    Some(total) => total == start,
                };
                if eof_context
                    && declared_total == Some(start)
                    && start >= proven_min_total
                    && ctl.downloaded.load(Ordering::Relaxed) == start
                {
                    if target.len() != start {
                        target.set_len(start as u64)?;
                    }
                    return Ok(());
                }
                let contradicts_proven =
                    declared_total.is_some_and(|total| total < proven_min_total);
                let contradicts_known =
                    known_total.is_some_and(|total| declared_total != Some(total));
                if eof_confirmation_pending || contradicts_proven || contradicts_known {
                    eof_confirmation_pending = false;
                    let e = format!(
                        "HTTP 416 inesperado ao continuar download em {start} bytes \
                         (total declarado: {declared_total:?}, mínimo já provado: \
                         {proven_min_total})"
                    );
                    if !self
                        .retry_after_failure(id, ctl, &mut retry, &e, crate::model::ErrorKind::Http, None, false, 0)
                        .await?
                    {
                        return Ok(());
                    }
                    continue;
                }
            }
            if is_fatal_status(status) {
                return Err(CoreError::http(format!("HTTP {}", status.as_u16())));
            }
            if status == reqwest::StatusCode::PARTIAL_CONTENT
                || status == reqwest::StatusCode::OK
            {
                // Resposta recebida que não é o 416 esperado: a confirmação
                // de EOF pendente morre aqui. Só uma nova faixa curta
                // respeitada (abaixo) marca de novo — faixa maior truncada,
                // excesso, Content-Range inválido ou queda no stream não
                // podem deixar a marca viva para um 416 posterior concluir
                // o arquivo parcial.
                eof_confirmation_pending = false;
                // 206 só é aceito se a faixa declarada começar exatamente no
                // offset pedido (e o total bater com o do probe, quando
                // conhecido): faixa errada é erro recuperável, sem escrever.
                let mut range_end: Option<i64> = None;
                if status == reqwest::StatusCode::PARTIAL_CONTENT {
                    match validate_content_range(resp.headers(), start, known_total) {
                        Ok((end, declared_total)) => {
                            range_end = Some(end);
                            // Faixa válida prova que o arquivo tem pelo menos
                            // end + 1 bytes (end < i64::MAX no parser).
                            proven_min_total = proven_min_total.max(end + 1);
                            // 206 válido prova suporte a Range mesmo se o
                            // probe disse que não; total declarado vira
                            // conhecido para conferir o tamanho final.
                            range_supported = true;
                            if known_total.is_none() {
                                known_total = declared_total;
                            }
                        }
                        Err(e) => {
                            if !self
                                .retry_after_failure(id, ctl, &mut retry, &e.msg, e.kind, None, false, 0)
                                .await?
                            {
                                return Ok(());
                            }
                            continue;
                        }
                    }
                }
                if status == reqwest::StatusCode::OK
                    && range_value.is_some()
                    && validator.if_range.is_some()
                    && !etag_same_opaque(validator.etag.as_deref(), resp_etag.as_deref())
                    && (start > 0 || etag_diverges(validator.etag.as_deref(), resp_etag.as_deref()))
                {
                    // 200 em resposta a Range+If-Range: a versão mudou desde
                    // o probe (RFC 9110 §13.1.5). Com progresso em disco,
                    // aceitar o corpo novo por cima misturaria versões;
                    // reinício limpo no run_download re-sonda e baixa a
                    // versão nova inteira. ETag igual prova mesma versão
                    // (Range ignorado, lógica abaixo); do zero sem ETag
                    // divergente, o corpo inteiro é aceitável como está.
                    return Err(CoreError::io(format!(
                        "{VERSION_CHANGED}: 200 em resposta a If-Range \
                         (ETag da resposta: {resp_etag:?})"
                    )));
                }
                if status == reqwest::StatusCode::OK && start > 0 {
                    // Servidor ignorou o Range: recomeça do zero neste arquivo.
                    let _ = target.set_len(0);
                    ctl.downloaded.store(0, Ordering::Relaxed);
                    eof_confirmation_pending = false;
                }
                let mut offset = if status == reqwest::StatusCode::PARTIAL_CONTENT {
                    start
                } else {
                    0
                };
                let mut stream = resp.bytes_stream();
                let mut since_flush: i64 = 0;
                let mut stream_err: Option<String> = None;
                let mut excess = false;
                // Buffer coalescido (ciclo 6): offset é o já ESCRITO;
                // pending é recebido-ainda-não-escrito e não conta em
                // downloaded/persistência até o flush (A5).
                let mut pending: Vec<u8> = Vec::with_capacity(WRITE_COALESCE_BYTES);
                let mut flush_pending_on_exit = false;
                let conn_generation = ctl.conn_set_single();
                loop {
                    let item = tokio::select! {
                        _ = ctl.wait_cancelled() => break,
                        _ = ctl.wait_fatal_stop() => break,
                        item = stream.next() => item,
                    };
                    let Some(item) = item else {
                        flush_pending_on_exit = true;
                        break;
                    };
                    match item {
                        Ok(bytes) => {
                            if !acquire_both(ctl, &self.global_limiter, per_item, bytes.len()).await
                            {
                                break;
                            }
                            if ctl.cancelled()
                                || ctl.fatal_stop.load(Ordering::Relaxed)
                            {
                                break;
                            }
                            // Teto de escrita: nunca além do fim da faixa
                            // declarada (206) nem do total conhecido (200).
                            // Excesso é detectado, não escrito nem contado.
                            let cap = match range_end {
                                Some(end) => end + 1,
                                None => known_total.unwrap_or(i64::MAX),
                            };
                            let received = offset + pending.len() as i64;
                            let remaining = (cap - received).max(0) as usize;
                            let writable = remaining.min(bytes.len());
                            // Mesmo teto duro do segmentado: fatias de
                            // no máximo 128 KiB no buffer; pedaço grande
                            // com buffer vazio escreve direto.
                            let mut input = &bytes[..writable];
                            while !input.is_empty() {
                                if pending.is_empty() && input.len() >= WRITE_COALESCE_BYTES {
                                    target.write_at(input, offset as u64)?;
                                    offset += input.len() as i64;
                                    since_flush += input.len() as i64;
                                    ctl.downloaded.store(offset, Ordering::Relaxed);
                                    break;
                                }
                                let room = WRITE_COALESCE_BYTES - pending.len();
                                let n = room.min(input.len());
                                pending.extend_from_slice(&input[..n]);
                                input = &input[n..];
                                if pending.len() == WRITE_COALESCE_BYTES {
                                    target.write_at(&pending, offset as u64)?;
                                    offset += pending.len() as i64;
                                    since_flush += pending.len() as i64;
                                    pending.clear();
                                ctl.downloaded.store(offset, Ordering::Relaxed);
                                }
                            }
                            if bytes.len() > writable {
                                excess = true;
                                flush_pending_on_exit = true;
                                break;
                            }
                            if since_flush >= FLUSH_CHECK_BYTES {
                                since_flush = 0;
                                // Total desconhecido: servidor infinito
                                // não pode encher o disco até o ENOSPC
                                // seco. Para com margem e erro honesto
                                // (progresso retido, retomável).
                                if known_total.is_none() {
                                    let free = target.free_space();
                                    if free >= 0 && free < 10_000_000 {
                                        return Err(CoreError::io(
                                            "espaço livre insuficiente: download \
                                             sem tamanho conhecido interrompido \
                                             antes de encher o aparelho",
                                        ));
                                    }
                                }
                                self.persist_single_progress(id, target, offset, false);
                                self.emit_throttled(ctl, id);
                            }
                        }
                        Err(e) => {
                            stream_err = Some(format!("rede: {e}"));
                            flush_pending_on_exit = true;
                            break;
                        }
                    }
                }
                // Flush final em saída normal/excesso/erro de rede;
                // cancel/fatal descarta o buffer sem contar byte novo.
                // Recheca aqui: a parada pode ter chegado depois do
                // EOF/erro que marcou flush_pending_on_exit.
                if flush_pending_on_exit
                    && !pending.is_empty()
                    && !ctl.cancelled()
                    && !ctl.fatal_stop.load(Ordering::Relaxed)
                {
                    target.write_at(&pending, offset as u64)?;
                    offset += pending.len() as i64;
                    pending.clear();
                    ctl.downloaded.store(offset, Ordering::Relaxed);
                }
                ctl.conn_clear_single(conn_generation);
                // Fim da resposta: persiste atrás de sync (forçado se o
                // arquivo fechou no total conhecido).
                let dl_now = ctl.downloaded.load(Ordering::Relaxed);
                self.persist_single_progress(
                    id,
                    target,
                    dl_now,
                    known_total == Some(dl_now) && dl_now > 0,
                );
                if ctl.cancel.load(Ordering::Relaxed) {
                    return Ok(());
                }
                if ctl.fatal_stop.load(Ordering::Relaxed) {
                    return Err(CoreError::io("parada fatal de outro worker durante o download"));
                }
                if let Some(e) = stream_err {
                    // Queda após progresso real zera as consecutivas e
                    // retoma do offset; migalha conta como falha
                    // consecutiva (não reseta nada) e o orçamento
                    // total limita o servidor que cai para sempre.
                    let gained = if status == reqwest::StatusCode::PARTIAL_CONTENT {
                        offset - start
                    } else {
                        // 200 recomeçou do zero: o avanço retido é o
                        // offset inteiro, não o delta do start velho.
                        offset
                    };
                    if !self
                        .retry_after_failure(id, ctl, &mut retry, &e, crate::model::ErrorKind::Io, None, false, gained)
                        .await?
                    {
                        return Ok(());
                    }
                    continue;
                }
                // Faixa 206 respeitada mas curta: continua pedindo o
                // restante a partir do offset, sem gastar tentativa — houve
                // progresso garantido (offset avançou). Vale com total
                // conhecido (offset < total), com total desconhecido (a
                // próxima resposta é mais faixa ou o 416 que confirma EOF)
                // e mesmo se o probe não tinha detectado suporte a Range.
                // Sem isto, faixa capada com total `*` virava COMPLETED
                // truncado.
                let short_range_respected = !excess
                    && range_end == Some(offset - 1)
                    && offset > start
                    && known_total.map_or(true, |total| offset < total);
                if short_range_respected {
                    eof_confirmation_pending = known_total.is_none();
                    // Freio anti-flood + teto anti-migalha: faixa de 1
                    // byte repetida não vira loop apertado nem infinito.
                    if !self
                        .retry_after_short_response(id, ctl, &mut retry, offset - start)
                        .await?
                    {
                        return Ok(());
                    }
                    continue;
                }
                // Tamanho final conferido quando o total é conhecido: stream
                // que fecha limpo entregando menos (truncado) ou mais
                // (excesso) que o total é erro recuperável pelo retry, nunca
                // um download "concluído" com arquivo errado. Idem para corpo
                // que não fecha a faixa declarada no Content-Range.
                let size_err = if excess {
                    Some(
                        "servidor entregou bytes além do esperado (total ou \
                         faixa declarada)"
                            .to_string(),
                    )
                } else if offset < proven_min_total {
                    // Um Content-Range anterior já provou que o arquivo vai
                    // além daqui: fechar limpo antes disso é truncado, mesmo
                    // com total desconhecido (ex.: 200 curto após faixa).
                    Some(format!(
                        "download truncado: servidor entregou {offset} bytes, \
                         mas faixa anterior provou pelo menos {proven_min_total}"
                    ))
                } else if known_total.is_some_and(|total| offset != total) {
                    Some(format!(
                        "download truncado: servidor entregou {offset} de {} bytes",
                        known_total.unwrap_or(-1)
                    ))
                } else if let Some(end) = range_end {
                    (offset != end + 1).then(|| {
                        format!(
                            "download truncado: faixa declarada terminava em {end}, \
                             vieram bytes até {offset}"
                        )
                    })
                } else {
                    None
                };
                if let Some(e) = size_err {
                    // Avanço retido só conta se a retomada continua
                    // daqui; zerando o destino, o progresso some e a
                    // falha é consecutiva comum.
                    let gained = if excess || !range_supported {
                        let _ = target.set_len(0);
                        ctl.downloaded.store(0, Ordering::Relaxed);
                        0
                    } else if status == reqwest::StatusCode::PARTIAL_CONTENT {
                        offset - start
                    } else {
                        offset
                    };
                    if !self
                        .retry_after_failure(id, ctl, &mut retry, &e, crate::model::ErrorKind::Io, None, false, gained)
                        .await?
                    {
                        return Ok(());
                    }
                    continue;
                }
                // Remove qualquer cauda antiga além do tamanho final: o
                // arquivo concluído tem exatamente `offset` bytes. Só chama
                // set_len se o tamanho difere — provider SAF que recusa
                // ftruncate não derruba download já exato.
                if target.len() != offset {
                    target.set_len(offset as u64)?;
                }
                return Ok(());
            }
            // Qualquer outra resposta também mata a confirmação pendente:
            // ela só vale para a requisição imediatamente seguinte à faixa
            // curta que a marcou.
            eof_confirmation_pending = false;
            // Transitório (429/503/5xx/408): espera com Retry-After
            // quando houver. Permanente já saiu no is_fatal acima.
            match AttemptError::http(status, resp.headers()) {
                AttemptError::Retryable {
                    message,
                    kind,
                    retry_after,
                    shared_cooldown,
                } => {
                    // Single não segura permit do orçamento de
                    // segmentos (ele é só dos workers segmentados;
                    // single é limitado por max_concurrent): backoff
                    // aqui não faminta ninguém.
                    if !self
                        .retry_after_failure(
                            id,
                            ctl,
                            &mut retry,
                            &message,
                            kind,
                            retry_after,
                            shared_cooldown,
                            0,
                        )
                        .await?
                    {
                        return Ok(());
                    }
                }
                other => return Err(CoreError::http(other.message().to_string())),
            }
        }
    }
}

/// Freio proporcional ao progresso por resposta: abaixo de 16 KiB
/// espera 50 ms, de 16 a 64 KiB espera 25 ms, progresso real não
/// espera. Servidor legítimo que capa a faixa em dezenas de KiB
/// continua concluindo (não conta no orçamento anti-migalha, que
/// só pune abaixo de 16 KiB) — só não vira flood de requisições
/// em loop apertado; faixa de 1 byte repetida idem, com o teto.
fn tiny_progress_delay_ms(gained: i64) -> u64 {
    if gained < UNPRODUCTIVE_PROGRESS_BYTES {
        50
    } else if gained < MEANINGFUL_PROGRESS_BYTES {
        25
    } else {
        0
    }
}

/// Espera antes da próxima tentativa (B4), função pura para teste:
/// backoff exponencial 1s, 2s, 4s, 8s... com teto de 30 s e jitter
/// igual (metade fixa + metade sorteada — nunca zero, nunca acima do
/// teto da tentativa, e workers não acordam todos no mesmo instante).
/// Retry-After do servidor manda mais: a espera é pelo menos ele
/// (com teto próprio) mais um jitter curto de dessincronização.
fn retry_delay(consecutive: u32, retry_after: Option<Duration>, jitter_unit: f64) -> Duration {
    let unit = jitter_unit.clamp(0.0, 1.0);
    if let Some(after) = retry_after {
        let after = after.min(RETRY_AFTER_CAP);
        let spread = after.min(Duration::from_secs(1)).as_secs_f64() * 0.25;
        return (after + Duration::from_secs_f64(spread * unit)).min(RETRY_AFTER_CAP);
    }
    let shift = consecutive.saturating_sub(1).min(5);
    let ceiling = (RETRY_BASE_DELAY * (1u32 << shift)).min(RETRY_MAX_DELAY);
    let half = ceiling.as_secs_f64() / 2.0;
    Duration::from_secs_f64(half + half * unit)
}

/// Fração pseudo-aleatória em [0, 1) para o jitter, sem dependência
/// nova: mistura relógio e um contador atômico (workers simultâneos
/// sorteiam valores diferentes mesmo no mesmo nanossegundo).
fn jitter_unit() -> f64 {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let n = COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0);
    let mut x = nanos ^ n.wrapping_mul(0x9E37_79B9_7F4A_7C15);
    // xorshift64*: espalha os bits para a fração não nascer viciada.
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    let v = x.wrapping_mul(0x2545_F491_4F6C_DD1D);
    (v >> 11) as f64 / (1u64 << 53) as f64
}

/// Retry-After (RFC 9110 §10.2.3): delta-seconds ou HTTP-date,
/// sempre com teto. Data no passado = pode tentar já; valor
/// malformado = sem instrução (None), nunca espera inventada.
fn parse_retry_after(value: &str, now_secs: i64) -> Option<Duration> {
    let value = value.trim();
    if let Ok(secs) = value.parse::<u64>() {
        return Some(Duration::from_secs(secs).min(RETRY_AFTER_CAP));
    }
    let at = parse_http_date(value)?;
    let diff = at.saturating_sub(now_secs);
    if diff <= 0 {
        Some(Duration::ZERO)
    } else {
        Some(Duration::from_secs(diff as u64).min(RETRY_AFTER_CAP))
    }
}

/// Erro de envio (send_following): rede é transitória; URL/redirect
/// inválido e loop de redirects são permanentes — repetir a mesma
/// requisição rende o mesmo erro.
fn classify_send_error(err: CoreError) -> AttemptError {
    // Categoria tipada decide: inválido não adianta repetir.
    if err.kind == crate::model::ErrorKind::Invalid {
        AttemptError::Fatal(err)
    } else {
        AttemptError::retryable_kind(err.msg, err.kind)
    }
}

fn retry_after_from_headers(headers: &HeaderMap) -> Option<Duration> {
    let raw = header_str(headers, RETRY_AFTER.as_str())?;
    parse_retry_after(&raw, now_ms() / 1000)
}

/// Adquire cota global + por item de forma cancelável (B3). False se
/// cancelado em qualquer etapa — com a reserva já feita devolvida, para o
/// bloco que não será escrito não consumir banda dos outros.
async fn acquire_both(
    ctl: &TaskCtl,
    global: &RateLimiter,
    per_item: &RateLimiter,
    bytes: usize,
) -> bool {
    let global_span = match global
        .acquire_stoppable(
            bytes,
            &ctl.cancel,
            &ctl.cancel_notify,
            &ctl.fatal_stop,
            &ctl.fatal_notify,
        )
        .await
    {
        Some(span) => span,
        None => return false,
    };
    let per_item_span = match per_item
        .acquire_stoppable(
            bytes,
            &ctl.cancel,
            &ctl.cancel_notify,
            &ctl.fatal_stop,
            &ctl.fatal_notify,
        )
        .await
    {
        Some(span) => span,
        None => {
            global.refund_span(global_span);
            return false;
        }
    };
    if ctl.cancelled() || ctl.fatal_stop.load(Ordering::Relaxed) {
        global.refund_span(global_span);
        per_item.refund_span(per_item_span);
        return false;
    }
    true
}

/// Ponto de corte da divisão de cauda: metade do restante vira
/// segmento novo. None se o restante é pequeno demais para compensar
/// uma requisição nova. O corte fica sempre à frente do done (o dono
/// nunca fica com done além do novo fim).
fn split_point(start: i64, done: i64, end: i64) -> Option<(i64, i64)> {
    let remaining = end - (start + done) + 1;
    if remaining < TAIL_SPLIT_MIN_REMAINING {
        return None;
    }
    let new_end = start + done + remaining / 2 - 1;
    Some((new_end, new_end + 1))
}

/// Conta bytes escritos de um segmento limitando ao fim ATUAL dele:
/// se a cauda foi dividida enquanto o dono escrevia, o que passou do
/// novo fim não é contado aqui (o novo dono conta ao reescrever) —
/// downloaded nunca passa do total nem conta byte em dobro. Devolve
/// quantos bytes foram contados.
fn account_chunk_bytes(ctl: &TaskCtl, chunk: &ChunkState, offset: i64, written: i64) -> i64 {
    let _account = lock_recover(&chunk.account_lock);
    let countable = (chunk.end() - offset + 1).max(0);
    let counted = written.min(countable).max(0);
    if counted > 0 {
        chunk.done.fetch_add(counted, Ordering::Relaxed);
        ctl.downloaded.fetch_add(counted, Ordering::Relaxed);
    }
    counted
}

fn partition(total: i64, connections: i32) -> Vec<ChunkInfo> {
    if total <= 0 {
        return Vec::new();
    }
    let conns = connections.clamp(1, 32) as i64;
    // Alvo: cerca de 8 segmentos por conexão, entre 256 KiB e 64 MiB cada.
    let mut chunk_len = total / (conns * 8).max(1);
    chunk_len = chunk_len.clamp(256 * 1024, 64 * 1024 * 1024);
    // Teto de segmentos: 1 TB a 64 MiB seriam ~16 mil chunks (grade
    // no DB, claim linear por worker, mapa gigante). Acima do teto o
    // segmento cresce o necessário — divisão de cauda continua
    // limitada a TAIL_SPLIT_MAX_CHUNKS vivos.
    let min_for_cap = (total + MAX_PARTITION_CHUNKS - 1) / MAX_PARTITION_CHUNKS;
    chunk_len = chunk_len.max(min_for_cap);
    if total < chunk_len {
        chunk_len = total;
    }
    let mut out = Vec::new();
    let mut start = 0i64;
    let mut idx = 0i32;
    while start < total {
        let end = (start + chunk_len - 1).min(total - 1);
        out.push(ChunkInfo {
            idx,
            start_bytes: start,
            end_bytes: end,
            done_bytes: 0,
        });
        start = end + 1;
        idx += 1;
    }
    out
}

fn validator_changed(row: &DownloadRow, probe: &ProbeResult) -> bool {
    // ETag fraco NÃO prova byte a byte (RFC 9110: só equivalência
    // semântica): igualdade com fraqueza envolvida não é prova de
    // mesmo arquivo. Tag opaca diferente prova outra versão;
    // ETag forte igual dos dois lados prova a mesma; sem prova
    // forte, quem decide é Last-Modified/tamanho — e sem nenhum
    // validador utilizável com progresso, mudou (recomeça limpo
    // em vez de misturar versões de mesmo tamanho).
    let opaque_differs = etag_diverges(
        row.etag.as_deref(),
        probe.etag.as_deref(),
    );
    if opaque_differs {
        return true;
    }
    let strong_proof = match (&row.etag, &probe.etag) {
        (Some(a), Some(b)) => {
            is_strong_etag(a) && is_strong_etag(b) && a.trim() == b.trim()
        }
        _ => false,
    };
    let size_changed = row.total_bytes > 0
        && probe.total_bytes > 0
        && row.total_bytes != probe.total_bytes;
    if size_changed {
        return true;
    }
    if strong_proof {
        return false;
    }
    match (&row.last_modified, &probe.last_modified) {
        (Some(a), Some(b)) => a != b,
        // Sem prova forte nem Last-Modified dos dois lados: só é
        // "mudou" se havia validador fraco envolvido (igualdade
        // fraca não prova); sem ETag nenhum, comportamento antigo
        // (tamanho igual mantém, If-Range/206 ainda vigiam).
        _ => row.etag.is_some() && probe.etag.is_some(),
    }
}

/// Done provado de um segmento dado o tamanho real do arquivo (A5):
/// nunca além do segmento, nunca além do EOF real. Segmento que começa
/// além do EOF não tem byte provado nenhum.
fn proven_chunk_done(done: i64, start: i64, end: i64, file_len: i64) -> i64 {
    let seg_len = (end - start + 1).max(0);
    let backed = (file_len - start).max(0);
    done.clamp(0, seg_len.min(backed))
}

/// Valida a grade persistida contra o total e o arquivo em disco (A5).
/// `None` = grade inconsistente (vazia, buraco, sobreposição, fora do
/// total): nenhum done dela é confiável. `Some((grade provada, soma,
/// houve rebaixamento))`: cada done limitado ao lastro em disco.
fn validate_resume_chunks(
    chunks: &[ChunkInfo],
    total: i64,
    file_len: i64,
) -> Option<(Vec<ChunkInfo>, i64, bool)> {
    if chunks.is_empty() || total <= 0 {
        return None;
    }
    let mut expected_start = 0i64;
    let mut out = Vec::with_capacity(chunks.len());
    let mut sum = 0i64;
    let mut demoted = false;
    for c in chunks {
        if c.start_bytes != expected_start || c.end_bytes < c.start_bytes || c.end_bytes >= total {
            return None;
        }
        let proven = proven_chunk_done(c.done_bytes, c.start_bytes, c.end_bytes, file_len);
        if proven != c.done_bytes {
            demoted = true;
        }
        sum += proven;
        out.push(ChunkInfo {
            idx: c.idx,
            start_bytes: c.start_bytes,
            end_bytes: c.end_bytes,
            done_bytes: proven,
        });
        expected_start = c.end_bytes + 1;
    }
    if expected_start != total {
        return None;
    }
    Some((out, sum, demoted))
}

/// Downloaded provado no modo single (A5): limitado ao arquivo real e,
/// quando conhecido, ao total.
fn proven_single_downloaded(downloaded: i64, file_len: i64, total: i64) -> i64 {
    let mut proven = downloaded.max(0).min(file_len.max(0));
    if total > 0 {
        proven = proven.min(total);
    }
    proven
}

/// Tag opaca de um ETag, sem o prefixo de fraqueza nem as aspas:
/// `W/"abc"` e `"abc"` têm a mesma tag opaca (mesma versão, força
/// diferente). `None` para vazio/sem tag utilizável.
fn etag_opaque(etag: &str) -> Option<&str> {
    let tag = etag.trim();
    let tag = tag.strip_prefix("W/").unwrap_or(tag).trim();
    let tag = tag
        .strip_prefix('"')
        .and_then(|t| t.strip_suffix('"'))
        .unwrap_or(tag)
        .trim();
    if tag.is_empty() {
        None
    } else {
        Some(tag)
    }
}

fn is_strong_etag(etag: &str) -> bool {
    let tag = etag.trim();
    !tag.starts_with("W/") && etag_opaque(tag).is_some()
}

/// Valor do If-Range (RFC 9110 §13.1.5): ETag forte quando existe (ETag
/// fraco é proibido no If-Range); senão Last-Modified, só se for uma data
/// HTTP válida (o servidor compara por igualdade exata). Sem validador
/// utilizável, nenhum If-Range — a divergência de ETag na resposta ainda
/// é detectada quando há ETag.
fn if_range_value(etag: Option<&str>, last_modified: Option<&str>) -> Option<String> {
    if let Some(etag) = etag {
        if is_strong_etag(etag) {
            return Some(etag.trim().to_string());
        }
    }
    if let Some(lm) = last_modified {
        let lm = lm.trim();
        if parse_http_date(lm).is_some() {
            return Some(lm.to_string());
        }
    }
    None
}

/// Os dois ETags provam a mesma versão byte a byte: só ETag FORTE
/// igual dos dois lados. Fraco com a mesma tag opaca não prova
/// (equivalência semântica não é identidade de bytes).
fn etag_same_opaque(expected: Option<&str>, response: Option<&str>) -> bool {
    match (expected, response) {
        (Some(a), Some(b)) => {
            is_strong_etag(a)
                && is_strong_etag(b)
                && etag_opaque(a) == etag_opaque(b)
        }
        _ => false,
    }
}

/// ETag da resposta prova OUTRA versão: os dois presentes e tags opacas
/// diferentes. Ausência de um dos lados não prova nada.
fn etag_diverges(expected: Option<&str>, response: Option<&str>) -> bool {
    match (
        expected.and_then(etag_opaque),
        response.and_then(etag_opaque),
    ) {
        (Some(a), Some(b)) => a != b,
        _ => false,
    }
}

fn is_http_url(url: &str) -> bool {
    let lower = url.trim().to_ascii_lowercase();
    lower.starts_with("http://") || lower.starts_with("https://")
}

/// Permanente × transitório (B4): 4xx é permanente (404/403/410 não
/// melhoram repetindo) exceto 408 (timeout) e 429 (limite, com
/// Retry-After). 5xx é transitório exceto 501 (não implementado não
/// passa a existir). 3xx sem Location utilizável e qualquer outro
/// status inesperado aqui é permanente: repetir a mesma requisição
/// rende a mesma resposta. 2xx nunca é fatal: o single confere esta
/// classificação antes do ramo de sucesso (200/206), e o fallback
/// single do RANGE_IGNORED recebe justamente um 200 — classificá-lo
/// fatal derrubava o download que o fallback ia concluir.
fn is_fatal_http_code(code: u16) -> bool {
    match code {
        200..=299 => false,
        408 | 429 => false,
        400..=499 => true,
        500..=599 => code == 501,
        _ => true,
    }
}

fn is_fatal_status(status: reqwest::StatusCode) -> bool {
    is_fatal_http_code(status.as_u16())
}

/// Parseia `Content-Range: bytes <start>-<end>/<total|*>`.
/// Retorna (start, end, total) com total `None` quando o servidor manda `*`.
fn parse_content_range(value: &str) -> Option<(i64, i64, Option<i64>)> {
    let value = value.trim();
    // Unidade de faixa é case-insensitive no HTTP.
    let spec = value
        .get(..6)
        .filter(|unit| unit.eq_ignore_ascii_case("bytes "))
        .map(|_| value[6..].trim_start())?;
    let (range, total) = spec.split_once('/')?;
    let (start, end) = range.split_once('-')?;
    let start: i64 = start.trim().parse().ok()?;
    let end: i64 = end.trim().parse().ok()?;
    // end == i64::MAX é rejeitado: tetos do tipo end+1 estourariam
    // (panic em debug, wrap em release) e nenhum arquivo real chega lá.
    if start < 0 || end < start || end == i64::MAX {
        return None;
    }
    let total = match total.trim() {
        "*" => None,
        t => {
            let total: i64 = t.parse().ok()?;
            if total <= end {
                return None;
            }
            Some(total)
        }
    };
    Some((start, end, total))
}

/// Parseia `Content-Range: bytes */<total>` de uma resposta 416.
/// Retorna o total declarado, ou `None` se ausente/malformado.
fn parse_unsatisfiable_total(value: &str) -> Option<i64> {
    let value = value.trim();
    let spec = value
        .get(..6)
        .filter(|unit| unit.eq_ignore_ascii_case("bytes "))
        .map(|_| value[6..].trim_start())?;
    let total = spec.strip_prefix("*/")?.trim();
    let total: i64 = total.parse().ok()?;
    (total >= 0).then_some(total)
}

/// Valida o `Content-Range` de uma resposta 206 antes de escrever qualquer
/// byte: ausente/malformado, faixa começando em outro offset ou total
/// incompatível com o esperado é erro recuperável (retry) — nunca escrever
/// no offset assumido, que era como uma faixa errada corrompia o arquivo
/// sem erro nenhum. Retorna (fim inclusivo da faixa, total declarado).
fn validate_content_range(
    headers: &HeaderMap,
    expected_start: i64,
    expected_total: Option<i64>,
) -> Result<(i64, Option<i64>), CoreError> {
    let raw = header_str(headers, CONTENT_RANGE.as_str())
        .ok_or_else(|| "resposta 206 sem Content-Range".to_string())?;
    let (start, end, total) =
        parse_content_range(&raw).ok_or_else(|| format!("Content-Range inválido: {raw}"))?;
    if start != expected_start {
        return Err(CoreError::io(format!(
            "Content-Range inesperado: servidor mandou bytes {start}-{end}, \
             esperado a partir de {expected_start}"
        )));
    }
    if let (Some(expected), Some(actual)) = (expected_total, total) {
        if expected > 0 && actual != expected {
            return Err(CoreError::io(format!(
                "Content-Range com total incompatível: servidor declarou {actual} \
                 bytes, esperado {expected}"
            )));
        }
    }
    if let Some(expected) = expected_total {
        if expected > 0 && end >= expected {
            return Err(CoreError::io(format!(
                "Content-Range além do total: faixa {start}-{end} para arquivo \
                 de {expected} bytes"
            )));
        }
    }
    Ok((end, total))
}

fn build_client(proxy: Option<&str>) -> Result<Client, CoreError> {
    // Sem timeout total no cliente (download longo; probe põe o dele
    // por requisição): apenas connect + read timeout.
    // Redirects são seguidos manualmente em `send_following` para preservar
    // o header Cookie também em redirecionamentos cross-host.
    let mut builder = Client::builder()
        .connect_timeout(Duration::from_secs(20))
        .read_timeout(Duration::from_secs(45))
        .redirect(reqwest::redirect::Policy::none())
        // Cliente compartilhado NUNCA guarda cookie: Set-Cookie é
        // tratado no jar por download (send_following) e header vai
        // por requisição. Sem isto, cookie de um download poderia
        // reaparecer sozinho no próximo pelo mesmo cliente.
        .cookie_store(false)
        // Pool para reuso entre downloads (ciclo 6), com teto móvel:
        // 8 ociosas/host por 30 s reaproveitam TCP+TLS numa retomada
        // ou próximo arquivo do mesmo CDN sem manter dezenas de
        // sockets vivos (bateria/memória) num cliente em cache.
        .pool_max_idle_per_host(8)
        .pool_idle_timeout(Duration::from_secs(30))
        .tcp_keepalive(Duration::from_secs(20))
        .user_agent("FluxDL/0.1 (Android; Rust)");
    if let Some(p) = proxy {
        let p = p.trim();
        if !p.is_empty() {
            builder =
                builder.proxy(Proxy::all(p).map_err(|e| CoreError::http(redact_secrets(&format!("proxy: {e}"))))?);
        }
    }
    builder
        .build()
        .map_err(|e| CoreError::http(redact_secrets(&format!("cliente HTTP: {e}"))))
}

fn parse_cookie_pairs(raw: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for part in raw.split(';') {
        let part = part.trim();
        if part.is_empty() {
            continue;
        }
        match part.split_once('=') {
            Some((k, v)) => {
                let k = k.trim();
                if !k.is_empty() {
                    out.insert(k.to_string(), v.trim().to_string());
                }
            }
            None => {
                out.insert(part.to_string(), String::new());
            }
        }
    }
    out
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct JarCookie {
    value: String,
    #[serde(default)]
    secure: bool,
    #[serde(default = "default_cookie_path")]
    path: String,
    /// Epoch em segundos; None = sem expiração.
    #[serde(default)]
    expires_at: Option<i64>,
}

fn default_cookie_path() -> String {
    "/".to_string()
}

type CookieJar = HashMap<String, HashMap<String, JarCookie>>;

fn serialize_jar(jar: &CookieJar) -> String {
    serde_json::to_string(jar).unwrap_or_else(|_| "{}".to_string())
}

/// Carrega o jar novo (com metadados) ou o formato legado host -> nome=valor.
fn load_jar(json: &str) -> CookieJar {
    if let Ok(jar) = serde_json::from_str::<CookieJar>(json) {
        return jar;
    }
    if let Ok(legacy) = serde_json::from_str::<HashMap<String, HashMap<String, String>>>(json) {
        return legacy
            .into_iter()
            .map(|(host, cookies)| {
                let converted = cookies
                    .into_iter()
                    .map(|(name, value)| {
                        (
                            name,
                            JarCookie {
                                value,
                                secure: false,
                                path: "/".to_string(),
                                expires_at: None,
                            },
                        )
                    })
                    .collect();
                (host, converted)
            })
            .collect();
    }
    HashMap::new()
}

fn month_from_abbr(s: &str) -> Option<i64> {
    let lower = s.to_ascii_lowercase();
    match lower.get(..3).unwrap_or("") {
        "jan" => Some(1),
        "feb" => Some(2),
        "mar" => Some(3),
        "apr" => Some(4),
        "may" => Some(5),
        "jun" => Some(6),
        "jul" => Some(7),
        "aug" => Some(8),
        "sep" => Some(9),
        "oct" => Some(10),
        "nov" => Some(11),
        "dec" => Some(12),
        _ => None,
    }
}

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = y - if m <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

/// Parse simples de Expires HTTP (ex.: "Wed, 21 Oct 2015 07:28:00 GMT").
/// Retorna None se não reconhecer (cookie fica sem expiração).
fn parse_http_date(s: &str) -> Option<i64> {
    let mut day: Option<i64> = None;
    let mut month: Option<i64> = None;
    let mut year: Option<i64> = None;
    let mut time: Option<&str> = None;
    for tok in s.split_whitespace() {
        let t = tok.trim_end_matches(',');
        if t.contains(':') {
            time = Some(t);
        } else if !t.is_empty() && t.chars().all(|c| c.is_ascii_digit()) {
            if t.len() == 4 {
                year = t.parse::<i64>().ok();
            } else {
                day = t.parse::<i64>().ok();
            }
        } else if month.is_none() {
            month = month_from_abbr(t);
        }
    }
    let (y, m, d) = (year?, month?, day?);
    let mut hms = time?.split(':');
    let hh: i64 = hms.next()?.parse().ok()?;
    let mm: i64 = hms.next()?.parse().ok()?;
    let ss: i64 = hms.next()?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) || hh > 23 || mm > 59 || ss > 60 {
        return None;
    }
    Some(days_from_civil(y, m, d) * 86400 + hh * 3600 + mm * 60 + ss)
}

/// Interpreta um Set-Cookie com metadados mínimos: Secure, Path, Max-Age,
/// Expires. Domain é ignorado de propósito (cookie fica host-only/exato).
/// Cookies recebidos via HTTPS são marcados secure (conservador).
fn parse_set_cookie(
    value: &str,
    request_secure: bool,
    now_secs: i64,
) -> Option<(String, JarCookie)> {
    let first = value.split(';').next()?.trim();
    if first.is_empty() {
        return None;
    }
    let (k, v) = first.split_once('=')?;
    let k = k.trim();
    if k.is_empty() {
        return None;
    }
    let mut secure = request_secure;
    let mut path = "/".to_string();
    let mut max_age: Option<i64> = None;
    let mut expires_http: Option<i64> = None;
    for attr in value.split(';').skip(1) {
        let attr = attr.trim();
        if attr.is_empty() {
            continue;
        }
        let (ak, av) = match attr.split_once('=') {
            Some((a, b)) => (a.trim(), b.trim()),
            None => (attr, ""),
        };
        if ak.eq_ignore_ascii_case("secure") {
            secure = true;
        } else if ak.eq_ignore_ascii_case("path") && av.starts_with('/') {
            path = av.to_string();
        } else if ak.eq_ignore_ascii_case("max-age") {
            if let Ok(secs) = av.parse::<i64>() {
                max_age = Some(secs);
            }
        } else if ak.eq_ignore_ascii_case("expires") {
            if let Some(ts) = parse_http_date(av) {
                expires_http = Some(ts);
            }
        }
        // Domain não é aplicado: cookie sempre pertence ao host exato que o definiu.
    }
    let expires_at = match max_age {
        Some(secs) => Some(now_secs.saturating_add(secs)),
        None => expires_http,
    };
    Some((
        k.to_string(),
        JarCookie {
            value: v.trim().to_string(),
            secure,
            path,
            expires_at,
        },
    ))
}

/// Regra RFC 6265 de path de cookie: igual, ou prefixo seguido de '/' (ou
/// cookie_path terminando em '/'). Paths vazios normalizam para "/".
pub fn cookie_path_matches(request_path: &str, cookie_path: &str) -> bool {
    let rp = if request_path.is_empty() { "/" } else { request_path };
    let cp = if cookie_path.is_empty() { "/" } else { cookie_path };
    if rp == cp {
        return true;
    }
    if !rp.starts_with(cp) {
        return false;
    }
    if cp.ends_with('/') {
        return true;
    }
    rp.as_bytes().get(cp.len()) == Some(&b'/')
}

/// Regra de envio de um cookie do jar: Secure só em https, path RFC 6265,
/// expirados descartados (expires_at <= 0 significa sem expiração).
pub fn cookie_applies(
    scheme: &str,
    request_path: &str,
    secure: bool,
    cookie_path: &str,
    expires_at: Option<i64>,
    now_secs: i64,
) -> bool {
    if secure && !scheme.eq_ignore_ascii_case("https") {
        return false;
    }
    if let Some(exp) = expires_at {
        if exp > 0 && now_secs >= exp {
            return false;
        }
    }
    cookie_path_matches(request_path, cookie_path)
}

fn jar_cookie_pairs_for_request(
    jar: &CookieJar,
    host: &str,
    scheme: &str,
    path: &str,
    now_secs: i64,
) -> HashMap<String, String> {
    let mut out = HashMap::new();
    let Some(host_jar) = jar.get(host) else {
        return out;
    };
    for (name, cookie) in host_jar {
        if cookie_applies(scheme, path, cookie.secure, &cookie.path, cookie.expires_at, now_secs,)
        {
            out.insert(name.clone(), cookie.value.clone());
        }
    }
    out
}

/// Seleciona cookies de um hop: em downgrade https->http não envia nada
/// (nem original, provider ou jar). Precedência: jar > provider (CookieManager
/// do hop) > Cookie original (só se creds_allowed).
#[allow(clippy::too_many_arguments)]
fn select_hop_cookies(
    jar: &CookieJar,
    original_cookies: &HashMap<String, String>,
    provider_cookies: &HashMap<String, String>,
    creds_allowed: bool,
    downgrade: bool,
    host: &str,
    scheme: &str,
    path: &str,
    now_secs: i64,
) -> HashMap<String, String> {
    let mut cookies: HashMap<String, String> = HashMap::new();
    if downgrade {
        return cookies;
    }
    if creds_allowed {
        for (k, v) in original_cookies {
            cookies.insert(k.clone(), v.clone());
        }
    }
    for (k, v) in provider_cookies {
        cookies.insert(k.clone(), v.clone());
    }
    let jar_cookies = jar_cookie_pairs_for_request(jar, host, scheme, path, now_secs);
    for (k, v) in jar_cookies {
        cookies.insert(k, v);
    }
    cookies
}

fn format_cookie_header(cookies: &HashMap<String, String>) -> Option<HeaderValue> {
    if cookies.is_empty() {
        return None;
    }
    let mut parts: Vec<String> = cookies
        .iter()
        .map(|(k, v)| {
            if v.is_empty() {
                k.clone()
            } else {
                format!("{k}={v}")
            }
        })
        .collect();
    parts.sort();
    HeaderValue::from_str(&parts.join("; ")).ok()
}

fn default_port(scheme: &str) -> u16 {
    if scheme.eq_ignore_ascii_case("https") {
        443
    } else {
        80
    }
}

/// Política de credenciais originais em redirect/navegação:
/// host EXATO (subdomínio não é same-site), porta EFETIVA igual e sem
/// downgrade https -> http. Trocar de porta é trocar de origem
/// (`example.com:8443` não recebe credencial de `example.com`), com uma
/// exceção: upgrade http->https nas portas padrão dos dois esquemas
/// (80 -> 443) continua permitido. Sem PSL: comparação direta.
/// Porta efetiva: explícita ou padrão do scheme (a versão do `url`
/// aqui não expõe `port_or_known_port`).
fn effective_port(url: &reqwest::Url) -> u16 {
    url.port().unwrap_or(match url.scheme() {
        "https" | "wss" => 443,
        "http" | "ws" => 80,
        "ftp" => 21,
        _ => 0,
    })
}

pub fn is_same_host_no_downgrade(
    original_scheme: &str,
    original_host: &str,
    original_port: u16,
    scheme: &str,
    host: &str,
    port: u16,
) -> bool {
    if original_host.is_empty() || host.is_empty() {
        return false;
    }
    if !original_host.eq_ignore_ascii_case(host) {
        return false;
    }
    let downgrade = original_scheme.eq_ignore_ascii_case("https")
        && scheme.eq_ignore_ascii_case("http");
    if downgrade {
        return false;
    }
    let original_port = if original_port == 0 {
        default_port(original_scheme)
    } else {
        original_port
    };
    let port = if port == 0 { default_port(scheme) } else { port };
    original_port == port
        || (original_port == default_port(original_scheme) && port == default_port(scheme))
}

/// Headers que podem viajar para outro host (ou num downgrade https->http):
/// allowlist curta de headers sem segredo e sem vínculo com o recurso.
/// Qualquer outro header customizado (`X-Api-Key`, `Referer` com token na
/// URL, validadores, etc.) só vai para o host exato sem downgrade (C1) —
/// na dúvida, não vaza. `Range`/`If-Range` são tratados à parte.
pub fn header_allowed_cross_host(name: &str) -> bool {
    matches!(
        name.to_ascii_lowercase().as_str(),
        "accept"
            | "accept-language"
            | "user-agent"
            | "cache-control"
            | "pragma"
            | "dnt"
            | "upgrade-insecure-requests"
    )
}

/// Remove de `headers` tudo que não está na allowlist cross-host. O
/// `Referer` é a exceção parcial: vira só a origem DERIVADA DO PRÓPRIO
/// VALOR (`scheme://host[:porta]/`, como no Kotlin) — preserva a
/// checagem anti-hotlink por host sem vazar caminho/query (que podem
/// carregar token) e sem inventar origem a partir da URL do download.
/// Referer https para destino http é suprimido (downgrade), como nos
/// navegadores.
/// Origem do Referer para envio cross-host, derivada do próprio valor;
/// `None` em downgrade https->http ou valor inválido/não-http.
pub fn referer_origin_cross_host(value: &str, target_scheme: &str) -> Option<String> {
    let url = reqwest::Url::parse(value.trim()).ok()?;
    if !matches!(url.scheme(), "http" | "https") || url.host_str().is_none() {
        return None;
    }
    if url.scheme() == "https" && target_scheme.eq_ignore_ascii_case("http") {
        return None;
    }
    Some(format!("{}/", url.origin().ascii_serialization()))
}

pub fn retain_cross_host_headers(headers: &mut HeaderMap, target_scheme: &str) {
    let referer_origin = headers
        .get("referer")
        .and_then(|v| v.to_str().ok())
        .and_then(|value| referer_origin_cross_host(value, target_scheme));
    let drop: Vec<HeaderName> = headers
        .keys()
        .filter(|name| !header_allowed_cross_host(name.as_str()))
        .cloned()
        .collect();
    for name in drop {
        let _ = headers.remove(&name);
    }
    if let Some(origin) = referer_origin {
        if let Ok(value) = HeaderValue::from_str(&origin) {
            headers.insert(HeaderName::from_static("referer"), value);
        }
    }
}

/// Status de redirect que seguimos (C4): 304 (Not Modified), 305 (Use
/// Proxy) e 306 não são navegação — seguir um 305 mandaria a requisição
/// para um proxy escolhido pelo servidor. Eles voltam como resposta e
/// viram erro HTTP classificado, sem loop de retry cego.
pub fn is_followable_redirect(status: u16) -> bool {
    matches!(status, 301 | 302 | 303 | 307 | 308)
}

/// Envia a requisição seguindo redirects manualmente (até 10) com isolamento
/// de credenciais:
/// - headers originais fora da allowlist (credenciais e qualquer
///   customizado) só vão para host EXATO e sem downgrade https -> http;
/// - `Cookie` original só vai para host EXATO e sem downgrade;
/// - cookies recebidos via `Set-Cookie` ficam no `jar` (host exato, com
///   Secure/Path/expiração; Domain ignorado/PSL não usado);
/// - em downgrade https -> http nenhum cookie (original ou do jar) é enviado.
async fn send_following_with_jar(
    client: &Client,
    method: Method,
    url: &str,
    headers: &HeaderMap,
    range: Option<&str>,
    if_range: Option<&str>,
    jar: &mut CookieJar,
    provider: Option<&dyn CookieProvider>,
    chain_timeout: Option<Duration>,
) -> Result<reqwest::Response, CoreError> {
    // Timeout é da CADEIA inteira (todos os hops de redirect), não por
    // requisição (C3): 10 hops lentos não seguram o probe por minutos.
    let deadline = chain_timeout.map(|d| Instant::now() + d);
    let mut current = reqwest::Url::parse(url)
        .map_err(|e| CoreError::invalid(redact_secrets(&format!("URL inválida: {e}"))))?;
    let original_scheme = current.scheme().to_ascii_lowercase();
    let original_host = current
        .host_str()
        .unwrap_or("")
        .to_ascii_lowercase();
    let original_port = effective_port(&current);
    let original_cookies = headers
        .get("cookie")
        .and_then(|v| v.to_str().ok())
        .map(parse_cookie_pairs)
        .unwrap_or_default();
    let mut static_headers = HeaderMap::new();
    for (name, value) in headers.iter() {
        if name.as_str().eq_ignore_ascii_case("cookie") {
            continue;
        }
        static_headers.insert(name.clone(), value.clone());
    }
    let mut method = method;
    let now_secs = now_ms() / 1000;
    for _ in 0..=10 {
        let scheme = current.scheme().to_ascii_lowercase();
        let host = current
            .host_str()
            .unwrap_or("")
            .to_ascii_lowercase();
        let path = current.path().to_string();
        let creds_allowed = is_same_host_no_downgrade(
            &original_scheme,
            &original_host,
            original_port,
            &scheme,
            &host,
            effective_port(&current),
        );
        let downgrade = original_scheme.eq_ignore_ascii_case("https")
            && scheme.eq_ignore_ascii_case("http");
        let mut hop_headers = static_headers.clone();
        if !creds_allowed {
            retain_cross_host_headers(&mut hop_headers, &scheme);
        }
        let provider_cookies = if downgrade {
            HashMap::new()
        } else {
            // Callback do Kotlin protegido como o de snapshot:
            // exceção/panic dele vira "sem cookie", nunca derruba o
            // probe (nem atravessa a FFI como unwind).
            provider
                .and_then(|p| {
                    let url = current.as_str().to_string();
                    std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                        move || p.cookie_for_url(url),
                    ))
                    .ok()
                    .flatten()
                })
                .map(|c| parse_cookie_pairs(&c))
                .unwrap_or_default()
        };
        let cookies = select_hop_cookies(
            jar,
            &original_cookies,
            &provider_cookies,
            creds_allowed,
            downgrade,
            &host,
            &scheme,
            &path,
            now_secs,
        );
        match format_cookie_header(&cookies) {
            Some(value) => {
                hop_headers.insert(HeaderName::from_static("cookie"), value);
            }
            None => {
                let _ = hop_headers.remove("cookie");
            }
        }
        let mut req = client
            .request(method.clone(), current.clone())
            .headers(hop_headers);
        if let Some(deadline) = deadline {
            // Sobra do orçamento da cadeia; o cliente é compartilhado
            // com o download, que não tem timeout total (None).
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(CoreError::http("tempo esgotado aguardando o servidor (cadeia de redirects)"));
            }
            req = req.timeout(remaining);
        }
        if let Some(range) = range {
            req = req.header(RANGE, range);
            // If-Range (A4) só para o host exato sem downgrade, como as
            // credenciais: o validador pertence a este recurso/host; num
            // redirect cross-host ele não vaza nem força 200 no CDN (a
            // divergência de ETag na resposta continua detectável).
            if creds_allowed {
                if let Some(if_range) = if_range {
                    req = req.header(IF_RANGE, if_range);
                }
            }
        }
        let resp = req
            .send()
            .await
            .map_err(|e| CoreError::http(redact_secrets(&format!("rede: {e}"))))?;
        // Captura Set-Cookie com metadados para o jar deste host exato.
        for value in resp.headers().get_all("set-cookie") {
            if let Ok(text) = value.to_str() {
                if let Some((name, cookie)) =
                    parse_set_cookie(text, scheme.eq_ignore_ascii_case("https"), now_secs)
                {
                    let expired = cookie
                        .expires_at
                        .map(|exp| now_secs >= exp)
                        .unwrap_or(false);
                    let host_jar = jar.entry(host.clone()).or_default();
                    if expired {
                        host_jar.remove(&name);
                    } else {
                        host_jar.insert(name, cookie);
                    }
                }
            }
        }
        let status = resp.status();
        if is_followable_redirect(status.as_u16()) {
            let loc = resp
                .headers()
                .get(LOCATION)
                .and_then(|v| v.to_str().ok())
                .map(|s| s.to_string());
            if let Some(loc) = loc {
                let next = current
                    .join(&loc)
                    .map_err(|e| CoreError::http(redact_secrets(&format!("redirect inválido: {e}"))))?;
                current = next;
                if status == reqwest::StatusCode::SEE_OTHER {
                    method = Method::GET;
                }
                continue;
            }
        }
        return Ok(resp);
    }
    Err(CoreError::invalid("muitos redirecionamentos"))
}

/// Variante para downloads: jar local à requisição (o cookie do host final já
/// vai mesclado no header_map pelo run_inner).
async fn send_following(
    client: &Client,
    method: Method,
    url: &str,
    headers: &HeaderMap,
    range: Option<&str>,
    if_range: Option<&str>,
) -> Result<reqwest::Response, CoreError> {
    let mut jar: CookieJar = CookieJar::new();
    send_following_with_jar(
        client, method, url, headers, range, if_range, &mut jar, None, None,
    )
    .await
}

fn build_headers(map: &HashMap<String, String>) -> Result<HeaderMap, CoreError> {
    // Limites sãos (C7): header é metadado, não canal de dados.
    const MAX_HEADERS: usize = 64;
    const MAX_HEADER_VALUE_LEN: usize = 8192;
    if map.len() > MAX_HEADERS {
        return Err(CoreError::invalid(format!("headers demais (máx. {MAX_HEADERS})")));
    }
    let mut out = HeaderMap::new();
    for (k, v) in map {
        if v.len() > MAX_HEADER_VALUE_LEN {
            return Err(CoreError::invalid(format!("valor longo demais em '{k}'")));
        }
        let name = HeaderName::from_bytes(k.trim().as_bytes())
            .map_err(|e| CoreError::invalid(format!("cabeçalho inválido '{k}': {e}")))?;
        let value =
            HeaderValue::from_str(v.trim()).map_err(|e| CoreError::invalid(format!("valor inválido em '{k}': {e}")))?;
        out.insert(name, value);
    }
    Ok(out)
}

fn header_str(headers: &HeaderMap, name: &str) -> Option<String> {
    headers.get(name).and_then(|v| v.to_str().ok()).map(|s| s.to_string())
}

/// Orçamento total do probe (HEAD + GET de confirmação + redirects).
const PROBE_BUDGET: Duration = Duration::from_secs(45);

/// Resultado interno do probe: além do `ProbeResult` público, diz se o
/// GET Range de confirmação PROVOU total/ranges (`confirmed`) ou se é
/// fallback não confirmado (HEAD como dica, 206/416 malformado).
/// Probe não confirmado NUNCA apaga progresso/grade de uma retomada
/// nem mascara retry/fatal/deadline: erro de rede/deadline no GET é
/// erro classificado, sem fallback; fallback só existe para recusa
/// explícita do GET (403/405/501) e, com progresso existente, o
/// run_inner o trata como falha retryable preservando tudo.
struct ProbeInternal {
    probe: ProbeResult,
    confirmed: bool,
    unconfirmed_reason: Option<String>,
}

impl ProbeInternal {
    fn confirmed(probe: ProbeResult) -> Self {
        Self { probe, confirmed: true, unconfirmed_reason: None }
    }
    fn unconfirmed(probe: ProbeResult, reason: String) -> Self {
        Self { probe, confirmed: false, unconfirmed_reason: Some(reason) }
    }
}

/// Total negativo (header mentiroso) normaliza para -1 (desconhecido);
/// nenhum outro negativo vaza para DB/snapshot/contas.
fn normalize_total(total: i64) -> i64 {
    if total < 0 { -1 } else { total }
}

/// Content-Length u64 que não cabe em i64 vira desconhecido (-1),
/// nunca wrap para negativo.
fn normalize_content_length(len: Option<u64>) -> i64 {
    len.and_then(|v| i64::try_from(v).ok()).unwrap_or(-1)
}

async fn probe_remote_core(
    client: &Client,
    url: &str,
    headers: &HashMap<String, String>,
    jar: &mut CookieJar,
    provider: Option<&dyn CookieProvider>,
) -> (Result<ProbeInternal, AttemptError>, String) {
    let header_map = match build_headers(headers) {
        Ok(h) => h,
        Err(e) => return (Err(AttemptError::Fatal(e)), url.to_string()),
    };
    let deadline = Instant::now() + PROBE_BUDGET;
    let remaining = |deadline: Instant| deadline.saturating_duration_since(Instant::now());
    let mut last_final = url.to_string();

    // HEAD é só uma DICA (C3): servidor/CDN mente em Content-Length,
    // Accept-Ranges e ETag, e página de erro HTML responde 200. Quem
    // decide total/ranges/validadores é o GET Range 0-0 de confirmação
    // (1 byte; corpo nunca é lido inteiro). O HEAD ainda serve para:
    // nome/tipo quando o GET omite, e fallback NÃO CONFIRMADO sem
    // ranges quando o GET de confirmação é explicitamente recusado
    // (403/405/501) mas o recurso existe — aí, sem progresso prévio, o
    // download single tenta o GET cheio e a integridade continua
    // conferida no tamanho final. Erro de rede/deadline no GET NÃO
    // vira fallback: é retry/fatal classificado, sem mascarar.
    //
    // DECISÃO declarada (link de uso único): o probe faz DUAS
    // requisições (HEAD + GET Range 0-0) antes do download. Link que
    // se consome num único GET pode morrer no probe — é o preço de
    // não confiar no HEAD (C3); o fallback não adiciona terceira
    // requisição. Quem tem link de uso único deve colar e baixar sem
    // sondar antes (a UI só sonda ao abrir a folha de novo download).
    let mut head_hint: Option<ProbeResult> = None;
    if let Ok(resp) = send_following_with_jar(
        client,
        Method::HEAD,
        url,
        &header_map,
        None,
        None,
        &mut *jar,
        provider,
        Some(remaining(deadline)),
    )
    .await
    {
        last_final = resp.url().to_string();
        if resp.status().is_success() {
            head_hint = Some(ProbeResult {
                total_bytes: normalize_total(
                    header_str(resp.headers(), "content-length")
                        .and_then(|v| v.trim().parse::<i64>().ok())
                        .unwrap_or(-1),
                ),
                supports_ranges: header_str(resp.headers(), ACCEPT_RANGES.as_str())
                    .map(|v| v.to_lowercase().contains("bytes"))
                    .unwrap_or(false),
                etag: header_str(resp.headers(), ETAG.as_str()),
                last_modified: header_str(resp.headers(), LAST_MODIFIED.as_str()),
                final_url: last_final.clone(),
                content_type: header_str(resp.headers(), "content-type"),
                content_disposition: header_str(resp.headers(), "content-disposition"),
                cookies_json: String::new(),
            });
        } else if matches!(resp.status().as_u16(), 408 | 429 | 502 | 503 | 504) {
            // Servidor limitando/sobrecarregado já no HEAD: não cair
            // para o GET martelando — devolve o erro classificado
            // (com Retry-After) para o laço de retry esperar.
            return (
                Err(AttemptError::http(resp.status(), resp.headers())),
                last_final,
            );
        }
        // Outro erro no HEAD (403/405 de CDN que rejeita HEAD):
        // o GET de confirmação decide, como antes.
    }

    if remaining(deadline).is_zero() {
        return (
            Err(AttemptError::retryable(
                "tempo esgotado sondando o servidor".to_string(),
            )),
            last_final,
        );
    }
    let resp = match send_following_with_jar(
        client,
        Method::GET,
        url,
        &header_map,
        Some("bytes=0-0"),
        None,
        &mut *jar,
        provider,
        Some(remaining(deadline)),
    )
    .await
    {
        Ok(r) => r,
        Err(e) => {
            // GET de confirmação caiu na rede (ou estourou o deadline
            // da cadeia): erro classificado para o laço de retry,
            // NUNCA fallback pelo HEAD — mascarar queda/deadline com
            // dica velha apagaria progresso na retomada e esconderia
            // a falha transitória do orçamento de retry.
            return (Err(classify_send_error(e)), last_final);
        }
    };
    let status = resp.status();
    let headers_resp = resp.headers().clone();
    let final_url = resp.url().to_string();
    // Campos de apresentação: GET manda; HEAD só completa o que o GET
    // omitiu no MESMO destino final (redirect divergente não mistura).
    let hint_same_dest = head_hint
        .as_ref()
        .filter(|h| h.final_url == final_url);
    let content_type = header_str(&headers_resp, "content-type")
        .or_else(|| hint_same_dest.and_then(|h| h.content_type.clone()));
    let content_disposition = header_str(&headers_resp, "content-disposition")
        .or_else(|| hint_same_dest.and_then(|h| h.content_disposition.clone()));
    // Validadores: GET manda; HEAD só completa omissão no mesmo destino
    // (perder o ETag enfraqueceria a validação de retomada à toa).
    let etag = header_str(&headers_resp, ETAG.as_str())
        .or_else(|| hint_same_dest.and_then(|h| h.etag.clone()));
    let last_modified = header_str(&headers_resp, LAST_MODIFIED.as_str())
        .or_else(|| hint_same_dest.and_then(|h| h.last_modified.clone()));
    let mk = |total_bytes: i64, supports_ranges: bool, jar: &CookieJar| ProbeResult {
        total_bytes: normalize_total(total_bytes),
        supports_ranges,
        etag: etag.clone(),
        last_modified: last_modified.clone(),
        final_url: final_url.clone(),
        content_type: content_type.clone(),
        content_disposition: content_disposition.clone(),
        cookies_json: serialize_jar(jar),
    };
    if status == reqwest::StatusCode::PARTIAL_CONTENT {
        // 206 só prova ranges se o Content-Range é exatamente o byte
        // pedido com total coerente. 206 mentiroso/malformado vira
        // single com total desconhecido — nunca segmenta no escuro.
        let parsed = header_str(&headers_resp, CONTENT_RANGE.as_str())
            .and_then(|v| parse_content_range(&v));
        let probe = match parsed {
            Some((0, 0, Some(total))) => ProbeInternal::confirmed(mk(total, true, jar)),
            Some((0, 0, None)) => ProbeInternal::confirmed(mk(-1, true, jar)),
            _ => ProbeInternal::unconfirmed(
                mk(-1, false, jar),
                "206 com Content-Range inválido".to_string(),
            ),
        };
        (Ok(probe), final_url)
    } else if status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE {
        // Só `bytes */0` prova recurso vazio. `bytes */N` (N>0) é
        // inconsistência (0-0 deveria caber): total declarado, ranges
        // não provados. Malformado/ausente: total DESCONHECIDO sem
        // ranges — nunca vazio (truncaria o arquivo na retomada).
        let parsed = header_str(&headers_resp, CONTENT_RANGE.as_str())
            .and_then(|v| parse_unsatisfiable_total(&v));
        let probe = match parsed {
            Some(0) => ProbeInternal::confirmed(mk(0, true, jar)),
            Some(total) => ProbeInternal::unconfirmed(
                mk(total, false, jar),
                format!("416 com total {total} para Range 0-0"),
            ),
            None => ProbeInternal::unconfirmed(
                mk(-1, false, jar),
                "416 sem Content-Range válido".to_string(),
            ),
        };
        (Ok(probe), final_url)
    } else if status.is_success() {
        // 200 ao Range: sem ranges, e o total é o do GET — se o HEAD
        // prometeu outro tamanho/tipo (ex.: HTML de erro), o GET vence.
        // Corpo não é lido: drop da resposta fecha sem baixar o arquivo.
        let total = normalize_content_length(resp.content_length());
        (Ok(ProbeInternal::confirmed(mk(total, false, jar))), final_url)
    } else if matches!(status.as_u16(), 403 | 405 | 501) {
        // GET explicitamente recusado mas HEAD viu o recurso:
        // fallback NÃO CONFIRMADO sem ranges (single tenta o GET
        // cheio; com progresso prévio, o run_inner preserva e
        // retenta em vez de apagar). 404/410 e limitadores NÃO caem
        // aqui: recurso sumiu ou servidor pedindo espera vence o
        // HEAD velho, e o erro fatal/retry não é mascarado.
        // Fallback só com a dica do MESMO destino final do GET:
        // HEAD e GET podem seguir redirects divergentes (CDN rotaciona
        // destino entre as duas requisições) e a dica antiga descreve
        // OUTRO recurso — tamanho/nome/validadores dela não valem aqui.
        // Divergiu: erro classificado do GET, sem ressuscitar a dica.
        match hint_same_dest.cloned() {
            Some(mut hint) => {
                hint.supports_ranges = false;
                hint.total_bytes = normalize_total(hint.total_bytes);
                hint.cookies_json = serialize_jar(&*jar);
                let final_url = hint.final_url.clone();
                (
                    Ok(ProbeInternal::unconfirmed(
                        hint,
                        format!("GET Range recusado com HTTP {}", status.as_u16()),
                    )),
                    final_url,
                )
            }
            None => (Err(AttemptError::http(status, &headers_resp)), final_url),
        }
    } else {
        (Err(AttemptError::http(status, &headers_resp)), final_url)
    }
}

async fn probe_remote_with_jar(
    client: &Client,
    url: &str,
    headers: &HashMap<String, String>,
    jar: &mut CookieJar,
) -> Result<ProbeResult, AttemptError> {
    Ok(probe_remote_core(client, url, headers, jar, None)
        .await
        .0?
        .probe)
}

/// Como `probe_remote_with_jar`, mas expõe se o probe foi confirmado
/// pelo GET Range — o run_inner usa para nunca apagar progresso com
/// fallback não confirmado.
async fn probe_remote_internal_with_jar(
    client: &Client,
    url: &str,
    headers: &HashMap<String, String>,
    jar: &mut CookieJar,
) -> Result<ProbeInternal, AttemptError> {
    probe_remote_core(client, url, headers, jar, None).await.0
}

pub async fn probe_remote(
    client: &Client,
    url: &str,
    headers: &HashMap<String, String>,
) -> Result<ProbeResult, CoreError> {
    let mut jar: CookieJar = CookieJar::new();
    probe_remote_with_jar(client, url, headers, &mut jar)
        .await
        .map_err(|e| CoreError::new(e.kind(), e.message().to_string()))
}

fn sha256_of_target(
    target: &Target,
    total: i64,
    cancel: &AtomicBool,
) -> Result<Option<String>, CoreError> {
    let len = if total > 0 { total } else { target.len() };
    let mut hasher = Sha256::new();
    // Bloco menor que 1 MiB: em provider SAF lento, o cancelamento é
    // percebido entre blocos — bloco grande atrasaria o ack do delete.
    let mut buf = vec![0u8; 256 * 1024];
    let mut offset: u64 = 0;
    while (offset as i64) < len {
        if cancel.load(Ordering::Relaxed) {
            return Ok(None);
        }
        // Nunca lê além do total conferido: cauda antiga além dele
        // não entra no hash (A7).
        let remaining = (len - offset as i64) as usize;
        let want = remaining.min(buf.len());
        let n = target.read_at(&mut buf[..want], offset)?;
        if n == 0 {
            return Err(CoreError::io(format!(
                "arquivo truncado durante a verificação SHA-256 em {offset} de {len} bytes"
            )));
        }
        hasher.update(&buf[..n]);
        offset += n as u64;
    }
    if cancel.load(Ordering::Relaxed) {
        return Ok(None);
    }
    Ok(Some(
        hasher
            .finalize()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect(),
    ))
}

pub fn file_name_from_url(url: &str) -> String {
    let path = url.split(['?', '#']).next().unwrap_or(url);
    let last = path.rsplit('/').next().unwrap_or("download");
    let decoded = percent_decode(last);
    if decoded.is_empty() {
        "download".to_string()
    } else {
        decoded
    }
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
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
    String::from_utf8_lossy(&out).to_string()
}

pub fn free_space_for_path_str(path: &str) -> i64 {
    crate::target::free_space_for_path(std::path::Path::new(path))
}

pub fn default_download_dir() -> PathBuf {
    std::env::temp_dir()
}

#[cfg(test)]
mod cookie_tests {
    use super::*;

    fn jar_with(host: &str, name: &str, cookie: JarCookie) -> CookieJar {
        let mut jar: CookieJar = HashMap::new();
        jar.entry(host.to_string()).or_default().insert(name.to_string(), cookie);
        jar
    }

    #[test]
    fn stale_conn_guard_does_not_decrement_new_generation() {
        // Filho abortado dropando o guard depois de a fase nova
        // reivindicar: sem geração, o decremento roubava da
        // contagem nova e o snapshot subcontava conexões.
        let ctl = Arc::new(TaskCtl::new(0));
        let chunk = Arc::new(ChunkState {
            idx: 0,
            start: 0,
            end: AtomicI64::new(99),
            done: AtomicI64::new(0),
            running: Mutex::new(true),
            account_lock: Mutex::new(()),
        });
        let stale = ChunkClaimGuard::new(chunk.clone(), ctl.clone());
        assert_eq!(ctl.conn_active(), 1);
        // Fronteira de fase/execução (stop guard, clear_cancel,
        // entrada do segmentado): zera e invalida o guard velho.
        ctl.conn_reset();
        let fresh = ChunkClaimGuard::new(chunk.clone(), ctl.clone());
        assert_eq!(ctl.conn_active(), 1);
        drop(stale);
        assert_eq!(ctl.conn_active(), 1, "guard velho decrementou a fase nova");
        drop(fresh);
        assert_eq!(ctl.conn_active(), 0);
        // Single em geração própria: fechamento velho não zera o novo.
        let old_single = ctl.conn_set_single();
        let new_single = ctl.conn_set_single();
        ctl.conn_clear_single(old_single);
        assert_eq!(ctl.conn_active(), 1);
        ctl.conn_clear_single(new_single);
        assert_eq!(ctl.conn_active(), 0);
    }

    #[test]
    fn worker_stop_guard_acks_on_panic_unwind() {
        // Panic no worker não pode deixar running=true para sempre: o
        // guard sinaliza o ack no Drop durante o unwind, e quem espera
        // (delete) acorda.
        let ctl = Arc::new(TaskCtl::new(0));
        ctl.running.store(true, Ordering::Relaxed);
        ctl.active_conns.lock_recover().active = 3;
        let stopped = Arc::new(AtomicBool::new(false));
        let (c, s) = (ctl.clone(), stopped.clone());
        let handle = std::thread::spawn(move || {
            let _guard = WorkerStopGuard::new(c, move || {
                s.store(true, Ordering::Relaxed);
            });
            panic!("panic simulado do worker");
        });
        assert!(handle.join().is_err(), "a thread deveria ter panicado");
        assert!(
            ctl.wait_stopped(Duration::from_secs(2)),
            "ack nunca sinalizado após panic"
        );
        assert!(!ctl.running.load(Ordering::Relaxed));
        assert_eq!(ctl.conn_active(), 0);
        assert!(stopped.load(Ordering::Relaxed), "on_stop não rodou");
    }

    #[test]
    fn parse_set_cookie_metadata() {
        let (name, c) = parse_set_cookie(
            "hop=1; Secure; Path=/admin; Max-Age=60; Domain=other.example",
            false,
            1000,
        )
        .unwrap();
        assert_eq!(name, "hop");
        assert_eq!(c.value, "1");
        assert!(c.secure);
        assert_eq!(c.path, "/admin");
        assert_eq!(c.expires_at, Some(1060));

        let (_, c2) = parse_set_cookie(
            "a=b; Expires=Wed, 21 Oct 2015 07:28:00 GMT",
            false,
            1000

        )
        .unwrap();
        assert_eq!(c2.expires_at, Some(1445412480));
        assert_eq!(c2.path, "/");

        // Recebido via HTTPS sem atributo Secure => marcado secure (conservador).
        let (_, c3) = parse_set_cookie("x=1", true, 1000).unwrap();
        assert!(c3.secure);
    }

    #[test]
    fn content_range_parse_and_validate() {
        assert_eq!(
            parse_content_range("bytes 10-19/100"),
            Some((10, 19, Some(100)))
        );
        assert_eq!(parse_content_range("bytes 10-19/*"), Some((10, 19, None)));
        assert_eq!(parse_content_range("bytes */100"), None);
        assert_eq!(parse_content_range("bytes 19-10/100"), None);
        assert_eq!(parse_content_range("bytes 0-100/100"), None);
        assert_eq!(parse_content_range("lixo"), None);
        // end == i64::MAX: rejeitado antes de qualquer end+1 estourar.
        assert_eq!(
            parse_content_range(&format!("bytes 0-{}/ *", i64::MAX).replace(' ', "")),
            None
        );
        assert_eq!(parse_unsatisfiable_total("bytes */400000"), Some(400000));
        assert_eq!(parse_unsatisfiable_total("bytes */0"), Some(0));
        assert_eq!(parse_unsatisfiable_total("bytes 0-9/100"), None);
        assert_eq!(parse_unsatisfiable_total("bytes */*"), None);
        assert_eq!(tiny_progress_delay_ms(1), 50);
        assert_eq!(tiny_progress_delay_ms(16 * 1024 - 1), 50);
        // Migalha de 16-64 KiB: freio proporcional, sem falhar o
        // cap legítimo (não conta no orçamento anti-migalha).
        assert_eq!(tiny_progress_delay_ms(16 * 1024), 25);
        assert_eq!(tiny_progress_delay_ms(64 * 1024 - 1), 25);
        assert_eq!(tiny_progress_delay_ms(64 * 1024), 0);
        assert_eq!(tiny_progress_delay_ms(1_000_000), 0);

        let mut headers = HeaderMap::new();
        // Ausente: erro, nunca aceitar 206 no escuro.
        assert!(validate_content_range(&headers, 0, Some(100)).is_err());
        headers.insert(CONTENT_RANGE, HeaderValue::from_static("bytes 10-19/100"));
        assert_eq!(
            validate_content_range(&headers, 10, Some(100)).unwrap(),
            (19, Some(100))
        );
        // Faixa de outro offset: erro.
        assert!(validate_content_range(&headers, 0, Some(100)).is_err());
        // Total incompatível com o probe: erro.
        assert!(validate_content_range(&headers, 10, Some(200)).is_err());
        // Sem total esperado, faixa válida passa e o total declarado volta.
        assert_eq!(
            validate_content_range(&headers, 10, None).unwrap(),
            (19, Some(100))
        );
        // Faixa com end == i64::MAX é erro, nunca teto estourado.
        let mut huge = HeaderMap::new();
        huge.insert(
            CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes 0-{}/ *", i64::MAX).replace(' ', "")).unwrap(),
        );
        assert!(validate_content_range(&huge, 0, None).is_err());
    }

    #[test]
    fn cookie_applies_rules() {
        // Secure não vai para http, vai para https.
        assert!(!cookie_applies("http", "/x", true, "/", None, 100));
        assert!(cookie_applies("https", "/x", true, "/", None, 100));
        // Path por prefixo.
        assert!(!cookie_applies("https", "/public", false, "/admin", None, 100));
        assert!(cookie_applies("https", "/admin/file", false, "/admin", None, 100));
        // Expirado.
        assert!(!cookie_applies("https", "/x", false, "/", Some(90), 100));
        assert!(cookie_applies("https", "/x", false, "/", Some(110), 100));
    }

    #[test]
    fn downgrade_drops_original_and_jar_cookies() {
        let jar = jar_with(
            "a.example",
            "hop",
            JarCookie {
                value: "1".into(),
                secure: false,
                path: "/".into(),
                expires_at: None,
            },
        );
        let mut original = HashMap::new();
        original.insert("sid".to_string(), "abc".to_string());
        let no_provider: HashMap<String, String> = HashMap::new();
        let downgrade = select_hop_cookies(
            &jar,
            &original,
            &no_provider,
            false,
            true,
            "a.example",
            "http",
            "/file",
            100,
        );
        assert!(downgrade.is_empty(), "downgrade não pode enviar cookies: {downgrade:?}");
        // Mesmo host https (sem downgrade) mantém o cookie do jar.
        let https = select_hop_cookies(
            &jar,
            &original,
            &no_provider,
            true,
            false,
            "a.example",
            "https",
            "/file",
            100,
        );
        assert_eq!(https.get("hop").map(String::as_str), Some("1"));
        assert_eq!(https.get("sid").map(String::as_str), Some("abc"));
        // Cross-host: original não vai, jar do outro host não aparece.
        let cross = select_hop_cookies(
            &jar,
            &original,
            &no_provider,
            false,
            false,
            "b.example",
            "https",
            "/file",
            100,
        );
        assert!(cross.is_empty());
    }

    #[test]
    fn resume_validation_demotes_done_without_disk_backing() {
        // Grade 3x100, DB diz tudo done, arquivo só tem 150 bytes:
        // segmento 0 provado, segmento 1 provado até o EOF, segmento 2 zero.
        let chunks = vec![
            ChunkInfo {
                idx: 0,
                start_bytes: 0,
                end_bytes: 99,
                done_bytes: 100,
            },
            ChunkInfo {
                idx: 1,
                start_bytes: 100,
                end_bytes: 199,
                done_bytes: 100,
            },
            ChunkInfo {
                idx: 2,
                start_bytes: 200,
                end_bytes: 299,
                done_bytes: 100,
            },
        ];
        let (proven, sum, demoted) = validate_resume_chunks(&chunks, 300, 150).unwrap();
        assert!(demoted);
        assert_eq!(sum, 150);
        assert_eq!(proven[0].done_bytes, 100);
        assert_eq!(proven[1].done_bytes, 50);
        assert_eq!(proven[2].done_bytes, 0);
        // Arquivo ausente (len 0): nada provado.
        let (proven, sum, demoted) = validate_resume_chunks(&chunks, 300, 0).unwrap();
        assert!(demoted && sum == 0 && proven.iter().all(|c| c.done_bytes == 0));
        // Arquivo íntegro: nada rebaixado.
        let (_, sum, demoted) = validate_resume_chunks(&chunks, 300, 300).unwrap();
        assert!(!demoted && sum == 300);
        // done além do segmento é limitado ao segmento.
        let over = vec![ChunkInfo {
            idx: 0,
            start_bytes: 0,
            end_bytes: 99,
            done_bytes: 500,
        }];
        let (proven, sum, demoted) = validate_resume_chunks(&over, 100, 100).unwrap();
        assert!(demoted && sum == 100 && proven[0].done_bytes == 100);
        // Grade inconsistente: buraco, sobreposição, fora do total, vazia.
        let gap = vec![
            ChunkInfo {
                idx: 0,
                start_bytes: 0,
                end_bytes: 99,
                done_bytes: 0,
            },
            ChunkInfo {
                idx: 1,
                start_bytes: 101,
                end_bytes: 199,
                done_bytes: 0,
            },
        ];
        assert!(validate_resume_chunks(&gap, 200, 200).is_none());
        let overlap = vec![
            ChunkInfo {
                idx: 0,
                start_bytes: 0,
                end_bytes: 100,
                done_bytes: 0,
            },
            ChunkInfo {
                idx: 1,
                start_bytes: 100,
                end_bytes: 199,
                done_bytes: 0,
            },
        ];
        assert!(validate_resume_chunks(&overlap, 200, 200).is_none());
        assert!(validate_resume_chunks(&chunks, 200, 200).is_none());
        assert!(validate_resume_chunks(&[], 300, 300).is_none());
        // Single: limitado ao disco e ao total.
        assert_eq!(proven_single_downloaded(300, 150, 300), 150);
        assert_eq!(proven_single_downloaded(300, 0, 300), 0);
        assert_eq!(proven_single_downloaded(500, 600, 300), 300);
        assert_eq!(proven_single_downloaded(200, 600, -1), 200);
    }

    #[test]
    fn if_range_prefers_strong_etag_then_last_modified() {
        let lm = "Wed, 01 Jan 2025 00:00:00 GMT";
        // ETag forte vence.
        assert_eq!(
            if_range_value(Some("\"v1\""), Some(lm)).as_deref(),
            Some("\"v1\"")
        );
        // ETag fraco é proibido no If-Range (RFC 9110 13.1.5): cai pro LM.
        assert_eq!(
            if_range_value(Some("W/\"v1\""), Some(lm)).as_deref(),
            Some(lm)
        );
        // Sem ETag: LM válido serve; LM inválido não.
        assert_eq!(if_range_value(None, Some(lm)).as_deref(), Some(lm));
        assert_eq!(if_range_value(None, Some("ontem")), None);
        assert_eq!(if_range_value(Some("W/\"v1\""), None), None);
        assert_eq!(if_range_value(None, None), None);
        assert_eq!(if_range_value(Some(""), Some(lm)).as_deref(), Some(lm));
    }

    #[test]
    fn retry_delay_backoff_jitter_bounds() {
        // Jitter igual: metade fixa + metade sorteada.
        assert_eq!(retry_delay(1, None, 0.0), Duration::from_millis(500));
        assert_eq!(retry_delay(1, None, 1.0), Duration::from_secs(1));
        assert_eq!(retry_delay(2, None, 0.0), Duration::from_secs(1));
        assert_eq!(retry_delay(2, None, 1.0), Duration::from_secs(2));
        assert_eq!(retry_delay(3, None, 1.0), Duration::from_secs(4));
        assert_eq!(retry_delay(4, None, 1.0), Duration::from_secs(8));
        // Teto de 30 s mesmo com muitas consecutivas.
        assert_eq!(retry_delay(20, None, 1.0), Duration::from_secs(30));
        assert_eq!(retry_delay(20, None, 0.0), Duration::from_secs(15));
        // Qualquer jitter fica dentro de [metade, teto da tentativa].
        for consecutive in 1..=8u32 {
            for unit in [0.0, 0.25, 0.5, 0.75, 1.0] {
                let d = retry_delay(consecutive, None, unit);
                let ceiling = retry_delay(consecutive, None, 1.0);
                assert!(d <= ceiling && d >= ceiling / 2, "{consecutive} {unit} {d:?}");
            }
        }
        // Retry-After manda mais que o backoff e nunca é encurtado.
        assert_eq!(
            retry_delay(1, Some(Duration::from_secs(10)), 0.0),
            Duration::from_secs(10)
        );
        let with_jitter = retry_delay(1, Some(Duration::from_secs(10)), 1.0);
        assert!(with_jitter >= Duration::from_secs(10));
        assert!(with_jitter <= Duration::from_millis(10_250));
        // Retry-After gigante respeita o teto.
        assert_eq!(
            retry_delay(1, Some(Duration::from_secs(3600)), 1.0),
            RETRY_AFTER_CAP
        );
        // Jitter sorteado fica em [0, 1).
        for _ in 0..100 {
            let u = jitter_unit();
            assert!((0.0..1.0).contains(&u), "{u}");
        }
    }

    #[test]
    fn retry_after_parse_seconds_date_and_cap() {
        let now = 1_735_689_600; // 2025-01-01T00:00:00Z
        assert_eq!(parse_retry_after("5", now), Some(Duration::from_secs(5)));
        assert_eq!(parse_retry_after(" 0 ", now), Some(Duration::ZERO));
        assert_eq!(
            parse_retry_after("99999", now),
            Some(RETRY_AFTER_CAP),
            "delta gigante tem teto"
        );
        // HTTP-date 90 s no futuro.
        assert_eq!(
            parse_retry_after("Wed, 01 Jan 2025 00:01:30 GMT", now),
            Some(Duration::from_secs(90))
        );
        // Data no passado: pode tentar já.
        assert_eq!(
            parse_retry_after("Wed, 01 Jan 2025 00:00:00 GMT", now + 60),
            Some(Duration::ZERO)
        );
        // Data muito futura: teto.
        assert_eq!(
            parse_retry_after("Thu, 01 Jan 2026 00:00:00 GMT", now),
            Some(RETRY_AFTER_CAP)
        );
        // Malformado: sem instrução, nunca espera inventada.
        assert_eq!(parse_retry_after("-5", now), None);
        assert_eq!(parse_retry_after("logo mais", now), None);
        assert_eq!(parse_retry_after("", now), None);
        // Header presente/ausente.
        let mut headers = HeaderMap::new();
        assert_eq!(retry_after_from_headers(&headers), None);
        headers.insert(RETRY_AFTER, HeaderValue::from_static("3"));
        assert_eq!(
            retry_after_from_headers(&headers),
            Some(Duration::from_secs(3))
        );
    }

    #[test]
    fn http_error_classification_permanent_vs_transient() {
        // Permanentes: repetir não muda a resposta.
        for code in [400, 401, 403, 404, 410, 416, 422, 501, 302] {
            assert!(is_fatal_http_code(code), "{code} deveria ser permanente");
        }
        // Transitórios: limite, timeout e servidor sobrecarregado.
        for code in [408, 429, 500, 502, 503, 504] {
            assert!(!is_fatal_http_code(code), "{code} deveria ser transitório");
        }
        // Sucesso nunca é fatal: o single confere a classificação antes
        // do ramo 200/206, e o fallback do RANGE_IGNORED recebe 200.
        for code in [200, 206] {
            assert!(!is_fatal_http_code(code), "{code} nunca deveria ser fatal");
        }
        // AttemptError::http carrega Retry-After só no transitório.
        let mut headers = HeaderMap::new();
        headers.insert(RETRY_AFTER, HeaderValue::from_static("7"));
        match AttemptError::http(reqwest::StatusCode::TOO_MANY_REQUESTS, &headers) {
            AttemptError::Retryable {
                message,
                retry_after,
                shared_cooldown,
                ..
            } => {
                assert_eq!(message, "HTTP 429");
                assert_eq!(retry_after, Some(Duration::from_secs(7)));
                assert!(shared_cooldown, "429 impõe cooldown compartilhado");
            }
            _ => panic!("429 deveria ser transitório"),
        }
        // 503 sem Retry-After também impõe cooldown (a espera é o
        // backoff calculado); 500 comum, não.
        let bare = HeaderMap::new();
        match AttemptError::http(reqwest::StatusCode::SERVICE_UNAVAILABLE, &bare) {
            AttemptError::Retryable {
                retry_after,
                shared_cooldown,
                ..
            } => {
                assert_eq!(retry_after, None);
                assert!(shared_cooldown, "503 sem Retry-After idem");
            }
            _ => panic!("503 deveria ser transitório"),
        }
        match AttemptError::http(reqwest::StatusCode::INTERNAL_SERVER_ERROR, &bare) {
            AttemptError::Retryable {
                shared_cooldown, ..
            } => assert!(!shared_cooldown, "500 não limita os outros workers"),
            _ => panic!("500 deveria ser transitório"),
        }
        match AttemptError::http(reqwest::StatusCode::NOT_FOUND, &headers) {
            AttemptError::Fatal(err) => assert_eq!(err.msg, "HTTP 404"),
            _ => panic!("404 deveria ser permanente"),
        }
        // Envio: rede transitória, URL/redirect permanente.
        assert!(matches!(
            classify_send_error(CoreError::http("rede: conexão recusada")),
            AttemptError::Retryable { .. }
        ));
        assert!(matches!(
            classify_send_error(CoreError::invalid("muitos redirecionamentos")),
            AttemptError::Fatal(_)
        ));
        // Kind preservado ponta a ponta (crítico): rede io não vira
        // http, escrita fatal mantém io no código persistido.
        assert_eq!(
            classify_send_error(CoreError::io("rede: queda")).code(),
            "io"
        );
        assert_eq!(
            AttemptError::Fatal(CoreError::io("disco cheio")).code(),
            "io"
        );
        assert_eq!(
            AttemptError::retryable_kind(
                "HTTP 500".to_string(),
                crate::model::ErrorKind::Http
            )
            .code(),
            "http"
        );
    }

    #[tokio::test]
    async fn retry_cooldown_extension_during_wait_is_respected() {
        // Worker dormindo no cooldown: outro estende enquanto ele
        // dorme — ele relê o restante e só sai quando zera de
        // verdade. Cancel/fatal acordam na hora, sem esperar o fim.
        let engine = CoreEngine::new(":memory:", None).unwrap();
        let ctl = Arc::new(TaskCtl::new(0));
        ctl.push_retry_cooldown(Duration::from_millis(120));
        let started = Instant::now();
        let (e, c) = (engine.clone(), ctl.clone());
        let waiter = tokio::spawn(async move {
            e.wait_retry_cooldown("cooldown-test", &c).await
        });
        tokio::time::sleep(Duration::from_millis(40)).await;
        ctl.push_retry_cooldown(Duration::from_millis(300));
        assert!(waiter.await.unwrap(), "cooldown zerou: pode pedir");
        assert!(
            started.elapsed() >= Duration::from_millis(300),
            "extensão durante a espera foi ignorada: {:?}",
            started.elapsed()
        );

        // Cancel durante a espera: acorda já e sai com false.
        ctl.push_retry_cooldown(Duration::from_millis(900));
        let (e, c) = (engine.clone(), ctl.clone());
        let waiter = tokio::spawn(async move {
            e.wait_retry_cooldown("cooldown-test", &c).await
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        let cancelled_at = Instant::now();
        ctl.request_cancel();
        assert!(!waiter.await.unwrap(), "cancelado não pede de novo");
        assert!(
            cancelled_at.elapsed() < Duration::from_millis(400),
            "cancel demorou a acordar o cooldown: {:?}",
            cancelled_at.elapsed()
        );
    }

    #[test]
    fn partition_caps_chunk_count_for_huge_files() {
        // 1 TiB: sem teto seriam ~16 mil segmentos de 64 MiB.
        let chunks = partition(1024 * 1024 * 1024 * 1024, 32);
        assert!(
            chunks.len() <= MAX_PARTITION_CHUNKS as usize,
            "{} chunks",
            chunks.len()
        );
        // Grade contígua cobrindo o total inteiro.
        assert_eq!(chunks.first().unwrap().start_bytes, 0);
        assert_eq!(
            chunks.last().unwrap().end_bytes,
            1024 * 1024 * 1024 * 1024 - 1
        );
        for pair in chunks.windows(2) {
            assert_eq!(pair[1].start_bytes, pair[0].end_bytes + 1);
        }
        // Arquivo comum mantém o alvo de ~8 segmentos por conexão.
        assert_eq!(partition(8 * 1024 * 1024, 4).len(), 32);
    }

    #[test]
    fn split_point_only_for_big_tail() {
        // Restante pequeno: não compensa requisição nova.
        assert_eq!(split_point(0, 0, 1024), None);
        assert_eq!(split_point(0, 0, TAIL_SPLIT_MIN_REMAINING - 2), None);
        // Cauda de 8 MiB com 2 MiB feitos: corta no meio do restante,
        // sempre à frente do done e contíguo.
        let (new_end, new_start) = split_point(0, 2 * 1024 * 1024, 10 * 1024 * 1024 - 1).unwrap();
        assert_eq!(new_start, new_end + 1);
        assert_eq!(new_end, 6 * 1024 * 1024 - 1);
        assert!(new_end >= 2 * 1024 * 1024);
    }

    #[test]
    fn account_chunk_bytes_caps_at_shrunk_end() {
        let ctl = TaskCtl::new(0);
        let chunk = ChunkState {
            idx: 0,
            start: 0,
            end: AtomicI64::new(999),
            done: AtomicI64::new(900),
            running: Mutex::new(true),
            account_lock: Mutex::new(()),
        };
        // Dono escreveu 200 bytes a partir de 900, mas a divisão
        // encurtou o fim para 999: só 100 contam aqui.
        assert_eq!(account_chunk_bytes(&ctl, &chunk, 900, 200), 100);
        assert_eq!(chunk.done.load(Ordering::Relaxed), 1000);
        assert_eq!(ctl.downloaded.load(Ordering::Relaxed), 100);
        assert!(chunk.is_done());
        // Além do fim: nada conta (novo dono conta ao reescrever).
        assert_eq!(account_chunk_bytes(&ctl, &chunk, 1000, 50), 0);
        assert_eq!(ctl.downloaded.load(Ordering::Relaxed), 100);
    }

    #[test]
    fn shared_client_reuses_by_config_and_evicts() {
        let dir = std::env::temp_dir().join(format!(
            "fluxdl-client-cache-{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .subsec_nanos()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let engine = CoreEngine::new(dir.join("db.sqlite").to_str().unwrap(), None).unwrap();
        let a = engine.shared_client(None).unwrap();
        let b = engine.shared_client(None).unwrap();
        assert!(Arc::ptr_eq(&a, &b), "mesma config reusa pool/TLS");
        // Proxy diferente é cliente próprio: rota de um download nunca
        // vaza para outro.
        let proxied = engine
            .shared_client(Some("http://127.0.0.1:18080"))
            .unwrap();
        assert!(!Arc::ptr_eq(&a, &proxied));
        // Proxy inválido falha e não entra no cache.
        assert!(engine.shared_client(Some("://invalido")).is_err());
        // Teto do cache: configurações novas despejam as antigas.
        for port in 18081..18090 {
            engine
                .shared_client(Some(&format!("http://127.0.0.1:{port}")))
                .unwrap();
        }
        assert_eq!(engine.clients.lock().unwrap().len(), CLIENT_CACHE_MAX);
        engine.shutdown();
        assert!(
            engine.clients.lock().unwrap().is_empty(),
            "shutdown deve soltar o cache de clientes/pools"
        );
    }

    #[test]
    fn try_split_tail_persists_contiguous_grade() {
        let dir = std::env::temp_dir().join(format!(
            "fluxdl-split-{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .subsec_nanos()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let engine = CoreEngine::new(dir.join("db.sqlite").to_str().unwrap(), None).unwrap();
        let total = 16 * 1024 * 1024i64;
        engine
            .db
            .replace_chunks(
                "dl",
                &[ChunkInfo {
                    idx: 0,
                    start_bytes: 0,
                    end_bytes: total - 1,
                    done_bytes: 0,
                }],
            )
            .unwrap();
        let owner = Arc::new(ChunkState {
            idx: 0,
            start: 0,
            end: AtomicI64::new(total - 1),
            done: AtomicI64::new(0),
            running: Mutex::new(true),
            account_lock: Mutex::new(()),
        });
        let states = Arc::new(Mutex::new(vec![owner.clone()]));
        let ctl = TaskCtl::new(0);
        let new = engine.try_split_tail("dl", &ctl, &states).unwrap();
        assert_eq!(owner.end(), total / 2 - 1);
        assert_eq!(new.start, total / 2);
        assert_eq!(new.end(), total - 1);
        assert!(*new.running.lock().unwrap(), "metade nova já reivindicada");
        // Grade persistida contígua e ordenada por start (retomada).
        let grade = engine.db.load_chunks("dl").unwrap();
        assert_eq!(grade.len(), 2);
        assert_eq!(grade[0].end_bytes + 1, grade[1].start_bytes);
        assert_eq!(grade[1].end_bytes, total - 1);
        // Restante de cada metade (8 MiB) ainda é divisível; depois de
        // dividir até abaixo do mínimo, para.
        let mut splits = 1;
        while engine.try_split_tail("dl", &ctl, &states).is_some() {
            splits += 1;
            assert!(splits < 32, "divisão sem freio");
        }
        let grade = engine.db.load_chunks("dl").unwrap();
        let mut expected = 0;
        for c in &grade {
            assert_eq!(c.start_bytes, expected, "grade com buraco/sobreposição");
            expected = c.end_bytes + 1;
        }
        assert_eq!(expected, total);
        engine.shutdown();
    }

    #[test]
    fn etag_divergence_uses_opaque_tag() {
        assert!(etag_diverges(Some("\"v1\""), Some("\"v2\"")));
        assert!(etag_diverges(Some("W/\"v1\""), Some("\"v2\"")));
        // Mesma tag opaca com força diferente não diverge, mas
        // fraco NÃO prova mesma versão byte a byte.
        assert!(!etag_diverges(Some("\"v1\""), Some("W/\"v1\"")));
        assert!(!etag_same_opaque(Some("\"v1\""), Some("W/\"v1\"")));
        assert!(!etag_same_opaque(Some("W/\"v1\""), Some("W/\"v1\"")));
        assert!(etag_same_opaque(Some("\"v1\""), Some("\"v1\"")));
        // Ausência não prova divergência nem igualdade.
        assert!(!etag_diverges(Some("\"v1\""), None));
        assert!(!etag_diverges(None, Some("\"v2\"")));
        assert!(!etag_same_opaque(Some("\"v1\""), None));
    }

    #[test]
    fn validator_changed_weak_etag_never_proves_same_file() {
        let row = |etag: Option<&str>, lm: Option<&str>| DownloadRow {
            id: "dl".to_string(),
            url: "http://exemplo/a.bin".to_string(),
            file_name: "a.bin".to_string(),
            output_uri: None,
            output_path: None,
            status: st::PAUSED.to_string(),
            total_bytes: 1000,
            downloaded_bytes: 500,
            supports_ranges: true,
            etag: etag.map(|e| e.to_string()),
            last_modified: lm.map(|e| e.to_string()),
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
            scheduled_at_ms: 0,
            created_at_ms: 0,
            segments_total: 0,
        };
        let probe = |etag: Option<&str>, lm: Option<&str>| ProbeResult {
            total_bytes: 1000,
            supports_ranges: true,
            etag: etag.map(|e| e.to_string()),
            last_modified: lm.map(|e| e.to_string()),
            final_url: "http://exemplo/a.bin".to_string(),
            content_type: None,
            content_disposition: None,
            cookies_json: "{}".to_string(),
        };
        let lm = Some("Wed, 21 Oct 2015 07:28:00 GMT");
        // Forte igual prova; fraco igual sem Last-Modified não.
        assert!(!validator_changed(
            &row(Some("\"v1\""), None),
            &probe(Some("\"v1\""), None)
        ));
        assert!(validator_changed(
            &row(Some("W/\"v1\""), None),
            &probe(Some("W/\"v1\""), None)
        ));
        assert!(validator_changed(
            &row(Some("\"v1\""), None),
            &probe(Some("W/\"v1\""), None)
        ));
        // Fraco igual com Last-Modified igual: prova pelo LM.
        assert!(!validator_changed(
            &row(Some("W/\"v1\""), lm),
            &probe(Some("W/\"v1\""), lm)
        ));
        // Tag opaca diferente sempre mudou.
        assert!(validator_changed(
            &row(Some("W/\"v1\""), lm),
            &probe(Some("W/\"v2\""), lm)
        ));
    }

    #[test]
    fn probe_total_normalization() {
        // Negativo de header mentiroso vira desconhecido (-1), nunca
        // outro negativo; u64 que não cabe em i64 não dá wrap.
        assert_eq!(normalize_total(-5), -1);
        assert_eq!(normalize_total(-1), -1);
        assert_eq!(normalize_total(0), 0);
        assert_eq!(normalize_total(5000), 5000);
        assert_eq!(normalize_content_length(None), -1);
        assert_eq!(normalize_content_length(Some(5000)), 5000);
        assert_eq!(normalize_content_length(Some(u64::MAX)), -1);
        assert_eq!(
            normalize_content_length(Some(i64::MAX as u64)),
            i64::MAX
        );
    }

    #[test]
    fn segmented_worker_panic_outside_index_zero_fails_without_deadlock() {
        // B5 (rodada 4): worker de índice 1 panica após reivindicar
        // um chunk pequeno (indivisível), segurando o first_error.
        // O worker 0 está com o outro chunk pequeno numa resposta
        // lenta. Antes: o pai aguardava o handle 0, o sobrevivente
        // terminava o chunk e dormia na espera de cauda (chunk do
        // panificado running=true, sem fatal_stop) — deadlock. Agora
        // o wrapper do spawn registra o erro + fatal_stop na hora, o
        // guard libera o chunk e o resultado é FAILED honesto.
        use std::io::{Read, Write};
        let total: i64 = 512 * 1024;
        let data: Vec<u8> = (0..total).map(|i| (i % 251) as u8).collect();
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server_data = data.clone();
        std::thread::spawn(move || {
            for stream in listener.incoming().take(4) {
                let Ok(mut stream) = stream else { break };
                let data = server_data.clone();
                std::thread::spawn(move || {
                    let mut buf = [0u8; 4096];
                    let mut req = String::new();
                    loop {
                        match stream.read(&mut buf) {
                            Ok(0) | Err(_) => return,
                            Ok(n) => {
                                req.push_str(&String::from_utf8_lossy(&buf[..n]));
                                if req.contains("\r\n\r\n") {
                                    break;
                                }
                            }
                        }
                    }
                    // Resposta lenta: garante que os dois workers
                    // reivindicam um chunk cada antes de qualquer
                    // conclusão (sem isso o worker 0 poderia pegar os
                    // dois e o panic nunca aconteceria).
                    std::thread::sleep(Duration::from_millis(300));
                    let range = req
                        .lines()
                        .find_map(|l| l.to_ascii_lowercase().strip_prefix("range:").map(|v| v.trim().to_string()))
                        .unwrap_or_default();
                    let (from, to) = range
                        .strip_prefix("bytes=")
                        .and_then(|r| r.split_once('-'))
                        .and_then(|(a, b)| Some((a.parse::<usize>().ok()?, b.parse::<usize>().ok()?)))
                        .unwrap_or((0, data.len() - 1));
                    let body = &data[from..=to];
                    let head = format!(
                        "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes {from}-{to}/{}\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n",
                        data.len(),
                        body.len()
                    );
                    let _ = stream.write_all(head.as_bytes());
                    let _ = stream.write_all(body);
                });
            }
        });

        let dir = std::env::temp_dir().join(format!(
            "fluxdl-panic-b5-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .subsec_nanos()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let engine = CoreEngine::new(dir.join("db.sqlite").to_str().unwrap(), None).unwrap();
        engine
            .db
            .replace_chunks(
                "dl-panic",
                &[
                    ChunkInfo { idx: 0, start_bytes: 0, end_bytes: total / 2 - 1, done_bytes: 0 },
                    ChunkInfo { idx: 1, start_bytes: total / 2, end_bytes: total - 1, done_bytes: 0 },
                ],
            )
            .unwrap();
        let row = DownloadRow {
            id: "dl-panic".to_string(),
            url: format!("http://{addr}/a.bin"),
            file_name: "a.bin".to_string(),
            output_uri: None,
            output_path: None,
            status: st::DOWNLOADING.to_string(),
            total_bytes: total,
            downloaded_bytes: 0,
            supports_ranges: true,
            etag: None,
            last_modified: None,
            connections: 2,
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
            scheduled_at_ms: 0,
            created_at_ms: 0,
            segments_total: 2,
        };
        let ctl = Arc::new(TaskCtl::new(0));
        let target = Arc::new(Target::open_path(&dir.join("a.bin")).unwrap());
        let per_item = Arc::new(RateLimiter::new(0));
        let client = Client::new();
        let headers = HeaderMap::new();
        let validator = RangeValidator::default();
        let url = row.url.clone();

        // Guard Drop desarma o gancho em qualquer saída — inclusive
        // se o block_on panicar: gancho ligado contaminaria o
        // processo de teste inteiro (escopado por id, só este
        // download panica; mesmo assim não fica ligado).
        struct PanicHookGuard;
        impl Drop for PanicHookGuard {
            fn drop(&mut self) {
                *lock_recover(&TEST_PANIC_DOWNLOAD) = None;
            }
        }
        *lock_recover(&TEST_PANIC_DOWNLOAD) = Some("dl-panic".to_string());
        let _panic_hook = PanicHookGuard;
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let result = runtime.block_on(async {
            tokio::time::timeout(
                Duration::from_secs(10),
                engine.download_segmented(
                    "dl-panic", &ctl, &client, &headers, &target, &per_item, &row, total,
                    &url, &validator,
                ),
            )
            .await
        });

        let result = result.expect("download_segmented travou após panic do worker 1 (B5)");
        let err = result.expect_err("panic de worker deveria virar erro honesto");
        assert!(err.msg.contains("worker de segmento"), "erro inesperado: {err}");
        assert!(!ctl.cancel.load(Ordering::Relaxed), "cancel espúrio ligado");
        assert!(ctl.fatal_stop.load(Ordering::Relaxed));
        assert_eq!(ctl.conn_active(), 0);
        let states = lock_recover(&ctl.chunks).clone().expect("grade viva");
        assert!(
            lock_recover(&states).iter().all(|c| !*lock_recover(&c.running)),
            "chunk ficou running=true após panic"
        );
        engine.shutdown();
    }
}
