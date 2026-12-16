export * from './types';
export { buildBaseEntryIndex, buildConflictEntryDiff, type ConflictDiffContext } from './conflict-diff';
export { isStrongEtag, normalizeWebDavUrl, parseEtagHeader, WebDavClient, type WebDavDownloadResult, type WebDavRequestOptions } from './webdav';
export {
  hashBytes,
  pullWebDavVault,
  pushWebDavVault,
  resolveWebDavConflict,
  type PullOutcome,
  type PushOutcome,
} from './sync-engine';
export { createMemoryStoreDeps, VaultProfileStore, type ProfileStoreDeps } from './profile-store';
