//! Limitador de velocidade simples (reserva de cota): cada bloco lido agenda
//! seu instante no futuro e dorme até ele. Vale para o limite global
//! (compartilhado) e para o limite por item (um limitador por download).

use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Mutex;
use std::time::Duration;
use tokio::time::Instant;

pub struct RateLimiter {
    limit_bps: AtomicI64,
    next_ns: Mutex<Instant>,
}

impl RateLimiter {
    pub fn new(limit_bps: i64) -> Self {
        RateLimiter {
            limit_bps: AtomicI64::new(limit_bps),
            next_ns: Mutex::new(Instant::now()),
        }
    }

    pub fn set_limit(&self, limit_bps: i64) {
        self.limit_bps.store(limit_bps, Ordering::Relaxed);
    }

    pub fn limit(&self) -> i64 {
        self.limit_bps.load(Ordering::Relaxed)
    }

    /// Bloqueia (async) até o instante reservado para `bytes` bytes.
    pub async fn acquire(&self, bytes: usize) {
        let limit = self.limit();
        if limit <= 0 || bytes == 0 {
            return;
        }
        let wait = {
            let mut next = self.next_ns.lock().unwrap();
            let now = Instant::now();
            let scheduled = if *next < now { now } else { *next };
            let span = Duration::from_secs_f64(bytes as f64 / limit as f64);
            *next = scheduled + span;
            scheduled.duration_since(now)
        };
        if wait > Duration::ZERO {
            tokio::time::sleep(wait).await;
        }
    }
}
