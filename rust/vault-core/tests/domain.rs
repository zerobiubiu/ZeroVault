//! 领域模块测试：TOTP、导入器、生成器、PSL、WebDAV 安全边界与同步冲突状态机。

use std::collections::{BTreeMap, HashSet};
use vault_core::{
    build_base_entry_index, build_conflict_entry_diff, can_disable_charset, compute_totp,
    decode_base32, decode_base64_flexible, decode_hex_flexible, encode_base32,
    evaluate_passphrase_strength, evaluate_password_strength, extract_registrable_domain,
    extract_totp_from_fields, format_totp_uri, generate_passphrase, generate_password,
    generate_pin, is_strong_etag, match_entry_score, match_single_url_score, normalize_webdav_url,
    parse_csv_rows, parse_entry_url, parse_external_import, parse_google_migration_uri,
    parse_otp_auth_uri, parse_propfind_multistatus, parse_totp_input, parse_webdav_url,
    passphrase_wordlist, pull_webdav_vault, push_webdav_vault, resolve_webdav_conflict,
    ConflictDiffContext, ConflictResolution, EtagProbe, ImportFormatHint, ImportSourceFormat,
    ParseTotpInputOptions, PassphraseGeneratorOptions, PasswordGeneratorOptions, PullOutcome,
    PullParams, PushOutcome, PushParams, PutPrecondition, RemoteDownload, RemotePutResult,
    ResolveConflictParams, StorageErrorCode, SyncState, TotpAlgorithm, TotpConfig, TotpEncoder,
    VaultEntrySummary, VaultSyncMeta, WebDavTransport,
};

fn totp_config(secret: &[u8], algorithm: TotpAlgorithm, digits: u8, period: u32) -> TotpConfig {
    TotpConfig {
        secret: zeroize::Zeroizing::new(secret.to_vec()),
        algorithm,
        digits,
        period,
        encoder: TotpEncoder::Default,
        issuer: None,
        account: None,
    }
}

