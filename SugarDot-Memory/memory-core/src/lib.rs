mod archive;
mod context;
mod contracts;
mod surface;

pub use archive::*;
pub use context::*;
pub use contracts::*;
pub use surface::*;

use sha2::{Digest, Sha256};

pub const API_VERSION: u32 = 1;
pub const EXPORT_VERSION: u32 = 1;
pub const DEFAULT_SCOPE: &str = "default";
pub const MAX_CONTENT_BYTES: usize = 1_048_576;

pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, Clone, thiserror::Error)]
#[error("{message}")]
pub struct Error {
    pub code: &'static str,
    pub message: String,
    pub retryable: bool,
}

impl Error {
    pub fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
            retryable: false,
        }
    }

    pub fn invalid(message: impl Into<String>) -> Self {
        Self::new("invalid_request", message)
    }

    pub fn conflict(message: impl Into<String>) -> Self {
        Self::new("conflict", message)
    }

    pub fn missing(message: impl Into<String>) -> Self {
        Self::new("not_found", message)
    }
}

pub fn new_id() -> String {
    uuid::Uuid::new_v4().to_string()
}

pub fn sha256(input: impl AsRef<[u8]>) -> String {
    format!("{:x}", Sha256::digest(input.as_ref()))
}

pub fn validate_id(id: &str) -> Result<()> {
    if id.is_empty()
        || id.len() > 128
        || !id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"-_.:".contains(&byte))
    {
        return Err(Error::invalid(
            "ID must be 1–128 ASCII letters, digits, or -_.:",
        ));
    }
    Ok(())
}

pub fn validate_content(content: &str) -> Result<()> {
    if content.trim().is_empty() || content.len() > MAX_CONTENT_BYTES {
        return Err(Error::invalid(
            "content is blank or exceeds the message size limit",
        ));
    }
    Ok(())
}
