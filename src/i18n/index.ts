/**
 * ZeroVault 轻量级国际化词条体系（纯 TypeScript，零外部依赖）：
 * 支持简体中文（zh-CN，默认）与英文（en）核心导航与常用交互文案。
 */
export type AppLanguage = 'zh-CN' | 'en';

export const MESSAGES = {
  'zh-CN': {
    'tab.vault': '密码库',
    'tab.generator': '生成器',
    'tab.settings': '设置',
    'common.cancel': '取消',
    'common.confirm': '确认',
    'common.save': '保存',
    'common.close': '关闭',
    'common.back': '返回',
    'common.edit': '编辑',
    'common.delete': '删除',
    'common.copy': '复制',
    'common.search': '搜索',
    'vault.lock': '锁定密码库',
    'vault.create': '新建',
    'vault.all': '全部',
    'vault.favorites': '收藏',
    'vault.totpLive': '2FA 实时',
    'vault.groups': '分组',
    'vault.tags': '标签',
    'vault.sort': '排序',
    'vault.localFile': '本地文件',
    'vault.readOnlyBadge': '只读模式',
    'settings.title': '设置',
    'settings.language': '界面语言',
    'settings.lockOnScreenOff': '熄屏 / 锁屏立即锁定',
    'settings.readOnlyMode': '只读防误改模式',
    'settings.importExport': '数据导入与合并',
    'settings.safBackups': '本地写前自动备份',
    'settings.trustedBrowsers': '自定义受信任浏览器',
  },
  en: {
    'tab.vault': 'Vault',
    'tab.generator': 'Generator',
    'tab.settings': 'Settings',
    'common.cancel': 'Cancel',
    'common.confirm': 'Confirm',
    'common.save': 'Save',
    'common.close': 'Close',
    'common.back': 'Back',
    'common.edit': 'Edit',
    'common.delete': 'Delete',
    'common.copy': 'Copy',
    'common.search': 'Search',
    'vault.lock': 'Lock Vault',
    'vault.create': 'New',
    'vault.all': 'All',
    'vault.favorites': 'Favorites',
    'vault.totpLive': 'Live 2FA',
    'vault.groups': 'Groups',
    'vault.tags': 'Tags',
    'vault.sort': 'Sort',
    'vault.localFile': 'Local file',
    'vault.readOnlyBadge': 'Read-only',
    'settings.title': 'Settings',
    'settings.language': 'Language',
    'settings.lockOnScreenOff': 'Lock immediately when screen turns off',
    'settings.readOnlyMode': 'Read-only mode',
    'settings.importExport': 'Import & Merge Data',
    'settings.safBackups': 'Automatic Pre-Write Backups',
    'settings.trustedBrowsers': 'Custom Trusted Browsers',
  },
} as const;

export type MessageKey = keyof (typeof MESSAGES)['zh-CN'];

export function t(key: MessageKey, lang: AppLanguage = 'zh-CN'): string {
  return MESSAGES[lang]?.[key] ?? MESSAGES['zh-CN'][key];
}
