//! Converte le liste filtri nel formato WebKit usando adblock-rust, il motore di Brave.
use adblock::lists::{FilterSet, ParseOptions};
use serde_json::Value;
use std::{env, fs, path::Path};

/// WebKit limita il numero di regole per lista: si divide in blocchi.
const CHUNK: usize = 40_000;

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    let (out_dir, inputs) = args.split_first().expect("uso: <cartella-uscita> <lista.txt>...");

    let mut set = FilterSet::new(true); // la conversione richiede la modalita' debug
    for path in inputs {
        let text = fs::read_to_string(path).unwrap_or_else(|e| panic!("{path}: {e}"));
        set.add_filter_list(text, ParseOptions::default());
    }
    let (rules, _) = set.into_content_blocking().expect("conversione fallita");

    let mut blocking = Vec::new();
    let mut exceptions = Vec::new();
    for rule in rules {
        let mut v: Value = serde_json::to_value(&rule).expect("serializzazione");
        include_subdomains(&mut v);
        // WebKit rifiuta l'intera lista se un filtro contiene caratteri non ASCII
        if !v.to_string().is_ascii() {
            continue;
        }
        if v["action"]["type"] == "ignore-previous-rules" {
            exceptions.push(v);
        } else {
            blocking.push(v);
        }
    }
    assert!(!blocking.is_empty(), "nessuna regola generata");

    fs::create_dir_all(out_dir).unwrap();
    // Le eccezioni valgono solo dentro la propria lista: vanno ripetute in ogni blocco.
    for (i, chunk) in blocking.chunks(CHUNK).enumerate() {
        let all: Vec<&Value> = chunk.iter().chain(exceptions.iter()).collect();
        let file = Path::new(out_dir).join(format!("rules-{i}.json"));
        fs::write(&file, serde_json::to_string(&all).unwrap()).unwrap();
        println!("{}: {} regole", file.display(), all.len());
    }
}

/// In WebKit "example.com" non copre i sottodomini, "*example.com" si'.
fn include_subdomains(rule: &mut Value) {
    for key in ["if-domain", "unless-domain"] {
        if let Some(list) = rule["trigger"].get_mut(key).and_then(Value::as_array_mut) {
            for d in list {
                if let Some(s) = d.as_str() {
                    if !s.starts_with('*') {
                        *d = Value::String(format!("*{s}"));
                    }
                }
            }
        }
    }
}