#[test]
fn totp_rfc6238_vectors_and_parsers() {
    let sha1_secret = b"12345678901234567890";
    let r1 = compute_totp(
        &totp_config(sha1_secret, TotpAlgorithm::Sha1, 8, 30),
        59_000,
    )
    .unwrap();
    assert_eq!(r1.code, "94287082");
    assert_eq!(r1.remaining_seconds, 1);
    let r2 = compute_totp(
        &totp_config(sha1_secret, TotpAlgorithm::Sha1, 8, 30),
        1_111_111_109_000,
    )
    .unwrap();
    assert_eq!(r2.code, "07081804");
    let sha256_secret = b"12345678901234567890123456789012";
    let r3 = compute_totp(
        &totp_config(sha256_secret, TotpAlgorithm::Sha256, 8, 30),
        59_000,
    )
    .unwrap();
    assert_eq!(r3.code, "46119246");
    let sha512_secret = b"1234567890123456789012345678901234567890123456789012345678901234";
    let r4 = compute_totp(
        &totp_config(sha512_secret, TotpAlgorithm::Sha512, 8, 30),
        59_000,
    )
    .unwrap();
    assert_eq!(r4.code, "90693936");

    let uri = "otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&digits=6&period=30";
    let parsed = parse_otp_auth_uri(uri).unwrap();
    assert_eq!(parsed.issuer.as_deref(), Some("GitHub"));
    assert_eq!(parsed.account.as_deref(), Some("alice@example.com"));
    assert_eq!(encode_base32(&parsed.secret), "JBSWY3DPEHPK3PXP");

    let time_otp = extract_totp_from_fields(|k| match k {
        "TimeOtp-Secret-Base32" => Some("JBSWY3DPEHPK3PXP".to_string()),
        "TimeOtp-Period" => Some("60".to_string()),
        "TimeOtp-Length" => Some("8".to_string()),
        "TimeOtp-Algorithm" => Some("HMAC-SHA-256".to_string()),
        _ => None,
    })
    .unwrap();
    assert_eq!(time_otp.period, 60);
    assert_eq!(time_otp.digits, 8);
    assert_eq!(time_otp.algorithm, TotpAlgorithm::Sha256);

    let legacy = extract_totp_from_fields(|k| match k {
        "TOTP Seed" => Some("JBSWY3DPEHPK3PXP".to_string()),
        "TOTP Settings" => Some("30;6".to_string()),
        _ => None,
    })
    .unwrap();
    assert_eq!(legacy.period, 30);
    assert_eq!(legacy.digits, 6);
    assert_eq!(decode_base32("JBSWY3DPEHPK3PXP").unwrap().len(), 10);

    let steam_uri = "otpauth://totp/Steam:alice?secret=JBSWY3DPEHPK3PXP&encoder=steam";
    let steam = parse_otp_auth_uri(steam_uri).unwrap();
    assert_eq!(steam.encoder, TotpEncoder::Steam);
    assert_eq!(steam.digits, 5);
    let steam_code = compute_totp(&steam, 59_000).unwrap().code;
    assert_eq!(steam_code.len(), 5);
    assert!(steam_code
        .chars()
        .all(|c| "23456789BCDFGHJKMNPQRTVWXY".contains(c)));

    let b64_cfg = extract_totp_from_fields(|k| match k {
        "TimeOtp-Secret-Base64" => Some("MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=".to_string()),
        "TimeOtp-Period" => Some("30".to_string()),
        "TimeOtp-Length" => Some("8".to_string()),
        _ => None,
    })
    .unwrap();
    assert_eq!(compute_totp(&b64_cfg, 59_000).unwrap().code, "94287082");

    let utf8_cfg = extract_totp_from_fields(|k| match k {
        "TimeOtp-Secret-UTF8" => Some("12345678901234567890".to_string()),
        "TimeOtp-Length" => Some("8".to_string()),
        _ => None,
    })
    .unwrap();
    assert_eq!(compute_totp(&utf8_cfg, 59_000).unwrap().code, "94287082");

    let b32 = parse_totp_input(
        "jbsw y3dp ehpk 3pxp jbsw y3dp ehpk 3pxp",
        &ParseTotpInputOptions::default(),
    )
    .unwrap();
    assert_eq!(b32[0].source_format.as_str(), "base32");
    assert_eq!(b32[0].config.secret.len(), 20);
    let short = parse_totp_input("JBSWY3DP", &ParseTotpInputOptions::default()).unwrap();
    assert_eq!(short[0].config.secret.len(), 5);

    let hex32 = parse_totp_input(
        "31323334-35363738-39303132-33343536",
        &ParseTotpInputOptions::default(),
    )
    .unwrap();
    assert_eq!(hex32[0].source_format.as_str(), "hex");
    assert_eq!(hex32[0].config.secret.len(), 16);
    let hex40 = parse_totp_input(
        "3132333435363738393031323334353637383930",
        &ParseTotpInputOptions {
            digits: Some(8),
            ..Default::default()
        },
    )
    .unwrap();
    assert_eq!(
        compute_totp(&hex40[0].config, 59_000).unwrap().code,
        "94287082"
    );
    assert_eq!(decode_hex_flexible("0xdeadbeef").unwrap().len(), 4);

    let b64 = parse_totp_input(
        "MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=",
        &ParseTotpInputOptions {
            digits: Some(8),
            ..Default::default()
        },
    )
    .unwrap();
    assert_eq!(b64[0].source_format.as_str(), "base64");
    assert_eq!(
        compute_totp(&b64[0].config, 59_000).unwrap().code,
        "94287082"
    );
    assert_eq!(
        decode_base64_flexible("MTIzNDU2Nzg5MDEyMzQ1Njc4OTA")
            .unwrap()
            .len(),
        20
    );
    let steam_parsed = parse_totp_input(
        "12345678901234567890",
        &ParseTotpInputOptions {
            encoding: Some(vault_core::TotpSecretEncoding::Utf8),
            encoder: Some(TotpEncoder::Steam),
            ..Default::default()
        },
    )
    .unwrap();
    assert!(steam_parsed[0].canonical_uri.contains("encoder=steam"));
    assert!(steam_parsed[0].config.encoder == TotpEncoder::Steam);
    assert!(format_totp_uri(&steam_parsed[0].config, None).contains("encoder=steam"));
    let direct_hex = extract_totp_from_fields(|k| {
        if k == "otp" {
            Some("3132333435363738393031323334353637383930".to_string())
        } else {
            None
        }
    })
    .unwrap();
    assert_eq!(direct_hex.secret.len(), 20);
}

fn proto_len_field(field_no: u8, bytes: &[u8]) -> Vec<u8> {
    let mut out = vec![(field_no << 3) | 2, bytes.len() as u8];
    out.extend_from_slice(bytes);
    out
}

fn proto_varint_field(field_no: u8, val: u8) -> Vec<u8> {
    vec![field_no << 3, val]
}

