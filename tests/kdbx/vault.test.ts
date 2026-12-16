import { describe, expect, it } from 'vitest';
import {
  computeTotp,
  createFallbackCryptoProvider,
  createVault,
  generateKeyFileV2,
  loadVault,
  loadVaultWithEmptyPasswordProbe,
  VaultError,
} from '../../src/kdbx';

const crypto = createFallbackCryptoProvider();

// 单测使用较低 KDF 成本加速执行，生产环境采用安全默认参数
const FAST_KDBX4 = { kdfIterations: 1, kdfMemoryKiB: 1024, kdfParallelism: 1 };
const FAST_KDBX3 = { version: '3.1' as const, aesRounds: 200 };

describe('KDBX 3.1 / 4.x 核心引擎端到端读写与完整性', () => {
  it('KDBX 4.1（Argon2id + AES-256-CBC）完整往返：CRUD、受保护字段、TOTP、历史、回收站、附件', async () => {
    const keyFile = generateKeyFileV2(crypto);
    const vault = createVault(
      { password: 'ZeroVault-Master#2026', keyFile },
      { name: '个人金库', description: '商业测试库', ...FAST_KDBX4 },
      crypto,
    );

    const workGroup = vault.upsertGroup({ name: '工作账号', iconId: 49 });
    const created = vault.upsertEntry({
      groupId: workGroup.id,
      title: 'GitHub 企业版',
      username: 'dev@zerovault.app',
      password: 'Init#Password99!',
      url: 'https://github.com/login',
      notes: '核心代码仓库账号',
      tags: ['开发', '重要'],
      totpUri: 'otpauth://totp/GitHub:dev@zerovault.app?secret=JBSWY3DPEHPK3PXP&issuer=GitHub',
      customFields: [
        { key: 'RecoveryPin', value: '8848-9921', protected: true },
        { key: 'Org', value: 'ZeroVault', protected: false },
      ],
    });

    // 更新条目产生历史快照
    vault.upsertEntry({
      id: created.id,
      title: 'GitHub 企业版',
      username: 'dev@zerovault.app',
      password: 'New#StrongerPassword2026!',
      url: 'https://github.com/login',
    });

    // 新增附件
    const attBytes = new TextEncoder().encode('SSH-RECOVERY-KEY-DATA');
    const attMeta = vault.addAttachment(created.id, 'recovery.txt', attBytes);
    expect(attMeta.size).toBe(attBytes.byteLength);

    // 导出二进制
    const binary = await vault.serialize();
    expect(binary.byteLength).toBeGreaterThan(200);

    // 重新解密加载验证完整往返
    const reloaded = await loadVault(binary, { password: 'ZeroVault-Master#2026', keyFile }, crypto);
    expect(reloaded.format).toEqual({
      version: '4.1',
      cipher: 'aes256-cbc',
      kdf: 'argon2id',
      compression: 'gzip',
    });
    expect(reloaded.name).toBe('个人金库');

    const summaries = reloaded.listEntries();
    expect(summaries).toHaveLength(1);
    expect(summaries[0].hasPassword).toBe(true);
    expect(summaries[0].hasTotp).toBe(true);
    expect(summaries[0].tags).toEqual(['开发', '重要']);

    const detail = reloaded.getEntry(created.id);
    expect(detail.history).toHaveLength(1);
    expect(detail.customFields).toEqual([
      { key: 'otp', protected: true },
      { key: 'RecoveryPin', protected: true },
      { key: 'Org', protected: false, value: 'ZeroVault' },
    ]);
    expect(reloaded.readField(created.id, 'Password')).toBe('New#StrongerPassword2026!');
    expect(reloaded.readField(created.id, 'RecoveryPin')).toBe('8848-9921');

    const totpCfg = reloaded.readTotpConfig(created.id);
    expect(totpCfg).not.toBeNull();
    expect(computeTotp(totpCfg!, crypto).code).toMatch(/^\d{6}$/);

    const readAtt = reloaded.readAttachment(created.id, attMeta.id);
    expect(new TextDecoder().decode(readAtt)).toBe('SSH-RECOVERY-KEY-DATA');

    // 软删除进回收站与恢复
    reloaded.deleteEntry(created.id);
    expect(reloaded.listEntries({ includeRecycled: false })).toHaveLength(0);
    expect(reloaded.listEntries({ includeRecycled: true })[0].recycled).toBe(true);
    reloaded.restoreEntry(created.id, workGroup.id);
    expect(reloaded.listEntries({ includeRecycled: false })).toHaveLength(1);

    // 锁定后拒绝一切读写
    reloaded.lock();
    expect(reloaded.locked).toBe(true);
    expect(() => reloaded.listEntries()).toThrowError(VaultError);
  });

  it('完整支持空密码解锁、仅远程/本地密钥文件（password: null）与智能空密码探测', async () => {
    // 场景 A：纯空密码（无密钥文件）
    const emptyOnly = createVault({ password: '' }, { name: '空密码库', ...FAST_KDBX4 }, crypto);
    emptyOnly.upsertEntry({ title: '测试站点', username: 'u1', password: 'p1', url: 'https://a.example' });
    const emptyBytes = await emptyOnly.serialize();

    const loadedEmpty = await loadVault(emptyBytes, { password: '' }, crypto);
    expect(loadedEmpty.readField(loadedEmpty.listEntries()[0].id, 'Password')).toBe('p1');

    // 场景 B：仅密钥文件（password: null）
    const remoteKey = generateKeyFileV2(crypto);
    const keyOnlyVault = createVault({ password: null, keyFile: remoteKey }, { name: '仅密钥库', ...FAST_KDBX4 }, crypto);
    keyOnlyVault.upsertEntry({ title: '内网网关', username: 'admin', password: 'secret', url: 'https://gw.local' });
    const keyOnlyBytes = await keyOnlyVault.serialize();

    // 传入空密码 '' + keyFile 应严格失败，不与 null 混同
    await expect(loadVault(keyOnlyBytes, { password: '', keyFile: remoteKey }, crypto)).rejects.toMatchObject({
      code: 'INVALID_CREDENTIALS',
    });

    // 智能探测应先命中 no-password
    const probe1 = await loadVaultWithEmptyPasswordProbe(
      keyOnlyBytes,
      { password: null, keyFile: remoteKey, probeEmptyPasswordWithKeyFile: true },
      crypto,
    );
    expect(probe1.resolvedPasswordMode).toBe('no-password');

    // 场景 C：显式空密码 '' + 密钥文件
    const emptyPlusKey = createVault({ password: '', keyFile: remoteKey }, { name: '空密码+密钥库', ...FAST_KDBX4 }, crypto);
    const emptyPlusKeyBytes = await emptyPlusKey.serialize();
    const probe2 = await loadVaultWithEmptyPasswordProbe(
      emptyPlusKeyBytes,
      { password: null, keyFile: remoteKey, probeEmptyPasswordWithKeyFile: true },
      crypto,
    );
    expect(probe2.resolvedPasswordMode).toBe('empty-password');
  });

  it('支持 KDBX 4.0（ChaCha20 + Argon2d）与 KDBX 3.1（AES-256-CBC + AES-KDF + Salsa20）互操作', async () => {
    // KDBX 4.0 + ChaCha20 + Argon2d
    const v40 = createVault(
      { password: 'chacha-password' },
      { version: '4.0', cipher: 'chacha20', kdf: 'argon2d', ...FAST_KDBX4 },
      crypto,
    );
    const e40 = v40.upsertEntry({ title: 'ChaCha 条目', username: 'c1', password: 'pw40', url: 'https://chacha.test' });
    const b40 = await v40.serialize();
    const r40 = await loadVault(b40, { password: 'chacha-password' }, crypto);
    expect(r40.format.cipher).toBe('chacha20');
    expect(r40.format.kdf).toBe('argon2d');
    expect(r40.readField(e40.id, 'Password')).toBe('pw40');

    // KDBX 3.1
    const v31 = createVault({ password: 'kdbx31-password' }, FAST_KDBX3, crypto);
    const e31 = v31.upsertEntry({ title: '经典 3.1 条目', username: 'u31', password: 'pw31', url: 'https://v31.test' });
    v31.addAttachment(e31.id, 'note.bin', new Uint8Array([9, 8, 7, 6]));
    const b31 = await v31.serialize();
    const r31 = await loadVault(b31, { password: 'kdbx31-password' }, crypto);
    expect(r31.format.version).toBe('3.1');
    expect(r31.readField(e31.id, 'Password')).toBe('pw31');
    expect(Array.from(r31.readAttachment(e31.id, '0'))).toEqual([9, 8, 7, 6]);
  });

  it('篡改密文块时拒绝加载并抛出 INTEGRITY_FAILURE；fork 事务隔离互不影响', async () => {
    const v = createVault({ password: 'integrity-pass' }, FAST_KDBX4, crypto);
    const e = v.upsertEntry({ title: '原始条目', username: 'orig', password: 'p1', url: 'https://orig.test' });

    // fork 事务副本修改不影响主会话
    const forked = v.fork();
    forked.upsertEntry({ id: e.id, title: '副本修改', username: 'orig', url: 'https://orig.test' });
    expect(v.getEntry(e.id).title).toBe('原始条目');
    expect(forked.getEntry(e.id).title).toBe('副本修改');
    forked.lock();

    const bin = await v.serialize();
    const tampered = bin.slice();
    tampered[tampered.length - 10] ^= 0xff;
    await expect(loadVault(tampered, { password: 'integrity-pass' }, crypto)).rejects.toMatchObject({
      code: 'INTEGRITY_FAILURE',
    });
  });

  it('O(N) 批量受保护字段往返、特殊库名保留、孤立附件回收与 XML 注释密钥文件兼容', async () => {
    const keyXmlWithComment = new TextEncoder().encode(
      '<?xml version="1.0" encoding="utf-8"?>\n<!-- generated key -->\n<KeyFile><Meta><Version>1.00</Version></Meta><Key><Data>AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=</Data></Key></KeyFile>',
    );
    const v = createVault(
      { password: 'p&<1>', keyFile: keyXmlWithComment },
      { name: 'R&D <安全库>', description: 'A & B', ...FAST_KDBX4 },
      crypto,
    );

    // 批量写入 60 条条目验证 O(N) ProtectedStream 往返一致性
    const ids: string[] = [];
    for (let i = 0; i < 60; i++) {
      const s = v.upsertEntry({
        title: `服务 #${i}`,
        username: `user${i}`,
        password: `Pass#${i}!${'x'.repeat(12)}`,
        url: `https://svc${i}.example.com`,
      });
      ids.push(s.id);
    }

    // 为前两条条目分别挂附件，删除第一条附件后应回收并正确重排第二条附件索引
    const att0 = v.addAttachment(ids[0], 'first.txt', new TextEncoder().encode('FIRST-SECRET'));
    const att1 = v.addAttachment(ids[1], 'second.txt', new TextEncoder().encode('SECOND-SECRET'));
    v.removeAttachment(ids[0], att0.id);

    const bytes = await v.serialize();
    const loaded = await loadVault(bytes, { password: 'p&<1>', keyFile: keyXmlWithComment }, crypto);
    expect(loaded.name).toBe('R&D <安全库>');
    expect(loaded.description).toBe('A & B');
    expect(loaded.readField(ids[0], 'Password')).toBe(`Pass#0!${'x'.repeat(12)}`);
    expect(loaded.readField(ids[59], 'Password')).toBe(`Pass#59!${'x'.repeat(12)}`);

    // 第一条附件已回收，第二条附件索引重排为 '0' 且内容完整
    expect(loaded.getEntry(ids[0]).attachments).toHaveLength(0);
    const entry1 = loaded.getEntry(ids[1]);
    expect(entry1.attachments).toHaveLength(1);
    expect(entry1.attachments[0].id).toBe('0');
    expect(new TextDecoder().decode(loaded.readAttachment(ids[1], entry1.attachments[0].id))).toBe('SECOND-SECRET');
    expect(att1.name).toBe('second.txt');
  });

  it('畸形外层头字段长度抛出受控 VaultError 而非 RangeError', async () => {
    // 构造合法签名 + KDBX 4.1 + 长度错误的 COMPRESSION_FLAGS (2 字节而非 4 字节)
    const malformed = new Uint8Array([
      0x03, 0xd9, 0xa2, 0x9a,
      0x67, 0xfb, 0x4b, 0xb5,
      0x01, 0x00, 0x04, 0x00,
      0x03, 0x02, 0x00, 0x00, 0x00, 0x01, 0x00,
    ]);
    await expect(loadVault(malformed, { password: 'x' }, crypto)).rejects.toMatchObject({
      code: 'INVALID_FILE',
    });
  });

  it('支持 KeePass 字段引用 {REF:...}、历史版本读取恢复、清空回收站、加密参数升级与条目级智能合并', async () => {
    const base = createVault({ password: 'merge-pass' }, FAST_KDBX4, crypto);
    const shared = base.upsertEntry({
      title: '共享账号',
      username: 'base@example.com',
      password: 'OldPassword#1',
      url: 'https://shared.example.com',
    });
    const refEntry = base.upsertEntry({
      title: '子服务',
      username: '{REF:U@T:共享账号}',
      password: '{REF:P@T:共享账号}',
      url: 'https://sub.example.com',
    });
    expect(base.readField(refEntry.id, 'UserName')).toBe('base@example.com');
    expect(base.readField(refEntry.id, 'Password')).toBe('OldPassword#1');

    // 从基准分叉为本地与远端两个副本，模拟双端并发修改
    const remote = base.fork();
    base.upsertEntry({
      id: shared.id,
      title: '共享账号',
      username: 'local-edit@example.com',
      password: 'LocalPassword#2',
      url: 'https://shared.example.com',
    });
    const localOnly = base.upsertEntry({
      title: '本地新增',
      username: 'local',
      password: 'lp1',
      url: 'https://local.test',
    });

    const remoteGroup = remote.upsertGroup({ name: '远端分组' });
    const remoteOnly = remote.upsertEntry({
      groupId: remoteGroup.id,
      title: '远端新增',
      username: 'remote',
      password: 'rp1',
      url: 'https://remote.test',
    });
    remote.upsertEntry({
      id: shared.id,
      title: '共享账号',
      username: 'remote-edit@example.com',
      password: 'RemotePassword#2',
      url: 'https://shared.example.com',
    });

    const report = base.mergeWith(remote);
    expect(report.addedGroups).toBe(1);
    expect(report.addedEntries).toBe(1);
    expect(report.preservedHistorySnapshots).toBeGreaterThanOrEqual(1);
    expect(base.getEntry(localOnly.id).title).toBe('本地新增');
    expect(base.getEntry(remoteOnly.id).title).toBe('远端新增');

    // 历史快照读取与无损恢复
    const hist0 = base.readHistoryEntry(shared.id, 0);
    expect(hist0.password).toBe('OldPassword#1');
    base.restoreHistorySnapshot(shared.id, 0);
    expect(base.readField(shared.id, 'Password')).toBe('OldPassword#1');

    // 软删除并清空回收站
    base.deleteEntry(localOnly.id, { permanent: false });
    expect(base.emptyRecycleBin()).toBe(1);
    expect(base.listEntries({ includeRecycled: true }).some((e) => e.id === localOnly.id)).toBe(false);

    // 调整加密算法与 KDF 参数并成功往返
    base.updateCryptoSettings({ cipher: 'chacha20', kdf: 'argon2d', kdfIterations: 1, kdfMemoryKiB: 1024, kdfParallelism: 1 });
    const exported = await base.serialize();
    const reopened = await loadVault(exported, { password: 'merge-pass' }, crypto);
    expect(reopened.format.cipher).toBe('chacha20');
    expect(reopened.format.kdf).toBe('argon2d');
    expect(reopened.readField(remoteOnly.id, 'Password')).toBe('rp1');
  });

  it('硬件生物识别 KDF 缓存命中时跳过 Argon2（0 次 KDF 调用），盐变更或篡改时自动安全回退完整 KDF', async () => {
    const v = createVault({ password: 'turbo-pass' }, FAST_KDBX4, crypto);
    const e = v.upsertEntry({ title: '极速测试', username: 'u', password: 'secret-value', url: 'https://fast.test' });
    const bytes = await v.serialize();

    const firstOpen = await loadVault(bytes, { password: 'turbo-pass' }, crypto);
    const kdfCache = firstOpen.exportBiometricKdfCache?.();
    expect(kdfCache).not.toBeNull();
    expect(kdfCache!.key.length).toBe(32);

    // 计数包装 crypto，验证缓存命中时 argon2 调用次数严格为 0
    let argon2Calls = 0;
    const countedCrypto = {
      ...crypto,
      async argon2(params: Parameters<typeof crypto.argon2>[0]) {
        argon2Calls += 1;
        return crypto.argon2(params);
      },
    };

    const turboOpen = await loadVault(
      bytes,
      { password: 'turbo-pass', precomputedTransformedKey: kdfCache! },
      countedCrypto,
    );
    expect(argon2Calls).toBe(0);
    expect(turboOpen.lastUnlockTiming?.kdfCacheHit).toBe(true);
    expect(turboOpen.lastUnlockTiming?.kdfMs).toBe(0);
    expect(turboOpen.readField(e.id, 'Password')).toBe('secret-value');

    // 重新保存生成新 KDF Salt 后，旧缓存自动失配并无缝回退完整 KDF
    const reserialized = await turboOpen.serialize();
    argon2Calls = 0;
    const afterResave = await loadVault(
      reserialized,
      { password: 'turbo-pass', precomputedTransformedKey: kdfCache! },
      countedCrypto,
    );
    expect(argon2Calls).toBe(1);
    expect(afterResave.lastUnlockTiming?.kdfCacheHit).toBe(false);
    expect(afterResave.readField(e.id, 'Password')).toBe('secret-value');

    // 即使缓存字节被篡改，也自动透明回退完整 KDF 成功解锁
    argon2Calls = 0;
    const badCache = { kdfFingerprint: kdfCache!.kdfFingerprint, key: new Uint8Array(32).fill(0x55) };
    const recovered = await loadVault(
      bytes,
      { password: 'turbo-pass', precomputedTransformedKey: badCache },
      countedCrypto,
    );
    expect(argon2Calls).toBe(1);
    expect(recovered.lastUnlockTiming?.kdfCacheHit).toBe(false);
    expect(recovered.readField(e.id, 'Password')).toBe('secret-value');
  });

  it('永久删除自动写入 <DeletedObjects> 墓碑，多端合并不会复活已删条目并可双向传播删除', async () => {
    const origin = createVault({ password: 'tomb-pass' }, FAST_KDBX4, crypto);
    const keepEntry = origin.upsertEntry({ title: '保留项', username: 'u0', password: 'p0', url: 'https://keep.test' });
    const delByLocal = origin.upsertEntry({ title: '本地删除项', username: 'u1', password: 'p1', url: 'https://del1.test' });
    const delByRemote = origin.upsertEntry({ title: '远端删除项', username: 'u2', password: 'p2', url: 'https://del2.test' });
    const baseBytes = await origin.serialize();

    const local = await loadVault(baseBytes, { password: 'tomb-pass' }, crypto);
    const remote = await loadVault(baseBytes, { password: 'tomb-pass' }, crypto);

    local.deleteEntry(delByLocal.id, { permanent: true });
    remote.deleteEntry(delByRemote.id, { permanent: true });
    remote.upsertEntry({ id: keepEntry.id, title: '保留项', username: 'u0-new', url: 'https://keep.test' });

    const report = local.mergeWith(remote);
    expect(report.deletedEntries).toBe(1);
    const ids = local.listEntries({ includeRecycled: true }).map((x) => x.id);
    expect(ids).toContain(keepEntry.id);
    expect(ids).not.toContain(delByLocal.id);
    expect(ids).not.toContain(delByRemote.id);
    expect(local.listDeletedObjects?.().map((d) => d.uuid)).toEqual(
      expect.arrayContaining([delByLocal.id, delByRemote.id]),
    );
  });

  it('支持 KDBX 3.1 无损升级至 KDBX 4.1（迁移附件并切 Argon2id）、多 URL/REF/TOTP Autofill 导出与克隆清理历史', async () => {
    const v3 = createVault({ password: 'v3-pass' }, { version: '3.1', aesRounds: 1000 }, crypto);
    const refSrc = v3.upsertEntry({
      title: '源凭据',
      username: 'shared-user',
      password: 'shared-password',
      url: 'https://origin.test',
    });
    const appEntry = v3.upsertEntry({
      title: 'GitHub',
      username: `{REF:U@T:源凭据}`,
      password: `{REF:P@T:源凭据}`,
      url: 'https://github.com',
      customFields: [
        { key: 'KP2A_URL_1', value: 'androidapp://com.github.android', protected: false },
        { key: 'TimeOtp-Secret-Base32', value: 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', protected: true },
      ],
    });
    const attBytes = new Uint8Array([1, 2, 3, 4, 5, 6]);
    const attMeta = v3.addAttachment(appEntry.id, 'recovery.bin', attBytes);

    // 验证 Autofill 单遍导出含多 URL、展开 REF 与标准化 TOTP URI
    const exportedFill = v3.exportAutofillEntries?.() ?? [];
    const fillGitHub = exportedFill.find((x) => x.id === appEntry.id)!;
    expect(fillGitHub.username).toBe('shared-user');
    expect(fillGitHub.password).toBe('shared-password');
    expect(fillGitHub.urls).toEqual(['androidapp://com.github.android']);
    expect(fillGitHub.totpUri).toContain('otpauth://totp/');

    // 验证克隆条目与清理历史
    v3.upsertEntry({ id: appEntry.id, title: 'GitHub', username: `{REF:U@T:源凭据}`, url: 'https://github.com', notes: 'v2' });
    expect(v3.getEntry(appEntry.id).history.length).toBe(1);
    const cloned = v3.cloneEntry!(appEntry.id);
    expect(cloned.title).toContain('副本');
    expect(v3.clearHistory!(appEntry.id)).toBe(1);
    expect(v3.getEntry(appEntry.id).history.length).toBe(0);

    // KDBX 3.1 -> 4.1 无损升级并验证附件与凭据完整解密
    v3.updateCryptoSettings({
      targetVersion: '4.1',
      cipher: 'chacha20',
      kdf: 'argon2id',
      kdfIterations: 1,
      kdfMemoryKiB: 1024,
      kdfParallelism: 1,
    });
    const v4Bytes = await v3.serialize();
    const reopened = await loadVault(v4Bytes, { password: 'v3-pass' }, crypto);
    expect(reopened.format.version).toBe('4.1');
    expect(reopened.format.cipher).toBe('chacha20');
    expect(reopened.format.kdf).toBe('argon2id');
    expect(reopened.readField(refSrc.id, 'Password')).toBe('shared-password');
    const reopenedAtt = reopened.getEntry(appEntry.id).attachments[0]!;
    expect(reopenedAtt.name).toBe(attMeta.name);
    expect(Array.from(reopened.readAttachment(appEntry.id, reopenedAtt.id))).toEqual([1, 2, 3, 4, 5, 6]);
  });
});
