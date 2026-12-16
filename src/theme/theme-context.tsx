import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { useColorScheme } from 'react-native';
import {
  avatarPaletteDark,
  avatarPaletteLight,
  darkColors,
  lightColors,
  primitiveTokens,
  type AvatarSwatch,
  type ThemeColors,
  type ThemeMode,
} from './tokens';

export interface ThemeContextValue {
  readonly mode: ThemeMode;
  readonly isDark: boolean;
  readonly colors: ThemeColors;
  readonly avatarPalette: readonly AvatarSwatch[];
  readonly spacing: typeof primitiveTokens.spacing;
  readonly radius: typeof primitiveTokens.radius;
  readonly fontSize: typeof primitiveTokens.fontSize;
  readonly fontWeight: typeof primitiveTokens.fontWeight;
  readonly lineHeight: typeof primitiveTokens.lineHeight;
  readonly borderWidth: typeof primitiveTokens.borderWidth;
  readonly opacity: typeof primitiveTokens.opacity;
  readonly elevation: typeof primitiveTokens.elevation;
  readonly zIndex: typeof primitiveTokens.zIndex;
  readonly setMode: (next: ThemeMode) => void;
}

const ThemeContext = createContext<ThemeContextValue | null>(null);

export function ThemeProvider({
  children,
  initialMode = 'system',
  onModeChange,
}: {
  readonly children: React.ReactNode;
  readonly initialMode?: ThemeMode;
  readonly onModeChange?: (next: ThemeMode) => void;
}): React.JSX.Element {
  const systemScheme = useColorScheme();
  const [mode, setModeState] = useState<ThemeMode>(initialMode);

  useEffect(() => {
    setModeState(initialMode);
  }, [initialMode]);

  const setMode = useCallback(
    (next: ThemeMode) => {
      setModeState(next);
      onModeChange?.(next);
    },
    [onModeChange],
  );

  const value = useMemo<ThemeContextValue>(() => {
    const isDark = mode === 'dark' || (mode === 'system' && systemScheme === 'dark');
    return {
      mode,
      isDark,
      colors: isDark ? darkColors : lightColors,
      avatarPalette: isDark ? avatarPaletteDark : avatarPaletteLight,
      spacing: primitiveTokens.spacing,
      radius: primitiveTokens.radius,
      fontSize: primitiveTokens.fontSize,
      fontWeight: primitiveTokens.fontWeight,
      lineHeight: primitiveTokens.lineHeight,
      borderWidth: primitiveTokens.borderWidth,
      opacity: primitiveTokens.opacity,
      elevation: primitiveTokens.elevation,
      zIndex: primitiveTokens.zIndex,
      setMode,
    };
  }, [mode, setMode, systemScheme]);

  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>;
}

export function useTheme(): ThemeContextValue {
  const ctx = useContext(ThemeContext);
  if (!ctx) {
    throw new Error('useTheme 必须在 ThemeProvider 内使用。');
  }
  return ctx;
}