#[test]
fn google_migration_uri_multi_account_skips_hotp() {
    let mut otp1 = Vec::new();
    otp1.extend(proto_len_field(1, b"12345678901234567890"));
    otp1.extend(proto_len_field(2, b"GitHub:alice@example.com"));
    otp1.extend(proto_len_field(3, b"GitHub"));
    otp1.extend(proto_varint_field(4, 1));
    otp1.extend(proto_varint_field(5, 2));
    otp1.extend(proto_varint_field(6, 2));
    let mut otp_hotp = Vec::new();
    otp_hotp.extend(proto_len_field(1, b"12345678901234567890"));
    otp_hotp.extend(proto_len_field(2, b"LegacyHotp"));
    otp_hotp.extend(proto_varint_field(6, 1));
    let mut otp3 = Vec::new();
    otp3.extend(proto_len_field(1, b"12345678901234567890123456789012"));
    otp3.extend(proto_len_field(2, b"bob@corp.io"));
    otp3.extend(proto_len_field(3, b"Cloudflare"));
    otp3.extend(proto_varint_field(4, 2));
    otp3.extend(proto_varint_field(5, 1));
    otp3.extend(proto_varint_field(6, 2));
    let mut payload = Vec::new();
    payload.extend(proto_len_field(1, &otp1));
    payload.extend(proto_len_field(1, &otp_hotp));
    payload.extend(proto_len_field(1, &otp3));
    let b64 = vault_core::util::to_base64(&payload);
    let migration_uri = format!(
        "otpauth-migration://offline?data={}",
        b64.replace('+', "%2B")
            .replace('/', "%2F")
            .replace('=', "%3D")
    );
    let items = parse_google_migration_uri(&migration_uri);
    assert_eq!(items.len(), 2);
    assert_eq!(items[0].config.issuer.as_deref(), Some("GitHub"));
    assert_eq!(
        items[0].config.account.as_deref(),
        Some("alice@example.com")
    );
    assert_eq!(items[0].config.digits, 8);
    assert_eq!(
        compute_totp(&items[0].config, 59_000).unwrap().code,
        "94287082"
    );
    assert_eq!(items[1].config.issuer.as_deref(), Some("Cloudflare"));
    assert_eq!(items[1].config.algorithm, TotpAlgorithm::Sha256);
    assert_eq!(items[1].config.digits, 6);
    let parsed = parse_totp_input(&migration_uri, &ParseTotpInputOptions::default()).unwrap();
    assert_eq!(parsed.len(), 2);
}

#[test]
fn importers_bitwarden_csv_keepass_and_xxe() {
    let sample = serde_json::json!({
        "folders": [{"id": "f1", "name": "工作账号"}],
        "items": [
            {
                "type": 1,
                "folderId": "f1",
                "name": "GitHub Synthetic",
                "favorite": true,
                "notes": "synthetic note",
                "login": {
                    "username": "dev@example.test",
                    "password": "synthetic-password-1",
                    "totp": "otpauth://totp/GitHub:dev?secret=JBSWY3DPEHPK3PXP",
                    "uris": [{"uri": "https://github.com"}, {"uri": "androidapp://com.github.android"}]
                },
                "fields": [
                    {"name": "RecoveryPin", "value": "9988", "type": 1},
                    {"name": "Region", "value": "US", "type": 0}
                ]
            },
            {"type": 2, "name": "Wi-Fi Backup Note", "notes": "synthetic recovery codes"}
        ]
    })
    .to_string();
    let result = parse_external_import(&sample, ImportFormatHint::Auto).unwrap();
    assert_eq!(result.format, ImportSourceFormat::BitwardenJson);
    assert_eq!(result.entries.len(), 2);
    assert_eq!(result.entries[0].title, "GitHub Synthetic");
    assert_eq!(result.entries[0].group_name.as_deref(), Some("工作账号"));
    assert_eq!(
        result.entries[0].tags.as_deref(),
        Some(&["favorite".to_string()][..])
    );
    assert_eq!(
        result.entries[0].additional_urls.as_deref(),
        Some(&["androidapp://com.github.android".to_string()][..])
    );
    assert_eq!(
        result.entries[1].notes.as_deref(),
        Some("synthetic recovery codes")
    );

    let csv = "\u{feff}name,url,username,password,note\r\nExample Bank,https://bank.example.test,alice@example.test,\"p,a\"\"s\ns\",\"line1\nline2\"\r\n,,,,\r\n";
    let csv_rows = parse_csv_rows(csv);
    assert_eq!(csv_rows.len(), 3);
    let csv_result = parse_external_import(csv, ImportFormatHint::Auto).unwrap();
    assert_eq!(csv_result.format, ImportSourceFormat::ChromeCsv);
    assert_eq!(csv_result.entries.len(), 1);
    assert_eq!(csv_result.skipped_count, 1);
    assert_eq!(csv_result.entries[0].password, "p,a\"s\ns");
    assert_eq!(csv_result.entries[0].notes.as_deref(), Some("line1\nline2"));

    let xml = r#"<?xml version="1.0" encoding="utf-8"?>
      <KeePassFile><Root><Group><Name>Root</Name><Group><Name>Servers</Name>
        <Entry>
          <String><Key>Title</Key><Value>Prod SSH</Value></String>
          <String><Key>UserName</Key><Value>ops</Value></String>
          <String><Key>Password</Key><Value Protected="True">syn-pass</Value></String>
          <String><Key>URL</Key><Value>ssh://10.0.0.1</Value></String>
          <String><Key>Token</Key><Value Protected="True">tok-123</Value></String>
          <Tags>infra;prod</Tags>
        </Entry>
      </Group></Group></Root></KeePassFile>"#;
    let xml_result = parse_external_import(xml, ImportFormatHint::Auto).unwrap();
    assert_eq!(xml_result.format, ImportSourceFormat::KeepassXml);
    assert_eq!(xml_result.entries.len(), 1);
    assert_eq!(xml_result.entries[0].group_name.as_deref(), Some("Servers"));
    assert_eq!(
        xml_result.entries[0].tags.as_deref(),
        Some(&["infra".to_string(), "prod".to_string()][..])
    );
    assert_eq!(
        xml_result.entries[0].custom_fields.as_ref().unwrap()[0].key,
        "Token"
    );
    assert!(xml_result.entries[0].custom_fields.as_ref().unwrap()[0].protected);

    let xxe = r#"<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><KeePassFile><Root><Group><Name>R</Name></Group></Root></KeePassFile>"#;
    assert!(parse_external_import(xxe, ImportFormatHint::Auto).is_err());
}

