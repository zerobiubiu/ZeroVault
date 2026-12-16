import { describe, expect, it } from 'vitest';
import { parseExternalImport } from '../../src/kdbx';

describe('外部数据迁移导入解析器（合成测试数据）', () => {
  it('解析 Bitwarden JSON：包含文件夹、多 URI、TOTP、隐藏自定义字段、收藏标签与安全笔记', () => {
    const sample = JSON.stringify({
      folders: [{ id: 'f1', name: '工作账号' }],
      items: [
        {
          type: 1,
          folderId: 'f1',
          name: 'GitHub Synthetic',
          favorite: true,
          notes: 'synthetic note',
          login: {
            username: 'dev@example.test',
            password: 'synthetic-password-1',
            totp: 'otpauth://totp/GitHub:dev?secret=JBSWY3DPEHPK3PXP',
            uris: [{ uri: 'https://github.com' }, { uri: 'androidapp://com.github.android' }],
          },
          fields: [
            { name: 'RecoveryPin', value: '9988', type: 1 },
            { name: 'Region', value: 'US', type: 0 },
          ],
        },
        {
          type: 2,
          name: 'Wi-Fi Backup Note',
          notes: 'synthetic recovery codes',
        },
      ],
    });

    const result = parseExternalImport(sample);
    expect(result.format).toBe('bitwarden-json');
    expect(result.entries).toHaveLength(2);
    expect(result.entries[0]).toMatchObject({
      title: 'GitHub Synthetic',
      username: 'dev@example.test',
      password: 'synthetic-password-1',
      url: 'https://github.com',
      additionalUrls: ['androidapp://com.github.android'],
      groupName: '工作账号',
      tags: ['favorite'],
    });
    expect(result.entries[0]!.customFields).toEqual([
      { key: 'RecoveryPin', value: '9988', protected: true },
      { key: 'Region', value: 'US', protected: false },
    ]);
    expect(result.entries[1]!.notes).toBe('synthetic recovery codes');
  });

  it('解析 Chrome CSV：正确处理 UTF-8 BOM、引号内逗号、转义双引号与换行备注', () => {
    const csv =
      '\uFEFFname,url,username,password,note\r\n' +
      'Example Bank,https://bank.example.test,alice@example.test,"p,a""s\ns","line1\nline2"\r\n' +
      ',,,,\r\n';
    const result = parseExternalImport(csv);
    expect(result.format).toBe('chrome-csv');
    expect(result.entries).toHaveLength(1);
    expect(result.skippedCount).toBe(1);
    expect(result.entries[0]).toMatchObject({
      title: 'Example Bank',
      url: 'https://bank.example.test',
      username: 'alice@example.test',
      password: 'p,a"s\ns',
      notes: 'line1\nline2',
    });
  });

  it('解析 KeePass 2.x XML 并拒绝恶意 XXE DOCTYPE 载荷', () => {
    const xml = `<?xml version="1.0" encoding="utf-8"?>
      <KeePassFile>
        <Root>
          <Group>
            <Name>Root</Name>
            <Group>
              <Name>Servers</Name>
              <Entry>
                <String><Key>Title</Key><Value>Prod SSH</Value></String>
                <String><Key>UserName</Key><Value>ops</Value></String>
                <String><Key>Password</Key><Value Protected="True">syn-pass</Value></String>
                <String><Key>URL</Key><Value>ssh://10.0.0.1</Value></String>
                <String><Key>Token</Key><Value Protected="True">tok-123</Value></String>
                <Tags>infra;prod</Tags>
              </Entry>
            </Group>
          </Group>
        </Root>
      </KeePassFile>`;
    const result = parseExternalImport(xml);
    expect(result.format).toBe('keepass-xml');
    expect(result.entries).toHaveLength(1);
    expect(result.entries[0]).toMatchObject({
      title: 'Prod SSH',
      groupName: 'Servers',
      tags: ['infra', 'prod'],
      customFields: [{ key: 'Token', value: 'tok-123', protected: true }],
    });

    const xxe = `<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><KeePassFile><Root><Group><Name>R</Name></Group></Root></KeePassFile>`;
    expect(() => parseExternalImport(xxe)).toThrow();
  });
});
