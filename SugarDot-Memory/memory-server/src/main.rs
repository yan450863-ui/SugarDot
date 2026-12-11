use memory_core::{Error, Result};
use memory_server::{App, Settings, local_token};
use memory_storage::SqliteStore;
use std::{
    fs::{self, OpenOptions},
    io::Write,
    net::{Ipv4Addr, SocketAddrV4},
    path::PathBuf,
    sync::Arc,
};

#[tokio::main]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("{}: {}", error.code, error.message);
        std::process::exit(1);
    }
}

async fn run() -> Result<()> {
    let mut args = std::env::args_os().skip(1);
    let mut port = 8765;
    let mut data = None;
    let mut token_file = None;
    let mut config_file = None;
    let mut open = false;
    let mut app_child = false;
    while let Some(flag) = args.next() {
        match flag.to_str() {
            Some("--port") => {
                port = args
                    .next()
                    .and_then(|text| text.to_str().and_then(|text| text.parse::<u16>().ok()))
                    .ok_or_else(|| Error::invalid("provide a valid port number"))?;
            }
            Some("--data-dir") => data = Some(next_path(&mut args)?),
            Some("--token-file") => token_file = Some(next_path(&mut args)?),
            Some("--config") => config_file = Some(next_path(&mut args)?),
            Some("--open") => open = true,
            Some("--app-child") => app_child = true,
            Some("--help" | "-h") => {
                println!(
                    "sugardot-memory [--port 8765] [--data-dir PATH] [--token-file PATH] [--config PATH] [--open]"
                );
                return Ok(());
            }
            _ => return Err(Error::invalid("unknown argument, use --help")),
        }
    }
    let data = data.unwrap_or_else(|| {
        std::env::var_os("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("."))
            .join("SugarDot Memory")
    });
    fs::create_dir_all(&data)
        .map_err(|_| Error::new("data_path", "could not create the data directory"))?;
    let data = data
        .canonicalize()
        .map_err(|_| Error::new("data_path", "could not resolve the data directory"))?;
    let lock = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(data.join(".server.lock"))
        .map_err(|_| Error::new("data_path", "could not open the local server lock"))?;
    lock.try_lock().map_err(|_| {
        Error::conflict("another SugarDot Memory process is using this data directory")
    })?;
    let config: Option<Settings> = config_file
        .map(|file| {
            let content = fs::read(file)
                .map_err(|_| Error::invalid("could not read the server configuration"))?;
            serde_json::from_slice(&content)
                .map_err(|_| Error::invalid("server configuration is not valid JSON"))
        })
        .transpose()?;
    let config = if app_child { Some(Settings::default()) } else { config };
    if app_child {
        std::thread::spawn(|| {
            let _ = std::io::copy(&mut std::io::stdin().lock(), &mut std::io::sink());
            std::process::exit(0);
        });
    }
    let database = data.join("memory.sqlite3");
    let store = Arc::new(SqliteStore::open(&database)?);
    let listener = tokio::net::TcpListener::bind(SocketAddrV4::new(Ipv4Addr::LOCALHOST, port))
        .await
        .map_err(|_| Error::new("listen_failed", "could not listen on the local port"))?;
    let port = listener
        .local_addr()
        .map_err(|_| Error::new("listen_failed", "could not read the local address"))?
        .port();
    let token = local_token();
    let app = App::new(store, database, port, token.clone(), config)?;
    if let Some(path) = token_file {
        let mut file = OpenOptions::new()
            .create_new(true)
            .write(true)
            .open(path)
            .map_err(|_| {
                Error::invalid(
                    "token file must be in a writable private directory and must not already exist",
                )
            })?;
        file.write_all(token.as_bytes())
            .map_err(|_| Error::new("data_path", "could not write the local session token"))?;
    }
    let worker = (!app_child).then(|| app.start_worker());
    let url = format!("http://127.0.0.1:{port}/");
    println!("SugarDot Memory {url}");
    if open {
        #[cfg(windows)]
        let _ = std::process::Command::new("rundll32.exe")
            .args(["url.dll,FileProtocolHandler", &url])
            .spawn();
    }
    let router = if app_child { app.embedded_router() } else { app.router() };
    let result = axum::serve(listener, router)
        .await
        .map_err(|_| Error::new("listen_failed", "the local server stopped"));
    if let Some(worker) = worker {
        worker.abort();
    }
    drop(lock);
    result
}

fn next_path(args: &mut impl Iterator<Item = std::ffi::OsString>) -> Result<PathBuf> {
    args.next()
        .map(PathBuf::from)
        .ok_or_else(|| Error::invalid("a path argument is missing"))
}