#[test]
fn generator_strength_and_autolock() {
    let pwd = generate_password(&PasswordGeneratorOptions {
        length: 24,
        uppercase: true,
        lowercase: true,
        digits: true,
        symbols: true,
        exclude_ambiguous: true,
    })
    .unwrap();
    assert_eq!(pwd.chars().count(), 24);
    assert!(pwd.chars().any(|c| c.is_ascii_uppercase()));
    assert!(pwd.chars().any(|c| c.is_ascii_lowercase()));
    assert!(pwd.chars().any(|c| c.is_ascii_digit()));
    assert!(pwd.chars().any(|c| !c.is_ascii_alphanumeric()));
    assert!(!pwd.chars().any(|c| "0Oo1lI|".contains(c)));

    let phrase = generate_passphrase(&PassphraseGeneratorOptions {
        word_count: 5,
        separator: "-".to_string(),
        capitalize: true,
        include_number: true,
    })
    .unwrap();
    assert_eq!(phrase.split('-').count(), 5);
    let number = phrase
        .split('-')
        .find_map(|w| {
            w.chars()
                .rev()
                .take_while(|c| c.is_ascii_digit())
                .collect::<String>()
                .chars()
                .rev()
                .collect::<String>()
                .parse::<u32>()
                .ok()
        })
        .unwrap_or(0);
    assert!((10..=99).contains(&number), "phrase={phrase}");
    let pin = generate_pin(8).unwrap();
    assert_eq!(pin.len(), 8);
    assert!(pin.chars().all(|c| c.is_ascii_digit()));

    assert_eq!(
        evaluate_password_strength("password123").level.as_str(),
        "very-weak"
    );
    assert_eq!(
        evaluate_password_strength("12345678").level.as_str(),
        "very-weak"
    );
    let strong = evaluate_password_strength("K9#vM2$pQ8!xR5&zL7@wN4");
    assert!(matches!(strong.level.as_str(), "strong" | "very-strong"));
    assert!(strong.score >= 80);

    let words = passphrase_wordlist();
    assert_eq!(words.len(), 1296);
    assert_eq!(words.iter().collect::<HashSet<_>>().len(), 1296);
    let p_report = evaluate_passphrase_strength(&PassphraseGeneratorOptions::default());
    assert!((66..=76).contains(&p_report.entropy_bits));
    assert_eq!(
        evaluate_password_strength("P@ssw0rd!").level.as_str(),
        "very-weak"
    );
    assert_eq!(
        evaluate_password_strength("@dm1n123").level.as_str(),
        "very-weak"
    );

    let only_lower = PasswordGeneratorOptions {
        uppercase: false,
        lowercase: true,
        digits: false,
        symbols: false,
        ..Default::default()
    };
    assert!(!can_disable_charset(&only_lower, "lowercase"));
    assert!(can_disable_charset(&only_lower, "digits"));
    assert!(can_disable_charset(
        &PasswordGeneratorOptions::default(),
        "symbols"
    ));
}

