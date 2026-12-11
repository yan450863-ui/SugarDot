use memory_core::{Error, Result, sha256, validate_id};
use memory_storage::RulesSnapshot;
use serde::Deserialize;
use std::{fs, path::Path};

const BUNDLED: [(&str, &str); 6] = [
    ("compaction.md", include_str!("../../rules/compaction.md")),
    ("extraction.md", include_str!("../../rules/extraction.md")),
    (
        "consolidation.md",
        include_str!("../../rules/consolidation.md"),
    ),
    ("association.md", include_str!("../../rules/association.md")),
    (
        "reality_classification.md",
        include_str!("../../rules/reality_classification.md"),
    ),
    ("surface.md", include_str!("../../rules/surface.md")),
];
const SCHEMA_FILE: &str = "schemas/compaction.v1.json";
const SCHEMA: &str = include_str!("../../rules/schemas/compaction.v1.json");
const VERSION_FILE: &str = "version.json";
const VERSION: &str = include_str!("../../rules/version.json");

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RuleVersion {
    id: String,
    version: String,
}

pub fn load_rules(dir: Option<&Path>) -> Result<RulesSnapshot> {
    let read = |name: &str, fallback: &str| -> Result<String> {
        match dir {
            None => Ok(fallback.to_owned()),
            Some(dir) => {
                let text = fs::read_to_string(dir.join(name))
                    .map_err(|_| Error::invalid(format!("could not read rule file {name}")))?;
                if text.trim().is_empty() || text.len() > 200_000 {
                    return Err(Error::invalid(format!("invalid rule size for {name}")));
                }
                Ok(text)
            }
        }
    };
    let version: RuleVersion = serde_json::from_str(&read(VERSION_FILE, VERSION)?)
        .map_err(|_| Error::invalid("invalid rule manifest"))?;
    validate_id(&version.id)?;
    validate_id(&version.version)?;
    let version = format!("{}:{}", version.id, version.version);
    let schema = read(SCHEMA_FILE, SCHEMA)?;
    let value: serde_json::Value =
        serde_json::from_str(&schema).map_err(|_| Error::invalid("invalid archive JSON schema"))?;
    jsonschema::validator_for(&value)
        .map_err(|_| Error::invalid("could not validate archive schema"))?;
    let prompts: Vec<_> = BUNDLED
        .iter()
        .map(|(name, text)| read(name, text))
        .collect::<Result<_>>()?;
    let prompt = prompts[..5].join("\n");
    let hash = sha256(format!("{version}\n{}\n{schema}", prompts.join("\n")));
    Ok(RulesSnapshot {
        version,
        hash,
        prompt,
        schema,
    })
}
