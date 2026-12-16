/**
 * Android 原生模块（ZeroVaultCrypto / ZeroVaultBiometric / ZeroVaultStorage / ZeroVaultWebDav）的类型契约。
 */

export interface BiometricCapability {
  readonly available: boolean;
  readonly hardwarePresent: boolean;
  readonly enrolled: boolean;
  readonly strongBoxSupported: boolean;
  readonly statusCode: number;
}

export interface SealedPayload {
  readonly ivB64: string;
  readonly ciphertextB64: string;
  readonly strongBox?: boolean;
  readonly keyAlias?: string;
  readonly version?: number;
}

export interface SafDocumentHandle {
  readonly uri: string;
  readonly displayName: string;
  readonly size: number;
}

export interface AutofillEntryPayload {
  readonly id: string;
  readonly title: string;
  readonly username: string;
  readonly password: string;
  readonly url: string;
  /** 附加多 URL / 原生 App 包名关联（KP2A_URL* / URL_*） */
  readonly urls?: readonly string[];
  /** 标准 otpauth:// URI（仅用于本机进程内自动填充后自动复制 2FA 验证码） */
  readonly totpUri?: string;
}

export interface SafBackupItem {
  readonly name: string;
  readonly relativePath: string;
  readonly size: number;
  readonly modifiedAt: number;
}

export interface InstalledAppInfo {
  readonly packageName: string;
  readonly label: string;
}

export interface AutofillPickRequest {
  readonly packageName: string | null;
  readonly webDomain: string | null;
}

export interface PendingAutofillSave {
  readonly packageName: string;
  readonly webDomain: string | null;
  readonly username: string;
  readonly password: string;
  readonly capturedAt: number;
}

export interface NativeCryptoBridge {
  randomBytes(length: number): Promise<string>;
  randomBytesSync(length: number): string;
  argon2(
    variant: 'argon2d' | 'argon2id',
    passwordB64: string,
    saltB64: string,
    iterations: number,
    memoryKiB: number,
    parallelism: number,
    version: number,
    hashLength: number,
  ): Promise<string>;
  aesKdf(seedB64: string, keyB64: string, roundsStr: string): Promise<string>;
  aesCbcEncrypt(keyB64: string, ivB64: string, plaintextB64: string): Promise<string>;
  aesCbcDecrypt(keyB64: string, ivB64: string, ciphertextB64: string): Promise<string>;
  chacha20(keyB64: string, nonceB64: string, dataB64: string): Promise<string>;
  twofishCbcCrypt(
    encrypt: boolean,
    keyB64: string,
    ivB64: string,
    dataB64: string,
  ): Promise<string>;
  decryptKdbx4Payload?(
    cipherName: string,
    compressed: boolean,
    masterKeyB64: string,
    ivB64: string,
    hmacKeyBaseB64: string,
    hmacStreamB64: string,
    maxPlainBytes: number,
  ): Promise<{ readonly innerHeaderB64: string; readonly xmlText: string }>;
  readPrivateKdbxHeaderAndHash?(relativePath: string): Promise<{
    readonly fileSize: number;
    readonly sha256Hex: string;
    readonly major: number;
    readonly payloadOffset: number;
    readonly headerAndCheckB64: string | null;
  } | null>;
  decryptKdbx4FromPrivateFile?(
    relativePath: string,
    payloadStreamOffset: number,
    cipherName: string,
    compressed: boolean,
    masterKeyB64: string,
    ivB64: string,
    hmacKeyBaseB64: string,
    maxPlainBytes: number,
  ): Promise<{ readonly innerHeaderB64: string; readonly xmlText: string }>;
  getArgon2BackendSync?(): string;
}