#[test]
fn psl_and_autofill_matching() {
    assert_eq!(
        extract_registrable_domain(Some("www.example.com.ph")).as_deref(),
        Some("example.com.ph")
    );
    assert_eq!(extract_registrable_domain(Some("com.ph")), None);
    assert_eq!(extract_registrable_domain(Some("co.uk")), None);
    assert_eq!(
        match_single_url_score(
            "https://foo.com.ph",
            None,
            Some("bar.com.ph"),
            Some("https")
        ),
        0
    );
    assert_eq!(
        match_single_url_score(
            "https://example.com",
            None,
            Some("www.example.com"),
            Some("https")
        ),
        2
    );
    assert_eq!(
        match_single_url_score(
            "https://example.com",
            None,
            Some("login.example.com"),
            Some("https")
        ),
        1
    );
    // 共享托管域精确主机匹配
    assert_eq!(
        match_single_url_score(
            "https://alice.github.io",
            None,
            Some("bob.github.io"),
            Some("https")
        ),
        0
    );
    assert_eq!(
        match_single_url_score(
            "https://alice.github.io",
            None,
            Some("login.alice.github.io"),
            Some("https")
        ),
        0
    );
    assert_eq!(
        match_single_url_score(
            "https://alice.github.io",
            None,
            Some("alice.github.io"),
            Some("https")
        ),
        2
    );
    // HTTPS 降级保护
    assert_eq!(
        match_single_url_score(
            "https://example.com",
            None,
            Some("example.com"),
            Some("http")
        ),
        0
    );
    // Android 包名严格相等
    assert_eq!(
        match_single_url_score(
            "androidapp://com.example.app",
            Some("com.example.app"),
            None,
            None
        ),
        2
    );
    assert_eq!(
        match_single_url_score(
            "androidapp://com.example.app",
            Some("com.example.otherapp"),
            None,
            None
        ),
        0
    );
    assert_eq!(
        match_single_url_score(
            "androidapp://com.example.app",
            None,
            Some("example.app"),
            Some("https")
        ),
        0
    );
    // IP 字面量
    assert_eq!(
        match_single_url_score(
            "http://192.168.1.5",
            None,
            Some("192.168.1.5"),
            Some("http")
        ),
        2
    );
    let score = match_entry_score(
        "https://primary.example.test",
        &["https://alt.example.test".to_string()],
        None,
        Some("alt.example.test"),
        Some("https"),
    );
    assert_eq!(score, 2);
    let parsed = parse_entry_url("androidapp://com.example.app/path").unwrap();
    assert_eq!(parsed.android_package.as_deref(), Some("com.example.app"));
}

#[test]
fn webdav_url_etag_and_propfind_boundaries() {
    assert_eq!(
        normalize_webdav_url("https://dav.example.com/vaults/main.kdbx", false).unwrap(),
        "https://dav.example.com/vaults/main.kdbx"
    );
    assert_eq!(
        normalize_webdav_url("http://nas.local/main.kdbx", false)
            .unwrap_err()
            .code,
        StorageErrorCode::UnsafeUrl
    );
    assert_eq!(
        normalize_webdav_url("http://192.168.1.10:5005/main.kdbx", true).unwrap(),
        "http://192.168.1.10:5005/main.kdbx"
    );
    assert!(normalize_webdav_url("https://user:pass@dav.example.com/main.kdbx", false).is_err());
    assert!(normalize_webdav_url("https://dav.example.com/main.kdbx?token=1", false).is_err());

    assert!(is_strong_etag(Some("\"abc-123\"")));
    assert!(!is_strong_etag(Some("W/\"weak-1\"")));
    assert!(!is_strong_etag(None));
    assert_eq!(
        parse_webdav_url("https://dav.example.com/dav/keepass", false)
            .unwrap()
            .pathname,
        "/dav/keepass"
    );

    let propfind_xml = r#"<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/dav/keepass/</d:href>
    <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/keepass/backup/</d:href>
    <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype><d:displayname>backup</d:displayname></d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/keepass/personal.kdbx</d:href>
    <d:propstat><d:prop><d:getcontentlength>4096</d:getcontentlength><d:getetag>"e1"</d:getetag></d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/keepass/remote.keyx</d:href>
    <d:propstat><d:prop><d:getcontentlength>256</d:getcontentlength><d:getetag>"k1"</d:getetag></d:prop></d:propstat>
  </d:response>
</d:multistatus>"#;
    let items =
        parse_propfind_multistatus(propfind_xml, "https://dav.example.com/dav/keepass", false)
            .unwrap();
    let summary: Vec<(String, bool)> = items
        .iter()
        .map(|i| (i.name.clone(), i.is_directory))
        .collect();
    assert_eq!(
        summary,
        vec![
            ("backup".to_string(), true),
            ("personal.kdbx".to_string(), false),
            ("remote.keyx".to_string(), false)
        ]
    );
    assert_eq!(items[1].size, Some(4096));
    assert_eq!(items[1].etag.as_deref(), Some("\"e1\""));

    let malicious = r#"<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>https://evil.attacker.example/steal.kdbx</d:href>
    <d:propstat><d:prop><d:displayname>steal.kdbx</d:displayname></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/valid.kdbx</d:href>
    <d:propstat><d:prop><d:getcontentlength>1024</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
    <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
  </d:response>
</d:multistatus>"#;
    let items =
        parse_propfind_multistatus(malicious, "https://dav.example.com/dav/", false).unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].name, "valid.kdbx");
    assert!(!items[0].is_directory);
    assert_eq!(items[0].size, Some(1024));

    let xxe = r#"<!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><d:multistatus/>"#;
    assert!(parse_propfind_multistatus(xxe, "https://dav.example.com/dav/", false).is_err());
}

struct InMemoryDav {
    data: Vec<u8>,
    etag: Option<String>,
    has_data: bool,
    probe_calls: usize,
    get_calls: usize,
    put_calls: usize,
    counter: u64,
}

