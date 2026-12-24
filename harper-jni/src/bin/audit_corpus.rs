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
    // One answer per line, as the keyboard gets it: {"Ok": issues} or {"Err": where the check panicked}.
    for line in stdin.lock().lines() {
        let answer = lint_text(&line.expect("a line of input"), profile);
        println!("{}", serde_json::to_string(&answer).expect("an answer as JSON"));
    }
}
