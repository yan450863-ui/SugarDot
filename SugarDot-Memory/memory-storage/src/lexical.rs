use memory_core::sha256;
use std::collections::BTreeSet;

pub(crate) fn scope_term(scope: &str) -> String {
    format!("s{}", sha256(scope))
}

pub(crate) fn index_text(text: &str) -> String {
    tokens(text, false)
        .into_iter()
        .collect::<Vec<_>>()
        .join(" ")
}

pub(crate) fn match_text(scope: &str, input: &str) -> Option<String> {
    let terms = tokens(input, true);
    if terms.is_empty() {
        return None;
    }
    let query = terms
        .into_iter()
        .take(128)
        .map(|term| format!("\"{term}\""))
        .collect::<Vec<_>>()
        .join(" OR ");
    Some(format!(
        "scope_key : {} AND terms : ({query})",
        scope_term(scope)
    ))
}

fn han(character: char) -> bool {
    matches!(character as u32, 0x3400..=0x4dbf | 0x4e00..=0x9fff | 0xf900..=0xfaff | 0x20000..=0x323af)
}

fn tokens(text: &str, query: bool) -> BTreeSet<String> {
    let mut terms = BTreeSet::new();
    let mut word = String::new();
    let mut ideographs = Vec::new();
    for character in text.chars().chain(std::iter::once(' ')) {
        if han(character) {
            flush_word(&mut terms, &mut word);
            ideographs.push(character);
        } else {
            if !ideographs.is_empty() {
                let min_len = if query { ideographs.len().min(2) } else { 1 };
                for size in min_len..=3.min(ideographs.len()) {
                    for gram in ideographs.windows(size) {
                        let encoded: String = gram
                            .iter()
                            .map(|character| format!("{:06x}", *character as u32))
                            .collect();
                        terms.insert(format!("h{encoded}"));
                    }
                }
                ideographs.clear();
            }
            if character.is_alphanumeric() {
                if word.chars().count() < 80 {
                    word.extend(character.to_lowercase());
                }
            } else {
                flush_word(&mut terms, &mut word);
            }
        }
    }
    terms
}

fn flush_word(terms: &mut BTreeSet<String>, word: &mut String) {
    if !word.is_empty() {
        let encoded: String = word
            .chars()
            .map(|character| format!("{:06x}", character as u32))
            .collect();
        terms.insert(format!("w{encoded}"));
        word.clear();
    }
}
