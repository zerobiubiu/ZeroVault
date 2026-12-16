import { describe, expect, it } from 'vitest';
import type { VaultEntrySummary } from '../../src/kdbx';
import { buildBaseEntryIndex, buildConflictEntryDiff } from '../../src/storage';

function entry(id: string, title: string, overrides: Partial<VaultEntrySummary> = {}): VaultEntrySummary {
  return {
    id,
    groupId: 'g1',
    groupPath: '根目录',
    title,
    username: 'alice@example.com',
    url: 'https://example.com',
    iconId: 0,
    tags: [],
    hasPassword: true,
    hasTotp: false,
    hasAttachments: false,
    expires: false,
    expiryTime: null,
    isExpired: false,
    recycled: false,
    createdAt: '2026-01-01T00:00:00Z',
    modifiedAt: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

describe('条目级冲突差异摘要', () => {
  it('准确识别本地新增/修改/删除与远端新增/修改/删除', () => {
    const local = [
      entry('same', '相同条目'),
      entry('local-added', '本地新增'),
      entry('modified', '并发修改', { username: 'local@example.com' }),
      entry('modified-remote', '远端改用户', { username: 'local@example.com' }),
    ];
    const remote = [
      entry('same', '相同条目'),
      entry('remote-added', '远端新增'),
      entry('modified', '并发修改', { username: 'remote@example.com' }),
      entry('modified-remote', '远端改用户', { username: 'remote@example.com' }),
      entry('only-local-deleted', '本地已删除'),
    ];
    const diff = buildConflictEntryDiff(local, remote);
    expect(diff.localAdded).toEqual(['本地新增']);
    expect(diff.localDeleted).toEqual(['远端新增', '本地已删除']);
    expect(diff.remoteAdded).toEqual(['远端新增', '本地已删除']);
    expect(diff.remoteDeleted).toEqual(['本地新增']);
    expect([...diff.localModified].sort()).toEqual(['并发修改', '远端改用户'].sort());
    expect([...diff.remoteModified].sort()).toEqual(['并发修改', '远端改用户'].sort());
    expect([...diff.concurrentModified].sort()).toEqual(['并发修改', '远端改用户'].sort());
  });

  it('完全一致时不输出任何差异项', () => {
    const a = [entry('1', 'GitHub'), entry('2', 'Gmail')];
    const diff = buildConflictEntryDiff(a, a);
    expect(diff.localAdded).toHaveLength(0);
    expect(diff.localModified).toHaveLength(0);
    expect(diff.localDeleted).toHaveLength(0);
    expect(diff.remoteAdded).toHaveLength(0);
    expect(diff.remoteModified).toHaveLength(0);
    expect(diff.remoteDeleted).toHaveLength(0);
    expect(diff.concurrentModified).toHaveLength(0);
  });

  it('提供三向基线与删除墓碑时，精确区分单侧新增/删除与单侧修改（零误导）', () => {
    const base = [
      entry('keep', '未改动'),
      entry('local-mod', '本地单侧改', { username: 'v0' }),
      entry('remote-mod', '远端单侧改', { username: 'v0' }),
      entry('both-mod', '双方并发改', { username: 'v0' }),
      entry('local-del', '本地已删'),
      entry('remote-del', '远端已删'),
    ];
    const baseIndex = buildBaseEntryIndex(base);

    const local = [
      entry('keep', '未改动'),
      entry('local-mod', '本地单侧改', { username: 'v1-local' }),
      entry('remote-mod', '远端单侧改', { username: 'v0' }),
      entry('both-mod', '双方并发改', { username: 'v1-local' }),
      entry('remote-del', '远端已删'),
      entry('local-new', '本地全新条目'),
    ];
    const remote = [
      entry('keep', '未改动'),
      entry('local-mod', '本地单侧改', { username: 'v0' }),
      entry('remote-mod', '远端单侧改', { username: 'v1-remote' }),
      entry('both-mod', '双方并发改', { username: 'v1-remote' }),
      entry('local-del', '本地已删'),
      entry('remote-new', '远端全新条目'),
    ];

    const diff = buildConflictEntryDiff(local, remote, {
      baseEntryIndex: baseIndex,
      localDeletedIds: new Set(['local-del']),
      remoteDeletedIds: new Set(['remote-del']),
    });
    expect(diff.localAdded).toEqual(['本地全新条目']);
    expect(diff.remoteAdded).toEqual(['远端全新条目']);
    expect(diff.localDeleted).toEqual(['本地已删']);
    expect(diff.remoteDeleted).toEqual(['远端已删']);
    expect(diff.localModified).toEqual(['本地单侧改', '双方并发改']);
    expect(diff.remoteModified).toEqual(['远端单侧改', '双方并发改']);
    expect(diff.concurrentModified).toEqual(['双方并发改']);
  });
});