impl InMemoryDav {
    fn new(data: Vec<u8>, etag: Option<&str>) -> Self {
        Self {
            data,
            etag: etag.map(str::to_string),
            has_data: true,
            probe_calls: 0,
            get_calls: 0,
            put_calls: 0,
            counter: 0,
        }
    }
}

impl WebDavTransport for InMemoryDav {
    fn probe_etag(
        &mut self,
        _url: &str,
        _allow_insecure_http: bool,
    ) -> Result<EtagProbe, vault_core::StorageError> {
        self.probe_calls += 1;
        if !self.has_data {
            return Ok(EtagProbe::Missing);
        }
        Ok(match &self.etag {
            Some(etag) => EtagProbe::Etag(etag.clone()),
            None => EtagProbe::Unsupported,
        })
    }

    fn get_file(
        &mut self,
        _url: &str,
        if_none_match: Option<&str>,
        _allow_insecure_http: bool,
    ) -> Result<RemoteDownload, vault_core::StorageError> {
        self.get_calls += 1;
        if !self.has_data {
            return Ok(RemoteDownload::Missing);
        }
        if let (Some(etag), Some(if_none)) = (&self.etag, if_none_match) {
            if etag == if_none {
                return Ok(RemoteDownload::Unchanged {
                    etag: Some(etag.clone()),
                });
            }
        }
        Ok(RemoteDownload::Downloaded {
            hash: vault_core::hash_bytes(&self.data),
            data: self.data.clone(),
            etag: self.etag.clone(),
        })
    }

    fn put_file(
        &mut self,
        _url: &str,
        data: &[u8],
        precondition: PutPrecondition,
        _allow_insecure_http: bool,
    ) -> Result<RemotePutResult, vault_core::StorageError> {
        self.put_calls += 1;
        if let PutPrecondition::IfMatch(expected) = &precondition {
            if self.etag.as_deref() != Some(expected.as_str()) {
                return Err(vault_core::StorageError::with_status(
                    StorageErrorCode::Conflict,
                    "ETag 不匹配",
                    412,
                ));
            }
        }
        if matches!(precondition, PutPrecondition::CreateOnly) && self.has_data {
            return Err(vault_core::StorageError::with_status(
                StorageErrorCode::Conflict,
                "文件已存在",
                412,
            ));
        }
        self.data = data.to_vec();
        self.has_data = true;
        if self.etag.is_some() {
            self.counter += 1;
            self.etag = Some(format!("\"v{}\"", self.counter));
        }
        Ok(RemotePutResult {
            etag: self.etag.clone(),
            hash: vault_core::hash_bytes(data),
        })
    }

    fn head_etag(
        &mut self,
        _url: &str,
        _allow_insecure_http: bool,
    ) -> Result<Option<String>, vault_core::StorageError> {
        Ok(self.etag.clone())
    }
}

