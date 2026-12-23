//! Limitador de velocidade simples (reserva de cota): cada bloco lido agenda
//! seu instante no futuro e dorme até ele. Vale para o limite global
//! (compartilhado) e para o limite por item (um limitador por download).
//!
//! A espera é cancelável (B3): quem cancela/pausa acorda na hora via
//! `Notify`, sem polling, e a reserva feita é devolvida (`refund`) para não
//! consumir cota de um bloco que nunca será escrito nem atrasar os outros
//! downloads além do necessário.

use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Mutex, MutexGuard};
use std::time::Duration;
use tokio::sync::Notify;
use tokio::time::Instant;

/// Lock tolerante a poison (B6a): `reserve` pode panicar no
/// overflow de `scheduled + span` SEGURANDO o lock — a atribuição
/// não acontece, `next_ns` fica com o valor anterior consistente,
/// e recuperar é seguro. `unwrap()` envenenaria o limitador
/// global para sempre (todo download seguinte panificaria).
fn lock_recover<'a, T>(mutex: &'a Mutex<T>) -> MutexGuard<'a, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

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

    fn span(&self, bytes: usize) -> Option<Duration> {
        let limit = self.limit();
        if limit <= 0 || bytes == 0 {
            None
        } else {
            Some(Duration::from_secs_f64(bytes as f64 / limit as f64))
        }
    }

    /// Reserva o instante de `bytes` bytes e devolve quanto esperar.
    fn reserve(&self, span: Duration) -> Duration {
        let mut next = lock_recover(&self.next_ns);
        let now = Instant::now();
        let scheduled = if *next < now { now } else { *next };
        *next = scheduled + span;
        scheduled.duration_since(now)
    }

    /// Devolve uma reserva: o relógio de cota volta exatamente o `span`
    /// reservado na aquisição, para o cancelado não consumir banda dos
    /// próximos. Recalcular o span com o limite atual devolveria valor
    /// errado se o limite mudou entre adquirir e devolver. Quem já está
    /// dormindo com horário antigo não acorda mais cedo (limitação
    /// conhecida); as próximas reservas já enxergam a cota devolvida.
    pub fn refund_span(&self, span: Duration) {
        if span.is_zero() {
            return;
        }
        let mut next = lock_recover(&self.next_ns);
        // Sem clamp para `now`: a cauda da fila pode estar no passado e
        // `reserve` já faz o max com o instante atual.
        if let Some(earlier) = (*next).checked_sub(span) {
            *next = earlier;
        }
    }

    /// Bloqueia (async) até o instante reservado para `bytes` bytes.
    pub async fn acquire(&self, bytes: usize) {
        if let Some(span) = self.span(bytes) {
            let wait = self.reserve(span);
            if wait > Duration::ZERO {
                tokio::time::sleep(wait).await;
            }
        }
    }

    /// Como `acquire`, mas acorda imediatamente se `cancel` for ligado
    /// (sinalizado em `notify`). Retorna `Some(span)` com o span exato
    /// reservado (ZERO se sem limite) para o chamador devolver via
    /// `refund_span` se desistir do bloco; `None` se cancelado — antes de
    /// reservar (sem consumir cota) ou durante a espera (reserva já
    /// devolvida aqui, pelo span exato).
    pub async fn acquire_cancellable(
        &self,
        bytes: usize,
        cancel: &AtomicBool,
        notify: &Notify,
    ) -> Option<Duration> {
        let never = AtomicBool::new(false);
        let never_notify = Notify::new();
        self.acquire_stoppable(bytes, cancel, notify, &never, &never_notify)
            .await
    }

    /// Como `acquire_cancellable`, mas também acorda com uma segunda
    /// parada (`stop`, ex.: fatal_stop de outro worker segmentado).
    /// Sem isto, um worker dormindo no rate limiter ignorava o
    /// fatal_stop até o sono acabar — atrasando o fallback/ack e
    /// podendo escrever o bloco depois da parada. A reserva é
    /// devolvida em qualquer parada, como no cancel.
    pub async fn acquire_stoppable(
        &self,
        bytes: usize,
        cancel: &AtomicBool,
        notify: &Notify,
        stop: &AtomicBool,
        stop_notify: &Notify,
    ) -> Option<Duration> {
        let stopped = || {
            cancel.load(Ordering::Relaxed) || stop.load(Ordering::Relaxed)
        };
        if stopped() {
            return None;
        }
        let span = match self.span(bytes) {
            Some(s) => s,
            None => return Some(Duration::ZERO),
        };
        let wait = self.reserve(span);
        if wait == Duration::ZERO {
            // Sem espera, mas se parou durante a reserva, devolve a cota.
            if stopped() {
                self.refund_span(span);
                return None;
            }
            return Some(span);
        }
        tokio::select! {
            _ = tokio::time::sleep(wait) => {
                if stopped() {
                    self.refund_span(span);
                    None
                } else {
                    Some(span)
                }
            }
            _ = wait_cancelled(cancel, notify) => {
                self.refund_span(span);
                None
            }
            _ = wait_cancelled(stop, stop_notify) => {
                self.refund_span(span);
                None
            }
        }
    }
}

