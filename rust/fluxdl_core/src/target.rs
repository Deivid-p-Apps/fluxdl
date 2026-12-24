//! Destino do arquivo: caminho comum ou descritor (fd) do MediaStore/SAF.
//! Escritas posicionais (`write_at`) permitem muitos segmentos no mesmo arquivo
//! e arquivos > 4 GB sem carregar nada na memória.

use std::fs::{File, OpenOptions};
use std::io;
use std::os::unix::fs::{FileExt, MetadataExt};
use std::os::unix::io::FromRawFd;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use crate::model::CoreError;

/// Resultado de um sync com teto de frequência (ver `sync_throttled`).
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum SyncOutcome {
    /// Sincronizou agora: o snapshot pré-sync pode ser persistido.
    Synced,
    /// Sync recente de outro worker: não persistir neste flush.
    Throttled,
    /// sync_data falhou: não persistir progresso novo.
    Failed,
}

pub enum Target {
    Path {
        path: PathBuf,
        file: Arc<File>,
        last_sync: Arc<Mutex<Option<Instant>>>,
    },
    Fd {
        file: Arc<File>,
        raw_fd: i32,
        last_sync: Arc<Mutex<Option<Instant>>>,
    },
}

impl Target {
    pub fn open_path(path: &Path) -> Result<Self, CoreError> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| CoreError::io(format!("pasta: {e}")))?;
        }
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .open(path)
            .map_err(|e| CoreError::io(format!("arquivo: {e}")))?;
        Ok(Target::Path {
            path: path.to_path_buf(),
            file: Arc::new(file),
            last_sync: Arc::new(Mutex::new(None)),
        })
    }

    /// Duplica um fd destacado pelo Kotlin (`detachFd()`) SEM fechar o
    /// original: a posse do fd original continua sendo do Kotlin, que o fecha
    /// sempre após a chamada (sucesso ou erro). Assim não há duplo close.
    pub fn take_fd(fd: i32) -> Result<Self, CoreError> {
        if fd < 0 {
            return Err(CoreError::invalid("fd inválido"));
        }
        let dup = unsafe { libc::dup(fd) };
        if dup < 0 {
            return Err(CoreError::io(format!("dup(fd): {}", io::Error::last_os_error())));
        }
        let file = unsafe { File::from_raw_fd(dup) };
        Ok(Target::Fd {
            file: Arc::new(file),
            raw_fd: dup,
            last_sync: Arc::new(Mutex::new(None)),
        })
    }

    pub fn file(&self) -> &Arc<File> {
        match self {
            Target::Path { file, .. } => file,
            Target::Fd { file, .. } => file,
        }
    }

    fn last_sync(&self) -> &Arc<Mutex<Option<Instant>>> {
        match self {
            Target::Path { last_sync, .. } => last_sync,
            Target::Fd { last_sync, .. } => last_sync,
        }
    }

    pub fn write_at(&self, buf: &[u8], offset: u64) -> Result<(), CoreError> {
        let file =
        self.file();
        write_all_at_with(|b, o| file
            .write_at(b, o),buf, offset
)
            .map_err(|e| CoreError::io(format!("escrita: {e}")))
    }

    pub fn read_at(&self, buf: &mut [u8], offset: u64) -> Result<usize, CoreError> {
        self.file()
            .read_at(buf, offset)
            .map_err(|e| CoreError::io(format!("leitura: {e}")))
    }

    pub fn set_len(&self, len: u64) -> Result<(), CoreError> {
        self.file()
            .set_len(len)
            .map_err(|e| CoreError::io(format!("truncar: {e}")))
    }

    /// Destino por caminho ficou obsoleto? Arquivo apagado ou substituído
    /// (outro inode no mesmo caminho) enquanto o `Target` estava cacheado:
    /// escrever nele iria para o inode removido — invisível no caminho — e
    /// o `len()` aprovaria done velho que não está no arquivo visível.
    /// Quem chama deve reabrir o caminho e atualizar os caches. Destino
    /// por fd (SAF) não tem caminho para conferir: nunca obsoleto aqui, a
    /// validação dele é só por tamanho.
    pub fn is_stale_path(&self) -> bool {
        match self {
            Target::Path { path, file, .. } => {
                let Ok(on_disk) = std::fs::metadata(path) else {
                    return true;
                };
                let Ok(open) = file.metadata() else {
                    return true;
                };
                on_disk.dev() != open.dev() || on_disk.ino() != open.ino()
            }
            Target::Fd { .. } => false,
        }
    }

    /// fdatasync forçado: os bytes escritos até aqui vão para o disco
    /// antes de qualquer progresso ser persistido no DB (A5). Retorna se
    /// sincronizou de verdade — sync que falhou NÃO autoriza persistir
    /// progresso novo (direção segura: o DB continua afirmando só o que já
    /// estava durável; a validação na retomada é a rede de segurança).
    pub fn sync(&self) -> bool {
        let mut last = self
            .last_sync()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let ok = self.file().sync_data().is_ok();
        *last = Some(Instant::now());
        ok
    }

    /// fdatasync com teto de frequência por arquivo. Só `Synced` autoriza
    /// persistir o snapshot capturado ANTES da chamada: `Throttled` (outro
    /// worker sincronizou há menos de `min_interval` — o snapshot atual
    /// pode ter bytes posteriores àquele sync) e `Failed` não autorizam.
    /// Como o fdatasync cobre o arquivo inteiro, um sync serve para todos
    /// os segmentos — o custo fica limitado a 1 sync por intervalo por
    /// download, não importa o número de conexões.
    pub fn sync_throttled(&self, min_interval: Duration) -> SyncOutcome {
        let mut last = self
            .last_sync()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(at) = *last {
            if at.elapsed() < min_interval {
                return SyncOutcome::Throttled;
            }
        }
        let ok = self.file().sync_data().is_ok();
        // Marca mesmo na falha: provider que recusa sync não é martelado
        // a cada flush; o próximo intervalo tenta de novo.
        *last = Some(Instant::now());
        if ok {
            SyncOutcome::Synced
        } else {
            SyncOutcome::Failed
        }
    }

    pub fn len(&self) -> i64 {
        self.file().metadata().map(|m| m.len() as i64).unwrap_or(0)
    }

    /// Espaço livre no volume do destino (-1 se não foi possível medir).
    pub fn free_space(&self) -> i64 {
        match self {
            Target::Path { path, .. } => {
                let dir = path
                    .parent()
                    .map(|p| p.to_path_buf())
                    .unwrap_or_else(|| PathBuf::from("."));
                free_space_for_path(&dir)
            }
            Target::Fd { raw_fd, .. } => free_space_for_fd(*raw_fd),
        }
    }
}

