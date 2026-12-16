//! Standalone ARM64 daemon executed natively inside Termux (Phase 0 skeleton).

use std::env;

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.iter().any(|a| a == "--version" || a == "-V") {
        println!("valcode-agent {}", env!("CARGO_PKG_VERSION"));
        return;
    }

    if args.iter().any(|a| a == "--probe") {
        println!(
            "{{\"agent\":\"valcode-agent\",\"version\":\"{}\",\"proto\":1}}",
            env!("CARGO_PKG_VERSION")
        );
        return;
    }

    eprintln!("valcode-agent {} (Phase 0 binary; full RPC daemon lands in Phase 2)", env!("CARGO_PKG_VERSION"));
}
