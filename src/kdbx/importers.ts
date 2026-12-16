/**
 * ZeroVault 自主外部数据迁移导入解析器（纯 TypeScript，零第三方库依赖）：
 * 支持 Bitwarden JSON、Chrome / Edge / 通用 CSV（RFC 4180）与 KeePass 2.x XML（复用防 XXE XML 解析器）。
 */
import { childElements, firstChildElement, getChildText, parseSafeXml, type XmlElement } from './xml';

export type ImportSourceFormat = 'bitwarden-json' | 'chrome-csv' | 'generic-csv' | 'keepass-xml';

export interface ImportedEntryDraft {
  readonly title: string;
  readonly username: string;
  readonly password: string;
  readonly url: string;
  readonly additionalUrls?: readonly string[];
  readonly notes?: string;
  readonly totpUri?: string;
  readonly groupName?: string;
  readonly tags?: readonly string[];
  readonly customFields?: readonly { readonly key: string; readonly value: string; readonly protected: boolean }[];
}

export interface ImportParseResult {
  readonly format: ImportSourceFormat;
  readonly entries: readonly ImportedEntryDraft[];
  readonly skippedCount: number;
  readonly warnings: readonly string[];
}

const STANDARD_XML_KEYS = new Set(['Title', 'UserName', 'Password', 'URL', 'Notes', 'otp']);

/** RFC 4180 CSV 解析器（完整处理引号包裹、"" 转义、字段内换行与 CRLF） */
export function parseCsvRows(input: string): string[][] {
  const clean = input.replace(/^\uFEFF/, '');
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let inQuotes = false;

  for (let i = 0; i < clean.length; i += 1) {
    const ch = clean[i]!;
    if (inQuotes) {
      if (ch === '"') {
        if (clean[i + 1] === '"') {
          cell += '"';
          i += 1;
        } else {
          inQuotes = false;
        }
      } else {
        cell += ch;
      }
      continue;
    }

    if (ch === '"') {
      inQuotes = true;
    } else if (ch === ',') {
      row.push(cell);
      cell = '';
    } else if (ch === '\r') {
      if (clean[i + 1] === '\n') i += 1;
      row.push(cell);
      rows.push(row);
      row = [];
      cell = '';
    } else if (ch === '\n') {
      row.push(cell);
      rows.push(row);
      row = [];
      cell = '';
    } else {
      cell += ch;
    }
  }

  if (cell.length > 0 || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }
  return rows;
}

function parseBitwardenJson(raw: string): ImportParseResult {
  const warnings: string[] = [];
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch (err) {
    throw new Error(`Bitwarden JSON 解析失败：${err instanceof Error ? err.message : String(err)}`);
  }
  if (!parsed || typeof parsed !== 'object' || !Array.isArray((parsed as { items?: unknown }).items)) {
    throw new Error('无效的 Bitwarden JSON 格式：缺少 items 数组。');
  }
  const doc = parsed as {
    folders?: Array<{ id?: string; name?: string }>;
    items: Array<Record<string, unknown>>;
  };
  const folderMap = new Map<string, string>();
  for (const f of doc.folders ?? []) {
    if (f?.id && f?.name) folderMap.set(String(f.id), String(f.name));
  }

  const entries: ImportedEntryDraft[] = [];
  let skippedCount = 0;

  for (const item of doc.items) {
    const typeNum = Number(item.type ?? 1);
    const title = String(item.name ?? '').trim() || '未命名条目';
    const notes = typeof item.notes === 'string' ? item.notes : undefined;
    const groupName = typeof item.folderId === 'string' ? folderMap.get(item.folderId) : undefined;
    const tags = item.favorite === true ? ['favorite'] : undefined;

    const customFields: Array<{ key: string; value: string; protected: boolean }> = [];
    if (Array.isArray(item.fields)) {
      for (const f of item.fields as Array<{ name?: unknown; value?: unknown; type?: unknown }>) {
        const key = String(f?.name ?? '').trim();
        if (!key) continue;
        customFields.push({
          key,
          value: String(f?.value ?? ''),
          protected: Number(f?.type) === 1,
        });
      }
    }

    if (typeNum === 1 && item.login && typeof item.login === 'object') {
      const login = item.login as {
        username?: unknown;
        password?: unknown;
        totp?: unknown;
        uris?: Array<{ uri?: unknown }>;
      };
      const uris = (Array.isArray(login.uris) ? login.uris : [])
        .map((u) => String(u?.uri ?? '').trim())
        .filter(Boolean);
      entries.push({
        title,
        username: String(login.username ?? ''),
        password: String(login.password ?? ''),
        url: uris[0] ?? '',
        additionalUrls: uris.length > 1 ? uris.slice(1) : undefined,
        notes,
        totpUri: typeof login.totp === 'string' && login.totp.trim() ? login.totp.trim() : undefined,
        groupName,
        tags,
        customFields: customFields.length > 0 ? customFields : undefined,
      });
    } else if (typeNum === 2) {
      entries.push({
        title,
        username: '',
        password: '',
        url: '',
        notes,
        groupName,
        tags,
        customFields: customFields.length > 0 ? customFields : undefined,
      });
    } else {
      skippedCount += 1;
      warnings.push(`跳过暂不支持的 Bitwarden 条目类型 (${typeNum})：${title}`);
    }
  }

  return { format: 'bitwarden-json', entries, skippedCount, warnings };
}