#[test]
fn sync_state_machine_pull_push_conflict_resolution() {
    let v1 = vec![1u8, 1, 1, 1];
    let v2_local = vec![2u8, 2, 2, 2];
    let v2_remote = vec![3u8, 3, 3, 3];
    let mut server = InMemoryDav::new(v1.clone(), Some("\"etag-1\""));
    let url = "https://dav.example.com/vault.kdbx";
    let initial_meta = VaultSyncMeta::default();

    let pull1 = pull_webdav_vault(
        &mut server,
        PullParams {
            url,
            sync_meta: &initial_meta,
            local_bytes: None,
            local_hash_override: None,
            allow_insecure_http: false,
        },
    )
    .unwrap();
    let meta1 = match pull1 {
        PullOutcome::FastForward {
            remote_bytes,
            sync_meta,
        } => {
            assert_eq!(remote_bytes, v1);
            sync_meta
        }
        other => panic!("expected fast-forward, got {other:?}"),
    };
    assert_eq!(meta1.state, SyncState::Clean);

    let pull2 = pull_webdav_vault(
        &mut server,
        PullParams {
            url,
            sync_meta: &meta1,
            local_bytes: Some(&v2_local),
            local_hash_override: None,
            allow_insecure_http: false,
        },
    )
    .unwrap();
    assert!(matches!(pull2, PullOutcome::LocalAhead { .. }));

    server.data = v2_remote.clone();
    server.etag = Some("\"etag-remote-2\"".to_string());
    let push_attempt = push_webdav_vault(
        &mut server,
        PushParams {
            url,
            local_bytes: &v2_local,
            sync_meta: &meta1,
            allow_insecure_http: false,
            force_overwrite: false,
        },
    )
    .unwrap();
    let (conflict_meta, remote_hash, remote_etag) = match push_attempt {
        PushOutcome::Conflict {
            sync_meta,
            remote_hash,
            remote_etag,
            remote_bytes,
        } => {
            assert_eq!(remote_bytes, v2_remote);
            (sync_meta, remote_hash, remote_etag)
        }
        other => panic!("expected conflict, got {other:?}"),
    };
    assert_eq!(remote_hash, vault_core::hash_bytes(&v2_remote));
    assert_eq!(server.data, v2_remote, "冲突时远端不得被覆盖");

    let resolved_a = resolve_webdav_conflict(
        &mut server,
        ResolveConflictParams {
            resolution: ConflictResolution::SaveLocalRecoveryThenUseRemote,
            url,
            local_bytes: &v2_local,
            remote_bytes: &v2_remote,
            remote_hash: &remote_hash,
            remote_etag: remote_etag.as_deref(),
            sync_meta: &conflict_meta,
            allow_insecure_http: false,
            merged_bytes: None,
        },
    )
    .unwrap();
    assert_eq!(
        resolved_a.recovery_copy.as_deref(),
        Some(v2_local.as_slice())
    );
    assert_eq!(resolved_a.active_bytes, v2_remote);
    assert_eq!(resolved_a.sync_meta.state, SyncState::Clean);

    let resolved_b = resolve_webdav_conflict(
        &mut server,
        ResolveConflictParams {
            resolution: ConflictResolution::KeepLocalOverwriteRemote,
            url,
            local_bytes: &v2_local,
            remote_bytes: &v2_remote,
            remote_hash: &remote_hash,
            remote_etag: remote_etag.as_deref(),
            sync_meta: &conflict_meta,
            allow_insecure_http: false,
            merged_bytes: None,
        },
    )
    .unwrap();
    assert_eq!(server.data, v2_local);
    assert_eq!(resolved_b.sync_meta.state, SyncState::Clean);

    // merge-local-and-remote
    let merged_bytes = vec![9u8, 8, 7, 6];
    server.data = v2_remote.clone();
    server.etag = Some("\"etag-r2\"".to_string());
    let merge_meta = VaultSyncMeta {
        base_hash: None,
        base_etag: Some("\"etag-r1\"".to_string()),
        local_hash: Some(vault_core::hash_bytes(&[1u8, 2])),
        last_synced_at: None,
        state: SyncState::Conflict,
    };
    let merged = resolve_webdav_conflict(
        &mut server,
        ResolveConflictParams {
            resolution: ConflictResolution::MergeLocalAndRemote,
            url,
            local_bytes: &[1u8, 2],
            remote_bytes: &v2_remote,
            remote_hash: &vault_core::hash_bytes(&v2_remote),
            remote_etag: Some("\"etag-r2\""),
            sync_meta: &merge_meta,
            allow_insecure_http: false,
            merged_bytes: Some(&merged_bytes),
        },
    )
    .unwrap();
    assert_eq!(server.data, merged_bytes);
    assert_eq!(merged.active_bytes, merged_bytes);
    assert_eq!(merged.sync_meta.state, SyncState::Clean);
    assert_eq!(
        merged.sync_meta.base_hash,
        Some(vault_core::hash_bytes(&merged_bytes))
    );
}

#[test]
fn sync_no_etag_drift_and_head_shortcut() {
    // 无 ETag：前置哈希比对拦截远端漂移
    let v1 = vec![10u8, 20, 30];
    let mut server = InMemoryDav::new(v1.clone(), None);
    let url = "https://dav.example.com/noetag.kdbx";
    let base_meta = VaultSyncMeta {
        base_hash: Some(vault_core::hash_bytes(&v1)),
        base_etag: None,
        local_hash: Some(vault_core::hash_bytes(&v1)),
        last_synced_at: None,
        state: SyncState::Clean,
    };
    server.data = vec![99u8, 99, 99];
    let push_res = push_webdav_vault(
        &mut server,
        PushParams {
            url,
            local_bytes: &[77u8, 77, 77],
            sync_meta: &base_meta,
            allow_insecure_http: false,
            force_overwrite: false,
        },
    )
    .unwrap();
    assert!(matches!(push_res, PushOutcome::Conflict { .. }));
    assert_eq!(server.data, vec![99u8, 99, 99]);

    // HEAD 命中相同 ETag 时跳过整库 GET
    let v1 = vec![7u8, 8, 9, 10];
    let v2 = vec![11u8, 12, 13, 14];
    let mut server = InMemoryDav::new(v1.clone(), Some("\"same-etag\""));
    let meta = VaultSyncMeta {
        base_hash: Some(vault_core::hash_bytes(&v1)),
        base_etag: Some("\"same-etag\"".to_string()),
        local_hash: Some(vault_core::hash_bytes(&v1)),
        last_synced_at: None,
        state: SyncState::Clean,
    };
    let unchanged = pull_webdav_vault(
        &mut server,
        PullParams {
            url,
            sync_meta: &meta,
            local_bytes: Some(&v1),
            local_hash_override: None,
            allow_insecure_http: false,
        },
    )
    .unwrap();
    assert!(matches!(unchanged, PullOutcome::UpToDate { .. }));
    assert_eq!(server.probe_calls, 1);
    assert_eq!(server.get_calls, 0);

    server.etag = Some("\"new-etag\"".to_string());
    server.data = v2.clone();
    let updated = pull_webdav_vault(
        &mut server,
        PullParams {
            url,
            sync_meta: &meta,
            local_bytes: Some(&v1),
            local_hash_override: None,
            allow_insecure_http: false,
        },
    )
    .unwrap();
    assert!(matches!(updated, PullOutcome::FastForward { .. }));
    assert_eq!(server.probe_calls, 2);
    assert_eq!(server.get_calls, 1);
}

