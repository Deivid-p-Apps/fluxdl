//! Benchmark reproduzível da coalescência de escrita (ciclo 6).
//!
//! Método: escreve o mesmo total em um arquivo pré-alocado no page
//! cache, sem fsync, alternando a ordem das variantes a cada rodada e
//! reportando a mediana. A variante direta faz um `write_all_at` por
//! pedaço de rede simulado; a coalescida acumula os pedaços até o teto
//! e só então escreve. Isto mede custo de syscall/cópia neste ambiente,
//! não velocidade de disco nem do aparelho.
//!
//! Uso:
//! `cargo run --release --example bench_write_coalesce -- [MiB] [rodadas] [pedaço KiB] [coalescer KiB]`
//! Padrão: 256 MiB, 7 rodadas, pedaços de 16 KiB, coalescer a 128 KiB.

use std::fs::OpenOptions;
use std::os::unix::fs::FileExt;
use std::time::{Duration, Instant};

fn median(mut values: Vec<Duration>) -> Duration {
    values.sort();
    values[values.len() / 2]
}

fn write_direct(file: &std::fs::File, total: usize, piece: &[u8]) -> usize {
    let mut offset = 0usize;
    let mut writes = 0usize;
    while offset < total {
        let n = piece.len().min(total - offset);
        file.write_all_at(&piece[..n], offset as u64).unwrap();
        offset += n;
        writes += 1;
    }
    writes
}

fn write_coalesced(
    file: &std::fs::File,
    total: usize,
    piece: &[u8],
    coalesce_bytes: usize,
) -> usize {
    let mut pending = Vec::with_capacity(coalesce_bytes);
    let mut received = 0usize;
    let mut offset = 0usize;
    let mut writes = 0usize;
    while received < total {
        let n = piece.len().min(total - received);
        let mut input = &piece[..n];
        received += n;
        while !input.is_empty() {
            let room = coalesce_bytes - pending.len();
            let take = room.min(input.len());
            pending.extend_from_slice(&input[..take]);
            input = &input[take..];
            if pending.len() == coalesce_bytes {
                file.write_all_at(&pending, offset as u64).unwrap();
                offset += pending.len();
                writes += 1;
                pending.clear();
            }
        }
    }
    if !pending.is_empty() {
        file.write_all_at(&pending, offset as u64).unwrap();
        writes += 1;
    }
    writes
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let parse = |idx: usize, default: usize| {
        args.get(idx)
            .and_then(|v| v.parse::<usize>().ok())
            .filter(|v| *v > 0)
            .unwrap_or(default)
    };
    let total = parse(1, 256) * 1024 * 1024;
    let rounds = parse(2, 7);
    let piece = vec![0x5au8; parse(3, 16) * 1024];
    let coalesce_bytes = parse(4, 128) * 1024;

    let path = std::env::temp_dir().join(format!(
        "fluxdl-bench-write-coalesce-{}",
        std::process::id()
    ));
    let file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .read(true)
        .write(true)
        .open(&path)
        .unwrap();
    file.set_len(total as u64).unwrap();
    file.sync_all().unwrap();

    let mut direct_times = Vec::new();
    let mut coalesced_times = Vec::new();
    let mut direct_writes = 0;
    let mut coalesced_writes = 0;
    for round in 0..rounds {
        // Alterna a ordem para não favorecer sempre a mesma variante
        // com page cache/estado térmico do ambiente.
        if round % 2 == 0 {
            let started = Instant::now();
            direct_writes = write_direct(&file, total, &piece);
            direct_times.push(started.elapsed());
            let started = Instant::now();
            coalesced_writes = write_coalesced(&file, total, &piece, coalesce_bytes);
            coalesced_times.push(started.elapsed());
        } else {
            let started = Instant::now();
            coalesced_writes = write_coalesced(&file, total, &piece, coalesce_bytes);
            coalesced_times.push(started.elapsed());
            let started = Instant::now();
            direct_writes = write_direct(&file, total, &piece);
            direct_times.push(started.elapsed());
        }
    }
    drop(file);
    let _ = std::fs::remove_file(path);

    let direct = median(direct_times);
    let coalesced = median(coalesced_times);
    let delta_pct = (direct.as_secs_f64() - coalesced.as_secs_f64()) / direct.as_secs_f64() * 100.0;
    println!(
        "método: total={} MiB rodadas={} pedaço={} KiB coalescer={} KiB page-cache sem fsync",
        total / 1024 / 1024,
        rounds,
        piece.len() / 1024,
        coalesce_bytes / 1024
    );
    println!("direto:    mediana={direct:?} writes={direct_writes}");
    println!("coalescido: mediana={coalesced:?} writes={coalesced_writes}");
    println!("diferença da mediana: {delta_pct:.1}% (positivo = coalescido mais rápido)");
}
