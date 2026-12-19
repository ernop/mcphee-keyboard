use harper_jni::{lint_text, list_rule_names};
use std::io::{self, BufRead};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(|s| s.as_str()) == Some("--rules") {
        for r in list_rule_names() {
            println!("{r}");
        }
        return;
    }
    let profile = args.get(1).map(|s| s.as_str()).unwrap_or("standard");
    let stdin = io::stdin();
    for line in stdin.lock().lines().flatten() {
        let issues = lint_text(&line, profile).unwrap_or_default();
        println!("{}", serde_json::to_string(&issues).unwrap_or_else(|_| "[]".to_string()));
    }
}
