//! Destino do arquivo: caminho comum ou descritor (fd) do MediaStore/SAF.
//! Escritas posicionais (`write_at`) permitem muitos segmentos no mesmo arquivo
//! e arquivos > 4 GB sem carregar nada na memória.

use std::fs::{File, OpenOptions};
use std::io;
use std::os::unix::fs::FileExt;
use std::os::unix::io::FromRawFd;
use std::path::{Path, PathBuf};
use std::sync::Arc;

pub enum Target {
    Path { path: PathBuf, file: Arc<File> },
    Fd { file: Arc<File>, raw_fd: i32 },
}

impl Target {
    pub fn open_path(path: &Path) -> Result<Self, String> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| format!("pasta: {e}"))?;
        }
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .open(path)
            .map_err(|e| format!("arquivo: {e}"))?;
        Ok(Target::Path {
            path: path.to_path_buf(),
            file: Arc::new(file),
        })
    }

    /// Duplica um fd destacado pelo Kotlin (`detachFd()`) SEM fechar o
    /// original: a posse do fd original continua sendo do Kotlin, que o fecha
    /// sempre após a chamada (sucesso ou erro). Assim não há duplo close.
    pub fn take_fd(fd: i32) -> Result<Self, String> {
        if fd < 0 {
            return Err("fd inválido".to_string());
        }
        let dup = unsafe { libc::dup(fd) };
        if dup < 0 {
            return Err(format!("dup(fd): {}", io::Error::last_os_error()));
        }
        let file = unsafe { File::from_raw_fd(dup) };
        Ok(Target::Fd {
            file: Arc::new(file),
            raw_fd: dup,
        })
    }

    pub fn file(&self) -> &Arc<File> {
        match self {
            Target::Path { file, .. } => file,
            Target::Fd { file, .. } => file,
        }
    }

    pub fn write_at(&self, buf: &[u8], offset: u64) -> Result<(), String> {
        self.file()
            .write_at(buf, offset)
            .map(|_| ())
            .map_err(|e| format!("escrita: {e}"))
    }

    pub fn read_at(&self, buf: &mut [u8], offset: u64) -> Result<usize, String> {
        self.file()
            .read_at(buf, offset)
            .map_err(|e| format!("leitura: {e}"))
    }

    pub fn set_len(&self, len: u64) -> Result<(), String> {
        self.file()
            .set_len(len)
            .map_err(|e| format!("truncar: {e}"))
    }

    pub fn sync(&self) {
        let _ = self.file().sync_data();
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