export interface NativeBiometricBridge {
  getCapability(): Promise<BiometricCapability>;
  sealWithBiometric(
    alias: string,
    plaintextB64: string,
    title: string,
    subtitle: string,
  ): Promise<SealedPayload>;
  unsealWithBiometric(
    alias: string,
    ivB64: string,
    ciphertextB64: string,
    title: string,
    subtitle: string,
  ): Promise<string>;
  sealDeviceSecret(alias: string, plaintextB64: string): Promise<SealedPayload>;
  unsealDeviceSecret(alias: string, ivB64: string, ciphertextB64: string): Promise<string>;
  deleteKey(alias: string, biometric: boolean): Promise<boolean>;
  hasKey(alias: string, biometric: boolean): Promise<boolean>;
}

export interface NativeWebDavResponse {
  readonly status: number;
  readonly url: string;
  readonly headers: Readonly<Record<string, string | undefined>>;
  readonly bodyB64: string;
}

export interface NativeWebDavBridge {
  request(
    url: string,
    method: 'GET' | 'PUT' | 'HEAD' | 'PROPFIND',
    headers: Readonly<Record<string, string>>,
    bodyB64: string | null,
    contentType: string | null,
    timeoutMs: number,
    allowInsecureHttp: boolean,
    requestId: string | null,
  ): Promise<NativeWebDavResponse>;
  cancelRequest?(requestId: string): void;
}

export interface SystemWindowInsets {
  readonly top: number;
  readonly bottom: number;
  readonly left: number;
  readonly right: number;
}

export interface QrScanResult {
  readonly text: string;
}

export interface NativeQrBridge {
  scanQrCode(): Promise<QrScanResult>;
  decodeQrFromImage(): Promise<QrScanResult>;
}

export interface NativeStorageBridge {
  pickDocument(): Promise<SafDocumentHandle>;
  createDocument(suggestedName: string): Promise<SafDocumentHandle>;
  readDocumentBase64(uriString: string): Promise<string>;
  writeDocumentBase64(uriString: string, dataB64: string): Promise<boolean>;
  computeSafDocumentSha256?(uriString: string): Promise<string | null>;
  listSafBackups?(): Promise<readonly SafBackupItem[]>;
  listInstalledApps?(): Promise<readonly InstalledAppInfo[]>;
  setCustomTrustedBrowsers?(packages: readonly string[]): Promise<boolean>;
  deliverAutofillSelectedEntry?(entryId: string): Promise<boolean>;
  consumeAutofillPickRequest?(): Promise<AutofillPickRequest | null>;
  consumePendingOpenUri?(): Promise<{ readonly uri: string; readonly displayName: string } | null>;
  configureScreenOffLock?(enabled: boolean): Promise<boolean>;
  consumeScreenOffLocked?(): Promise<boolean>;
  readPrivateFileBase64(relativePath: string): Promise<string | null>;
  writePrivateFileBase64(relativePath: string, dataB64: string): Promise<boolean>;
  deletePrivateFile(relativePath: string): Promise<boolean>;
  setSecureScreen(enabled: boolean): Promise<boolean>;
  getElapsedRealtimeMsSync?(): number;
  getSystemInsetsSync?(): SystemWindowInsets;
  setSystemBarsStyle?(darkIcons: boolean): void;
  copySensitiveToClipboard(text: string, label: string, clearAfterMs: number): Promise<boolean>;
  triggerHaptic?(kind: 'confirm' | 'reject'): Promise<boolean>;
  isAutofillServiceEnabled(): Promise<boolean>;
  openAutofillSettings(): Promise<boolean>;
  configureAutofillAutoLock?(timeoutMs: number): Promise<boolean>;
  /** 注意：必须与 Kotlin @ReactMethod 原始参数签名一致（两个独立原始参数，而非对象） */
  configureAutofillPrefs?(clipboardClearMs: number, copyTotpEnabled: boolean): Promise<boolean>;
  syncAutofillSession(vaultId: string, entries: readonly AutofillEntryPayload[]): Promise<boolean>;
  clearAutofillSession(): Promise<boolean>;
  consumePendingAutofillSave(): Promise<PendingAutofillSave | null>;
  consumeAutofillSearchRequest?(): Promise<boolean>;
}
