use vault_core::{create_vault, KdbxVersion, VaultCreateOptions, VaultCredentials};

#[test]
fn credentials_match_rejects_wrong_password_and_reload_keeps_name() {
    let creds = VaultCredentials::password("correct horse");
    let options = VaultCreateOptions {
        version: Some(KdbxVersion::V3_1),
        aes_rounds: Some(1_000),
        ..VaultCreateOptions::default()
    };
    let mut vault = create_vault(&creds, &options).expect("create");
    assert!(vault.credentials_match(&creds).expect("match"));
    assert!(!vault
        .credentials_match(&VaultCredentials::password("nope"))
        .expect("mismatch"));
    let bytes = vault.serialize().expect("serialize");
    vault.reload_from_bytes(&bytes).expect("reload");
    assert_eq!(vault.name(), "ZeroVault 密码库");
    assert!(vault.credentials_match(&creds).expect("match after reload"));
}
