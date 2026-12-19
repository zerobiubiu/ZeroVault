//! 输出 F01–F09 的 KDF 指纹与派生键（Base64），供与旧 TS 引擎做逐字节差分校验。

use serde_json::{json, Map, Value};
use std::fs;
use std::path::{Path, PathBuf};
use vault_core::util::to_base64;
use vault_core::{load_vault, VaultCredentials};

fn main() {
    let root = std::env::args()
        .nth(1)
        .map(PathBuf::from)
        .unwrap_or_else(|| Path::new("rust/vault-core/tests/fixtures/kdbx").to_path_buf());
    let manifest_text = fs::read_to_string(root.join("manifest.json")).expect("manifest readable");
    let manifest: Value = serde_json::from_str(&manifest_text).expect("manifest JSON");
    let mut out = Map::new();
    for fixture in manifest["fixtures"].as_array().expect("fixtures array") {
        let id = fixture["id"].as_str().unwrap_or("");
        if id.len() != 3 || !id.starts_with("F0") || fixture["kdbx"]["path"].is_null() {
            continue;
        }
        let kdbx_path = fixture["kdbx"]["path"].as_str().expect("kdbx path");
        let bytes = fs::read(root.join(kdbx_path)).expect("kdbx readable");
        let creds_json = &fixture["credentials"];
        let password = creds_json
            .get("password")
            .and_then(Value::as_str)
            .map(str::to_string);
        let key_file = creds_json
            .get("keyFile")
            .and_then(Value::as_str)
            .map(|rel| fs::read(root.join(rel)).expect("keyfile readable"));
        let creds = VaultCredentials::new(password, key_file);
        let vault = load_vault(&bytes, &creds).unwrap_or_else(|e| panic!("{id}: {e}"));
        let cache = vault
            .export_biometric_kdf_cache()
            .expect("cache ok")
            .expect("cache present");
        out.insert(
            id.to_string(),
            json!({
                "fingerprint": cache.kdf_fingerprint,
                "keyB64": to_base64(&cache.key),
            }),
        );
    }
    println!(
        "{}",
        serde_json::to_string_pretty(&Value::Object(out)).unwrap()
    );
}
