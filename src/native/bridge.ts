/**
 * React Native 原生模块桥接封装。
 * 缓存解析结果避免重复 require；在 Node/Vitest 环境中自动识别无 React Native 宿主。
 */
import type {
  BiometricCapability,
  NativeBiometricBridge,
  NativeCryptoBridge,
  NativeQrBridge,
  NativeStorageBridge,
  NativeWebDavBridge,
} from './types';

interface NativeModulesMap {
  ZeroVaultCrypto?: NativeCryptoBridge;
  ZeroVaultBiometric?: NativeBiometricBridge;
  ZeroVaultStorage?: NativeStorageBridge;
  ZeroVaultWebDav?: NativeWebDavBridge;
  ZeroVaultQr?: NativeQrBridge;
}

let cachedModules: NativeModulesMap | null = null;
let isReactNativeHost = false;

function resolveNativeModules(): NativeModulesMap {
  if (cachedModules !== null) return cachedModules;
  try {
    // 延迟按需读取，避免在纯 Node Vitest 单元测试中引入 react-native 宿主代码报错
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const rn = require('react-native') as { NativeModules?: NativeModulesMap; Platform?: { OS?: string } };
    if (rn && rn.Platform && (rn.Platform.OS === 'android' || rn.Platform.OS === 'ios')) {
      isReactNativeHost = true;
    }
    cachedModules = rn.NativeModules ?? {};
    return cachedModules;
  } catch {
    cachedModules = {};
    return cachedModules;
  }
}

export function isAndroidNativeHost(): boolean {
  resolveNativeModules();
  return isReactNativeHost;
}

export function getNativeCrypto(): NativeCryptoBridge | null {
  return resolveNativeModules().ZeroVaultCrypto ?? null;
}

export function getNativeBiometric(): NativeBiometricBridge | null {
  return resolveNativeModules().ZeroVaultBiometric ?? null;
}

export function getNativeStorage(): NativeStorageBridge | null {
  return resolveNativeModules().ZeroVaultStorage ?? null;
}

export function getNativeWebDav(): NativeWebDavBridge | null {
  return resolveNativeModules().ZeroVaultWebDav ?? null;
}

export function getNativeQr(): NativeQrBridge | null {
  return resolveNativeModules().ZeroVaultQr ?? null;
}

export async function queryBiometricCapability(): Promise<BiometricCapability> {
  const mod = getNativeBiometric();
  if (!mod) {
    return {
      available: false,
      hardwarePresent: false,
      enrolled: false,
      strongBoxSupported: false,
      statusCode: -1,
    };
  }
  return mod.getCapability();
}