/// Espera o cancelamento sem polling e sem perder o sinal: o `Notified` é
/// registrado (`enable`) antes de reler a flag, então um `notify_waiters`
/// entre a leitura e a espera não se perde.
pub async fn wait_cancelled(cancel: &AtomicBool, notify: &Notify) {
    loop {
        if cancel.load(Ordering::Relaxed) {
            return;
        }
        let notified = notify.notified();
        tokio::pin!(notified);
        if notified.as_mut().enable() {
            continue;
        }
        if cancel.load(Ordering::Relaxed) {
            return;
        }
        notified.await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[tokio::test]
    async fn cancel_during_wait_returns_fast_and_refunds() {
        // 1_000 B/s: a primeira reserva empurra a cota 1 s; a segunda
        // esperaria ~1 s se o cancelamento não interrompesse o sono.
        let limiter = Arc::new(RateLimiter::new(1_000));
        let cancel = Arc::new(AtomicBool::new(false));
        let notify = Arc::new(Notify::new());
        assert!(limiter.acquire_cancellable(1_000, &cancel, &notify).await.is_some());

        let (l, c, n) = (limiter.clone(), cancel.clone(), notify.clone());
        let waiter = tokio::spawn(async move { l.acquire_cancellable(1_000, &c, &n).await });
        tokio::time::sleep(Duration::from_millis(50)).await;
        let started = Instant::now();
        cancel.store(true, Ordering::Relaxed);
        notify.notify_waiters();
        let acquired = tokio::time::timeout(Duration::from_secs(2), waiter)
            .await
            .expect("cancel deveria acordar a espera")
            .unwrap();
        assert!(acquired.is_none(), "cancelado não adquire cota");
        assert!(
            started.elapsed() < Duration::from_millis(500),
            "acordou tarde demais: {:?}",
            started.elapsed()
        );

        // Reserva devolvida: a próxima aquisição espera só a cota legítima
        // da primeira reserva (~1 s desde o início), não os ~2 s que
        // herdaria se a reserva cancelada continuasse na fila.
        cancel.store(false, Ordering::Relaxed);
        let started = Instant::now();
        assert!(limiter.acquire_cancellable(1, &cancel, &notify).await.is_some());
        assert!(
            started.elapsed() < Duration::from_millis(1_500),
            "cota do cancelado vazou para o próximo: {:?}",
            started.elapsed()
        );
    }

    #[tokio::test]
    async fn cancelled_before_reserve_consumes_nothing() {
        let limiter = RateLimiter::new(1_000);
        let cancel = AtomicBool::new(true);
        let notify = Notify::new();
        assert!(limiter.acquire_cancellable(10_000, &cancel, &notify).await.is_none());
        cancel.store(false, Ordering::Relaxed);
        let started = Instant::now();
        assert!(limiter.acquire_cancellable(1, &cancel, &notify).await.is_some());
        assert!(started.elapsed() < Duration::from_millis(500));
    }

    #[tokio::test]
    async fn refund_returns_exact_reserved_span_even_if_limit_changed() {
        // Reserva 1 s de cota a 1_000 B/s; o limite sobe 1000x antes da
        // devolução. Devolver recalculando pelo limite atual retornaria
        // ~1 ms e a próxima aquisição esperaria ~1 s; devolver o span
        // exato zera a fila.
        let limiter = RateLimiter::new(1_000);
        let cancel = AtomicBool::new(false);
        let notify = Notify::new();
        let span = limiter
            .acquire_cancellable(1_000, &cancel, &notify)
            .await
            .expect("primeira aquisição");
        assert_eq!(span, Duration::from_secs(1));
        limiter.set_limit(1_000_000);
        limiter.refund_span(span);
        limiter.set_limit(1_000);
        let started = Instant::now();
        assert!(limiter.acquire_cancellable(1, &cancel, &notify).await.is_some());
        assert!(
            started.elapsed() < Duration::from_millis(500),
            "refund não devolveu o span exato: {:?}",
            started.elapsed()
        );
    }

    #[tokio::test]
    async fn fatal_stop_during_wait_returns_fast_and_refunds() {
        // Worker segmentado dormindo no rate limiter quando outro
        // worker erra fatal: a espera acorda na hora (não segura o
        // fallback/ack até o sono acabar) e a reserva é devolvida.
        let limiter = Arc::new(RateLimiter::new(1_000));
        let cancel = Arc::new(AtomicBool::new(false));
        let notify = Arc::new(Notify::new());
        let stop = Arc::new(AtomicBool::new(false));
        let stop_notify = Arc::new(Notify::new());
        assert!(limiter
            .acquire_stoppable(1_000, &cancel, &notify, &stop, &stop_notify)
            .await
            .is_some());

        let (l, c, n, s, sn) = (
            limiter.clone(),
            cancel.clone(),
            notify.clone(),
            stop.clone(),
            stop_notify.clone(),
        );
        let waiter = tokio::spawn(async move {
            l.acquire_stoppable(1_000, &c, &n, &s, &sn).await
        });
        tokio::time::sleep(Duration::from_millis(50)).await;
        let started = Instant::now();
        stop.store(true, Ordering::Relaxed);
        stop_notify.notify_waiters();
        let acquired = tokio::time::timeout(Duration::from_secs(2), waiter)
            .await
            .expect("fatal_stop deveria acordar a espera")
            .unwrap();
        assert!(acquired.is_none(), "parado não adquire cota");
        assert!(
            started.elapsed() < Duration::from_millis(500),
            "acordou tarde demais: {:?}",
            started.elapsed()
        );
    }
}
