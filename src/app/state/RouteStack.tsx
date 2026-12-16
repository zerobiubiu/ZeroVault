/**
 * ZeroVault 统一导航路由栈与返回守卫：
 * - 所有二级页与内嵌浏览器统一压栈，Android 物理返回键 / 预测性侧滑始终优先交给栈顶；
 * - 屏幕可通过 useBackGuard 注册脏状态离开防呆等拦截逻辑；
 * - 锁库时整体重置，避免恢复已锁定会话的敏感页面。
 */
import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';

export interface EditorPrefill {
  readonly title?: string;
  readonly username?: string;
  readonly password?: string;
  readonly url?: string;
}

export type AppRoute =
  | {
      readonly kind: 'source-setup';
      readonly initialTab?: 'webdav' | 'local' | 'create';
      readonly editProfileId?: string;
      readonly prefillLocalUri?: { readonly uri: string; readonly displayName: string };
    }
  | { readonly kind: 'detail'; readonly entryId: string }
  | { readonly kind: 'editor'; readonly entryId?: string; readonly prefill?: EditorPrefill }
  | { readonly kind: 'conflict' }
  | { readonly kind: 'group-manager' }
  | { readonly kind: 'large-type'; readonly entryId: string }
  | { readonly kind: 'change-password' }
  | { readonly kind: 'crypto-settings' }
  | { readonly kind: 'diagnostics' };

interface GuardEntry {
  readonly id: symbol;
  readonly handler: () => boolean;
}

interface RouteStackValue {
  readonly stack: readonly AppRoute[];
  readonly top: AppRoute | null;
  push: (route: AppRoute) => void;
  pop: () => void;
  replace: (route: AppRoute) => void;
  reset: () => void;
  registerGuard: (id: symbol, handler: (() => boolean) | null) => void;
  /** 从栈顶向下依次询问守卫；返回 true 表示返回事件已被业务拦截 */
  runGuards: () => boolean;
}

const RouteStackContext = createContext<RouteStackValue | null>(null);

export function RouteStackProvider({ children }: { readonly children: React.ReactNode }): React.JSX.Element {
  const [stack, setStack] = useState<AppRoute[]>([]);
  const guardsRef = useRef<GuardEntry[]>([]);

  const push = useCallback((route: AppRoute) => {
    setStack((prev) => [...prev, route]);
  }, []);

  const pop = useCallback(() => {
    setStack((prev) => (prev.length === 0 ? prev : prev.slice(0, -1)));
  }, []);

  const replace = useCallback((route: AppRoute) => {
    setStack((prev) => (prev.length === 0 ? [route] : [...prev.slice(0, -1), route]));
  }, []);

  const reset = useCallback(() => {
    setStack((prev) => (prev.length === 0 ? prev : []));
  }, []);

  const registerGuard = useCallback((id: symbol, handler: (() => boolean) | null) => {
    guardsRef.current = guardsRef.current.filter((item) => item.id !== id);
    if (handler) {
      guardsRef.current = [...guardsRef.current, { id, handler }];
    }
  }, []);

  const runGuards = useCallback((): boolean => {
    for (let i = guardsRef.current.length - 1; i >= 0; i--) {
      const guard = guardsRef.current[i];
      if (!guard) continue;
      try {
        if (guard.handler()) return true;
      } catch {
        // 守卫异常时继续向下传播，避免吞掉返回键
      }
    }
    return false;
  }, []);

  const value = useMemo<RouteStackValue>(
    () => ({
      stack,
      top: stack.length > 0 ? stack[stack.length - 1]! : null,
      push,
      pop,
      replace,
      reset,
      registerGuard,
      runGuards,
    }),
    [pop, push, registerGuard, replace, reset, runGuards, stack],
  );

  return <RouteStackContext.Provider value={value}>{children}</RouteStackContext.Provider>;
}

export function useRouteStack(): RouteStackValue {
  const ctx = useContext(RouteStackContext);
  if (!ctx) throw new Error('useRouteStack 必须在 RouteStackProvider 内使用。');
  return ctx;
}

/**
 * 注册当前屏幕的返回拦截（例如编辑页未保存脏数据）。
 * 仅当处理器返回 true 时表示已消费返回事件（例如弹出了确认抽屉）。
 */
export function useBackGuard(handler: () => boolean): void {
  const { registerGuard } = useRouteStack();
  const handlerRef = useRef(handler);
  handlerRef.current = handler;

  useEffect(() => {
    const id = Symbol('back-guard');
    registerGuard(id, () => handlerRef.current());
    return () => registerGuard(id, null);
  }, [registerGuard]);
}