function parseCsvImport(raw: string, hint: 'chrome-csv' | 'generic-csv' | 'auto'): ImportParseResult {
  const rows = parseCsvRows(raw);
  if (rows.length < 2) {
    return { format: hint === 'chrome-csv' ? 'chrome-csv' : 'generic-csv', entries: [], skippedCount: 0, warnings: ['CSV 文件缺少数据行。'] };
  }

  const headers = rows[0]!.map((h) => h.trim().toLowerCase());
  const findCol = (aliases: readonly string[]): number => headers.findIndex((h) => aliases.includes(h));

  const titleCol = findCol(['name', 'title', 'account', 'service', 'site', '标题', '名称']);
  const urlCol = findCol(['url', 'website', 'login_uri', 'uri', 'origin_url', '网址']);
  const userCol = findCol(['username', 'login_username', 'email', 'user', '用户名', '账号']);
  const passCol = findCol(['password', 'login_password', 'pass', '密码']);
  const noteCol = findCol(['note', 'notes', 'extra', 'comment', '备注']);
  const totpCol = findCol(['totp', 'login_totp', 'otp', '2fa']);
  const groupCol = findCol(['group', 'folder', 'grouping', 'category', '分组']);
  const tagsCol = findCol(['tags', 'tag', '标签']);

  const isChrome =
    hint === 'chrome-csv' ||
    (headers.includes('name') && headers.includes('url') && headers.includes('username') && headers.includes('password'));

  const entries: ImportedEntryDraft[] = [];
  let skippedCount = 0;

  for (let r = 1; r < rows.length; r += 1) {
    const cols = rows[r]!;
    if (cols.every((c) => c.trim().length === 0)) {
      skippedCount += 1;
      continue;
    }
    const get = (idx: number): string => (idx >= 0 && idx < cols.length ? cols[idx]!.trim() : '');
    const getRaw = (idx: number): string => (idx >= 0 && idx < cols.length ? cols[idx]! : '');
    const url = get(urlCol);
    const username = get(userCol);
    const password = getRaw(passCol);
    const title = get(titleCol) || url.replace(/^https?:\/\//i, '').split('/')[0] || username || '未命名条目';
    const notes = getRaw(noteCol).trim() || undefined;
    const totpUri = get(totpCol) || undefined;
    const groupName = get(groupCol) || undefined;
    const tagsRaw = get(tagsCol);
    const tags = tagsRaw
      ? tagsRaw
          .split(/[,;，；]+/)
          .map((t) => t.trim())
          .filter(Boolean)
      : undefined;

    if (!title && !username && !password && !url) {
      skippedCount += 1;
      continue;
    }

    entries.push({
      title,
      username,
      password,
      url,
      notes,
      totpUri,
      groupName,
      tags: tags && tags.length > 0 ? tags : undefined,
    });
  }

  return {
    format: isChrome ? 'chrome-csv' : 'generic-csv',
    entries,
    skippedCount,
    warnings: [],
  };
}

function parseKeePassXml(raw: string): ImportParseResult {
  const doc = parseSafeXml(raw);
  const rootEl = firstChildElement(doc.documentElement!, 'Root');
  const rootGroup = rootEl ? firstChildElement(rootEl, 'Group') : null;
  if (!rootGroup) {
    throw new Error('无效的 KeePass XML：缺少 Root/Group 结构。');
  }

  const entries: ImportedEntryDraft[] = [];
  const walk = (groupEl: XmlElement, pathPrefix: string) => {
    const gName = getChildText(groupEl, 'Name').trim();
    const curPath = pathPrefix ? `${pathPrefix}/${gName}` : gName;

    for (const entryEl of childElements(groupEl, 'Entry')) {
      let title = '';
      let username = '';
      let password = '';
      let url = '';
      let notes = '';
      let totpUri = '';
      const additionalUrls: string[] = [];
      const customFields: Array<{ key: string; value: string; protected: boolean }> = [];

      for (const strEl of childElements(entryEl, 'String')) {
        const key = getChildText(strEl, 'Key').trim();
        const valEl = firstChildElement(strEl, 'Value');
        const val = valEl?.textContent ?? '';
        const isProt = valEl?.getAttribute('Protected')?.toLowerCase() === 'true';
        if (!key) continue;
        if (key === 'Title') title = val;
        else if (key === 'UserName') username = val;
        else if (key === 'Password') password = val;
        else if (key === 'URL') url = val;
        else if (key === 'Notes') notes = val;
        else if (key === 'otp') totpUri = val.trim();
        else if (/^(KP2A_URL(_\d+)?|URL_\d+)$/i.test(key) && val.trim()) {
          additionalUrls.push(val.trim());
        } else if (!STANDARD_XML_KEYS.has(key)) {
          customFields.push({ key, value: val, protected: isProt });
        }
      }

      const tagsRaw = getChildText(entryEl, 'Tags').trim();
      const tags = tagsRaw
        ? tagsRaw
            .split(/[,;]+/)
            .map((t) => t.trim())
            .filter(Boolean)
        : undefined;

      entries.push({
        title: title.trim() || '未命名条目',
        username,
        password,
        url,
        additionalUrls: additionalUrls.length > 0 ? additionalUrls : undefined,
        notes: notes || undefined,
        totpUri: totpUri || undefined,
        groupName: pathPrefix ? gName : undefined,
        tags: tags && tags.length > 0 ? tags : undefined,
        customFields: customFields.length > 0 ? customFields : undefined,
      });
    }

    for (const sub of childElements(groupEl, 'Group')) {
      walk(sub, curPath);
    }
  };

  walk(rootGroup, '');
  return { format: 'keepass-xml', entries, skippedCount: 0, warnings: [] };
}

/** 自动识别并解析外部密码管理器导出文本（Bitwarden JSON / Chrome & 通用 CSV / KeePass XML） */
export function parseExternalImport(
  content: string,
  formatHint: ImportSourceFormat | 'auto' = 'auto',
): ImportParseResult {
  const trimmed = content.replace(/^\uFEFF/, '').trim();
  if (!trimmed) {
    throw new Error('导入文件内容为空。');
  }

  if (formatHint === 'bitwarden-json') return parseBitwardenJson(trimmed);
  if (formatHint === 'keepass-xml') return parseKeePassXml(trimmed);
  if (formatHint === 'chrome-csv' || formatHint === 'generic-csv') {
    return parseCsvImport(trimmed, formatHint);
  }

  if (trimmed.startsWith('{')) return parseBitwardenJson(trimmed);
  if (trimmed.startsWith('<')) return parseKeePassXml(trimmed);
  return parseCsvImport(trimmed, 'auto');
}