fn summary_entry(id: &str, title: &str, username: &str) -> VaultEntrySummary {
    VaultEntrySummary {
        id: id.to_string(),
        group_id: "g1".to_string(),
        group_path: "根目录".to_string(),
        title: title.to_string(),
        username: username.to_string(),
        url: "https://example.com".to_string(),
        icon_id: 0,
        tags: Vec::new(),
        has_password: true,
        has_totp: false,
        has_attachments: false,
        expires: false,
        expiry_time: None,
        is_expired: false,
        recycled: false,
        created_at: Some("2026-01-01T00:00:00Z".to_string()),
        modified_at: Some("2026-01-01T00:00:00Z".to_string()),
    }
}

#[test]
fn conflict_diff_two_and_three_way() {
    let local = vec![
        summary_entry("same", "相同条目", "alice@example.com"),
        summary_entry("local-added", "本地新增", "alice@example.com"),
        summary_entry("modified", "并发修改", "local@example.com"),
        summary_entry("modified-remote", "远端改用户", "local@example.com"),
    ];
    let remote = vec![
        summary_entry("same", "相同条目", "alice@example.com"),
        summary_entry("remote-added", "远端新增", "alice@example.com"),
        summary_entry("modified", "并发修改", "remote@example.com"),
        summary_entry("modified-remote", "远端改用户", "remote@example.com"),
        summary_entry("only-local-deleted", "本地已删除", "alice@example.com"),
    ];
    let diff = build_conflict_entry_diff(&local, &remote, None);
    assert_eq!(diff.local_added, vec!["本地新增"]);
    assert_eq!(diff.local_deleted, vec!["远端新增", "本地已删除"]);
    assert_eq!(diff.remote_added, vec!["远端新增", "本地已删除"]);
    assert_eq!(diff.remote_deleted, vec!["本地新增"]);
    let mut lm = diff.local_modified.clone();
    lm.sort();
    assert_eq!(lm, vec!["并发修改", "远端改用户"]);

    let base = vec![
        summary_entry("keep", "未改动", "alice@example.com"),
        summary_entry("local-mod", "本地单侧改", "v0"),
        summary_entry("remote-mod", "远端单侧改", "v0"),
        summary_entry("both-mod", "双方并发改", "v0"),
        summary_entry("local-del", "本地已删", "alice@example.com"),
        summary_entry("remote-del", "远端已删", "alice@example.com"),
    ];
    let base_index: BTreeMap<String, String> = build_base_entry_index(&base);
    let local = vec![
        summary_entry("keep", "未改动", "alice@example.com"),
        summary_entry("local-mod", "本地单侧改", "v1-local"),
        summary_entry("remote-mod", "远端单侧改", "v0"),
        summary_entry("both-mod", "双方并发改", "v1-local"),
        summary_entry("remote-del", "远端已删", "alice@example.com"),
        summary_entry("local-new", "本地全新条目", "alice@example.com"),
    ];
    let remote = vec![
        summary_entry("keep", "未改动", "alice@example.com"),
        summary_entry("local-mod", "本地单侧改", "v0"),
        summary_entry("remote-mod", "远端单侧改", "v1-remote"),
        summary_entry("both-mod", "双方并发改", "v1-remote"),
        summary_entry("local-del", "本地已删", "alice@example.com"),
        summary_entry("remote-new", "远端全新条目", "alice@example.com"),
    ];
    let context = ConflictDiffContext {
        base_entry_index: base_index,
        local_deleted_ids: HashSet::from(["local-del".to_string()]),
        remote_deleted_ids: HashSet::from(["remote-del".to_string()]),
    };
    let diff = build_conflict_entry_diff(&local, &remote, Some(&context));
    assert_eq!(diff.local_added, vec!["本地全新条目"]);
    assert_eq!(diff.remote_added, vec!["远端全新条目"]);
    assert_eq!(diff.local_deleted, vec!["本地已删"]);
    assert_eq!(diff.remote_deleted, vec!["远端已删"]);
    assert_eq!(diff.local_modified, vec!["本地单侧改", "双方并发改"]);
    assert_eq!(diff.remote_modified, vec!["远端单侧改", "双方并发改"]);
    assert_eq!(diff.concurrent_modified, vec!["双方并发改"]);
}
