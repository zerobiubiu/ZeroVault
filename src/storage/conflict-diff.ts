/**
 * 条目级冲突差异纯函数（仅输出标题与数量，绝不含任何明文凭据）：
 * 支持基于上次同步基线（baseEntryIndex）与 KDBX <DeletedObjects> 墓碑的真三向差异计算，
 * 准确区分「本端新增 vs 对端删除」「单侧修改 vs 双方并发修改」，无基线时安全回退两向比对。
 */
import type { VaultEntrySummary } from '../kdbx';
import type { ConflictEntryDiff } from './types';

function entryFingerprint(entry: VaultEntrySummary): string {
  return JSON.stringify({
    groupId: entry.groupId,
    title: entry.title,
    username: entry.username,
    url: entry.url,
    iconId: entry.iconId,
    tags: entry.tags,
    hasPassword: entry.hasPassword,
    hasTotp: entry.hasTotp,
    hasAttachments: entry.hasAttachments,
    expires: entry.expires,
    expiryTime: entry.expiryTime,
    recycled: entry.recycled,
    modifiedAt: entry.modifiedAt,
  });
}

/** 生成不含任何明文凭据的无密条目基线索引（供持久保存至 VaultSyncMeta.baseEntryIndex） */
export function buildBaseEntryIndex(entries: readonly VaultEntrySummary[]): Record<string, string> {
  const index: Record<string, string> = {};
  for (const e of entries) {
    index[e.id] = entryFingerprint(e);
  }
  return index;
}

export interface ConflictDiffContext {
  readonly baseEntryIndex?: Readonly<Record<string, string>>;
  readonly localDeletedIds?: ReadonlySet<string>;
  readonly remoteDeletedIds?: ReadonlySet<string>;
}

export function buildConflictEntryDiff(
  localEntries: readonly VaultEntrySummary[],
  remoteEntries: readonly VaultEntrySummary[],
  context?: ConflictDiffContext,
): ConflictEntryDiff {
  const localMap = new Map(localEntries.map((e) => [e.id, e]));
  const remoteMap = new Map(remoteEntries.map((e) => [e.id, e]));
  const baseIndex = context?.baseEntryIndex;
  const localDeleted = context?.localDeletedIds;
  const remoteDeleted = context?.remoteDeletedIds;
  const hasBase = Boolean(baseIndex && Object.keys(baseIndex).length > 0);

  const localAdded: string[] = [];
  const localModified: string[] = [];
  const localDeletedList: string[] = [];
  const remoteAdded: string[] = [];
  const remoteModified: string[] = [];
  const remoteDeletedList: string[] = [];
  const concurrentModified: string[] = [];

  for (const [id, local] of localMap) {
    const remote = remoteMap.get(id);
    const localFp = entryFingerprint(local);
    const title = local.title || '未命名条目';

    if (!remote) {
      const existedInBase = hasBase && baseIndex![id] !== undefined;
      if (remoteDeleted?.has(id) || existedInBase) {
        remoteDeletedList.push(title);
      } else {
        localAdded.push(title);
        if (!hasBase && !remoteDeleted) {
          remoteDeletedList.push(title);
        }
      }
      continue;
    }

    const remoteFp = entryFingerprint(remote);
    if (localFp !== remoteFp) {
      if (hasBase && baseIndex![id] !== undefined) {
        const baseFp = baseIndex![id];
        const lChanged = localFp !== baseFp;
        const rChanged = remoteFp !== baseFp;
        if (lChanged && rChanged) {
          localModified.push(title);
          remoteModified.push(remote.title || '未命名条目');
          concurrentModified.push(title);
        } else if (lChanged) {
          localModified.push(title);
        } else if (rChanged) {
          remoteModified.push(remote.title || '未命名条目');
        }
      } else {
        localModified.push(title);
        remoteModified.push(remote.title || '未命名条目');
        concurrentModified.push(title);
      }
    }
  }

  for (const [id, remote] of remoteMap) {
    if (localMap.has(id)) continue;
    const title = remote.title || '未命名条目';
    const existedInBase = hasBase && baseIndex![id] !== undefined;
    if (localDeleted?.has(id) || existedInBase) {
      localDeletedList.push(title);
    } else {
      remoteAdded.push(title);
      if (!hasBase && !localDeleted) {
        localDeletedList.push(title);
      }
    }
  }

  return {
    localAdded,
    localModified,
    localDeleted: localDeletedList,
    remoteAdded,
    remoteModified,
    remoteDeleted: remoteDeletedList,
    concurrentModified,
  };
}