/// Escreve o buffer inteiro a partir de `offset`, repetindo a escrita
/// posicional até completar. `write_at` pode escrever menos que o buffer
/// (disco cheio, quota SAF, interrupção): ignorar o retorno criava buraco
/// de zeros silencioso num arquivo dado como concluído. `Ok(0)` com buffer
/// restante é erro (`WriteZero`), nunca loop infinito; `Interrupted` repete.
pub(crate) fn write_all_at_with<F>(mut write_at: F, buf: &[u8], offset: u64) -> io::Result<()>
where
    F: FnMut(&[u8], u64) -> io::Result<usize>,
{
    let mut written = 0usize;
    while written < buf.len() {
        // checked_add: offset perto de u64::MAX nunca pode wrappar para o
        // início do arquivo e sobrescrever bytes já baixados.
        let pos = offset.checked_add(written as u64).ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                "offset de escrita além do endereçável",
            )
        })?;
        match write_at(&buf[written..], pos) {
            Ok(0) => {
                return Err(io::Error::new(
                    io::ErrorKind::WriteZero,
                    "escrita posicional não avançou",
                ));
            }
            Ok(n) if n <= buf.len() - written => written += n,
            Ok(_) => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    "escrita posicional relatou mais bytes que o buffer",
                ));
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

pub fn free_space_for_path(path: &Path) -> i64 {
    let cstr = match std::ffi::CString::new(path.as_os_str().to_string_lossy().as_bytes()) {
        Ok(c) => c,
        Err(_) => return -1,
    };
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    let rc = unsafe { libc::statvfs(cstr.as_ptr(), &mut st) };
    if rc != 0 {
        return -1;
    }
    (st.f_bavail as i64).saturating_mul(st.f_frsize as i64)
}

pub fn free_space_for_fd(fd: i32) -> i64 {
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    let rc = unsafe { libc::fstatvfs(fd, &mut st) };
    if rc != 0 {
        return -1;
    }
    (st.f_bavail as i64).saturating_mul(st.f_frsize as i64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn write_all_at_completes_partial_writes() {
        // Writer falso que só aceita 3 bytes por chamada (escrita parcial):
        // o loop tem que insistir nos offsets certos até completar o buffer.
        let mut sink = vec![0u8; 16];
        let mut calls = 0usize;
        write_all_at_with(
            |buf, offset| {
                calls += 1;
                let n = buf.len().min(3);
                sink[offset as usize..offset as usize + n].copy_from_slice(&buf[..n]);
                Ok(n)
            },
            b"0123456789",
            4,
        )
        .unwrap();
        assert_eq!(&sink[4..14], b"0123456789");
        assert_eq!(calls, 4);
    }

    #[test]
    fn write_all_at_zero_progress_is_error_not_infinite_loop() {
        let err = write_all_at_with(|_, _| Ok(0), b"abc", 0).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::WriteZero);
    }

    #[test]
    fn write_all_at_retries_interrupted_and_propagates_errors() {
        let mut calls = 0usize;
        write_all_at_with(
            |buf, _| {
                calls += 1;
                if calls == 1 {
                    Err(io::Error::new(io::ErrorKind::Interrupted, "sinal"))
                } else {
                    Ok(buf.len())
                }
            },
            b"abc",
            0,
        )
        .unwrap();
        assert_eq!(calls, 2);

        let err = write_all_at_with(
            |_, _| Err(io::Error::new(io::ErrorKind::StorageFull, "disco cheio")),
            b"abc",
            0,
        )
        .unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::StorageFull);
    }

    #[test]
    fn write_all_at_offset_overflow_is_error_not_wrap() {
        // Writer aceita 1 byte; o próximo offset estouraria u64::MAX e tem
        // que virar erro, nunca escrita wrapada no início do arquivo.
        let mut calls = 0usize;
        let result = write_all_at_with(
            |buf, _offset| {
                calls += 1;
                Ok(buf.len().min(1))
            },
            b"ab",
            u64::MAX,
        );
        assert!(result.is_err());
        assert_eq!(calls, 1);
    }
}
