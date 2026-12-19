//! 将 F01–F09 语料用 Rust 核心重新加载并写回指定目录，供旧 TS 引擎做互操作语义验证。

use serde_json::Value;
use std::fs;
use std::path::PathBuf;
use vault_core::{load_vault, VaultCredentials};

fn main() {
    let mut args = std::env::args().skip(1);
    let root = PathBuf::from(
        args.next()
            .expect("usage: interop_writer <fixtureRoot> <outDir>"),
    );
    let out_dir = PathBuf::from(args.next().expect("outDir required"));
    fs::create_dir_all(&out_dir).expect("create out dir");
    let manifest: Value =
        serde_json::from_str(&fs::read_to_string(root.join("manifest.json")).unwrap()).unwrap();
    for fixture in manifest["fixtures"].as_array().unwrap() {
        let id = fixture["id"].as_str().unwrap_or("");
        if id.len() != 3 || !id.starts_with("F0") || fixture["kdbx"]["path"].is_null() {
            continue;
        }
        let bytes = fs::read(root.join(fixture["kdbx"]["path"].as_str().unwrap())).unwrap();
        let creds_json = &fixture["credentials"];
        let password = creds_json
            .get("password")
            .and_then(Value::as_str)
            .map(str::to_string);
        let key_file = creds_json
            .get("keyFile")
            .and_then(Value::as_str)
            .map(|rel| fs::read(root.join(rel)).unwrap());
        let creds = VaultCredentials::new(password, key_file);
        let mut vault = load_vault(&bytes, &creds).unwrap_or_else(|e| panic!("{id}: {e}"));
        let written = vault
            .serialize()
            .unwrap_or_else(|e| panic!("{id} serialize: {e}"));
        fs::write(out_dir.join(format!("{id}.kdbx")), written).unwrap();
        println!("wrote {id}.kdbx");
    }
}
