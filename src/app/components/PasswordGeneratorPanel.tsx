/**
 * 共享强密码与易记词组生成面板（PasswordGeneratorPanel）：
 * - 供主 Tab「生成器」与编辑页内嵌 GeneratorSheet 复用，统一读写持久化 generatorPrefs；
 * - 完整支持密码 / 词组 / PIN 三模式、场景快捷预设、分隔符、最后字符集锁定与分色强度评估。
 */
import React, { useCallback, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { Pressable, Text, View } from 'react-native';
import {
  DEFAULT_GENERATOR_PREFERENCES,
  PASSWORD_PRESETS,
  canDisableCharset,
  evaluatePassphraseStrength,
  generatePassphrase,
  generatePassword,
  generatePin,
  type GeneratorMode,
} from '../../security';
import { useTheme } from '../../theme';
import { useVaultCoordinator } from '../state/VaultCoordinator';
import { Icon } from './Icon';
import { PasswordText } from './PasswordText';
import { Button, FilterChip, SectionHeader, SegmentTabs, SurfaceCard, SwitchRow } from './Primitives';
import { SliderRow } from './SliderRow';
import { StrengthMeter } from './StrengthMeter';

function samePasswordOptions(
  a: typeof DEFAULT_GENERATOR_PREFERENCES.password,
  b: typeof DEFAULT_GENERATOR_PREFERENCES.password,
): boolean {
  return (
    a.length === b.length &&
    a.uppercase === b.uppercase &&
    a.lowercase === b.lowercase &&
    a.digits === b.digits &&
    a.symbols === b.symbols &&
    a.excludeAmbiguous === b.excludeAmbiguous
  );
}

export interface PasswordGeneratorPanelHandle {
  regenerate: () => void;
  getCurrentValue: () => string;
}

export interface PasswordGeneratorPanelProps {
  readonly variant: 'screen' | 'sheet';
  /** 仅 screen 模式：使用当前生成密码新建条目 */
  readonly onCreateEntryWithPassword?: (password: string) => void;
  /** 仅 sheet 模式：当生成值更新时同步给外部操作栏 */
  readonly onGeneratedChange?: (value: string) => void;
  /** 抽屉重新打开时递增此序号自动刷新一个新密码 */
  readonly refreshNonce?: number;
}

export const PasswordGeneratorPanel = React.forwardRef<PasswordGeneratorPanelHandle, PasswordGeneratorPanelProps>(
  function PasswordGeneratorPanel(
    { variant, onCreateEntryWithPassword, onGeneratedChange, refreshNonce },
    ref,
  ): React.JSX.Element {
    const { colors, spacing, radius, fontSize } = useTheme();
    const { crypto, copySensitive, generatorPrefs, updateGeneratorPrefs, haptic } = useVaultCoordinator();

    const [mode, setMode] = useState<GeneratorMode>(generatorPrefs.mode);
    const [pwdOpts, setPwdOpts] = useState(generatorPrefs.password);
    const [phraseOpts, setPhraseOpts] = useState(generatorPrefs.passphrase);
    const [pinLen, setPinLen] = useState(generatorPrefs.pinLength);
    const [generated, setGenerated] = useState('');
    const [copied, setCopied] = useState(false);
    const copiedTimerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
    const generatedRef = useRef('');
    generatedRef.current = generated;

    // 当另一入口修改了持久化偏好时保持同步
    useEffect(() => {
      setMode(generatorPrefs.mode);
      setPwdOpts(generatorPrefs.password);
      setPhraseOpts(generatorPrefs.passphrase);
      setPinLen(generatorPrefs.pinLength);
    }, [generatorPrefs]);

    useEffect(() => {
      return () => {
        clearTimeout(copiedTimerRef.current);
      };
    }, []);

    const regenerate = useCallback(() => {
      const next =
        mode === 'password'
          ? generatePassword(pwdOpts, crypto)
          : mode === 'passphrase'
            ? generatePassphrase(phraseOpts, crypto)
            : generatePin(pinLen, crypto);
      setGenerated(next);
      onGeneratedChange?.(next);
    }, [crypto, mode, onGeneratedChange, phraseOpts, pinLen, pwdOpts]);

    useEffect(() => {
      regenerate();
    }, [regenerate, refreshNonce]);

    useImperativeHandle(
      ref,
      () => ({
        regenerate: () => {
          regenerate();
          haptic('confirm');
        },
        getCurrentValue: () => generatedRef.current,
      }),
      [haptic, regenerate],
    );

    const persistMode = (nextMode: GeneratorMode) => {
      setMode(nextMode);
      updateGeneratorPrefs({ mode: nextMode }).catch(() => {});
    };

    const updatePwdOptions = (next: typeof pwdOpts) => {
      setPwdOpts(next);
      updateGeneratorPrefs({ password: next }).catch(() => {});
    };

    const updatePhraseOptions = (next: typeof phraseOpts) => {
      setPhraseOpts(next);
      updateGeneratorPrefs({ passphrase: next }).catch(() => {});
    };

    const updatePinLength = (next: number) => {
      setPinLen(next);
      updateGeneratorPrefs({ pinLength: next }).catch(() => {});
    };

    const passphraseReport = mode === 'passphrase' ? evaluatePassphraseStrength(phraseOpts) : undefined;
    const enabledCharsetCount = [pwdOpts.uppercase, pwdOpts.lowercase, pwdOpts.digits, pwdOpts.symbols].filter(
      Boolean,
    ).length;

    const handleCopy = () => {
      copySensitive(generated, '密码').catch(() => {});
      setCopied(true);
      clearTimeout(copiedTimerRef.current);
      copiedTimerRef.current = setTimeout(() => setCopied(false), 1500);
    };

    const isSheet = variant === 'sheet';

    return (
      <View style={{ gap: spacing['4'] }}>
        <SegmentTabs
          items={[
            { key: 'password' as GeneratorMode, label: '密码', icon: 'key' },
            { key: 'passphrase' as GeneratorMode, label: '词组', icon: 'file' },
            { key: 'pin' as GeneratorMode, label: 'PIN', icon: 'terminal' },
          ]}
          active={mode}
          onChange={persistMode}
        />

        <SurfaceCard accentTone={isSheet ? undefined : 'primary'} nested={isSheet}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="点按复制生成的密码"
            onPress={handleCopy}
            android_ripple={{ color: colors.ripple }}
            style={{
              backgroundColor: colors.surfaceSunken,
              borderRadius: radius.md,
              padding: isSheet ? spacing['3'] : spacing['4'],
              minHeight: isSheet ? 68 : 88,
              justifyContent: 'center',
            }}
          >
            <PasswordText
              value={generated}
              size={isSheet ? fontSize.lg : fontSize.xl}
              selectable
              style={{ lineHeight: isSheet ? 26 : 30 }}
            />
          </Pressable>

          <View style={{ marginTop: spacing['3'] }}>
            <StrengthMeter password={generated} overrideReport={passphraseReport} />
          </View>

          {!isSheet ? (
            <>
              <View style={{ flexDirection: 'row', gap: spacing['2'], marginTop: spacing['4'] }}>
                <Button
                  label={copied ? '已复制' : '复制密码'}
                  leftIcon={copied ? 'check' : 'copy'}
                  onPress={handleCopy}
                  style={{ flex: 1 }}
                />
                <Button
                  label="换一个"
                  variant="secondary"
                  leftIcon="refresh"
                  onPress={() => {
                    regenerate();
                    haptic('confirm');
                  }}
                />
              </View>

              {onCreateEntryWithPassword ? (
                <Button
                  label="用此密码新建条目"
                  variant="ghost"
                  rightIcon="chevron-right"
                  style={{ marginTop: spacing['2'] }}
                  onPress={() => onCreateEntryWithPassword(generated)}
                />
              ) : null}
            </>
          ) : null}
        </SurfaceCard>

        {mode === 'password' ? (
          <View>
            <SectionHeader title="快捷预设" />
            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
              {PASSWORD_PRESETS.map((preset) => (
                <FilterChip
                  key={preset.key}
                  label={preset.label}
                  selected={samePasswordOptions(pwdOpts, preset.options)}
                  showCheck
                  onPress={() => updatePwdOptions({ ...preset.options })}
                />
              ))}
            </View>
          </View>
        ) : null}

        <SurfaceCard nested={isSheet}>
          <SectionHeader title="参数" />
          {mode === 'password' ? (
            <>
              <SliderRow
                label="长度"
                value={pwdOpts.length}
                min={8}
                max={64}
                suffix=" 位"
                onChange={(length) => updatePwdOptions({ ...pwdOpts, length })}
              />
              <SwitchRow
                label="大写 (A-Z)"
                value={pwdOpts.uppercase}
                disabled={!canDisableCharset(pwdOpts, 'uppercase')}
                onValueChange={(uppercase) => updatePwdOptions({ ...pwdOpts, uppercase })}
                topDivider
              />
              <SwitchRow
                label="小写 (a-z)"
                value={pwdOpts.lowercase}
                disabled={!canDisableCharset(pwdOpts, 'lowercase')}
                onValueChange={(lowercase) => updatePwdOptions({ ...pwdOpts, lowercase })}
                topDivider
              />
              <SwitchRow
                label="数字 (0-9)"
                value={pwdOpts.digits}
                disabled={!canDisableCharset(pwdOpts, 'digits')}
                onValueChange={(digits) => updatePwdOptions({ ...pwdOpts, digits })}
                topDivider
              />
              <SwitchRow
                label="符号 (!@#$%…)"
                value={pwdOpts.symbols}
                disabled={!canDisableCharset(pwdOpts, 'symbols')}
                onValueChange={(symbols) => updatePwdOptions({ ...pwdOpts, symbols })}
                topDivider
              />
              <SwitchRow
                label="排除易混淆字符 (0 O o 1 l I |)"
                value={pwdOpts.excludeAmbiguous}
                onValueChange={(excludeAmbiguous) => updatePwdOptions({ ...pwdOpts, excludeAmbiguous })}
                topDivider
              />
              {enabledCharsetCount === 1 ? (
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'], marginTop: spacing['2'] }}>
                  <Icon name="info" size={16} color={colors.textMuted} />
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                    至少保留一种字符类型
                  </Text>
                </View>
              ) : null}
            </>
          ) : null}

          {mode === 'passphrase' ? (
            <>
              <SliderRow
                label="词数"
                value={phraseOpts.wordCount}
                min={3}
                max={10}
                onChange={(wordCount) => updatePhraseOptions({ ...phraseOpts, wordCount })}
              />
              <SwitchRow
                label="首字母大写"
                value={phraseOpts.capitalize}
                onValueChange={(capitalize) => updatePhraseOptions({ ...phraseOpts, capitalize })}
                topDivider
              />
              <SwitchRow
                label="包含数字"
                value={phraseOpts.includeNumber}
                onValueChange={(includeNumber) => updatePhraseOptions({ ...phraseOpts, includeNumber })}
                topDivider
              />
              <View style={{ paddingTop: spacing['3'], borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SectionHeader title="分隔符" />
                <SegmentTabs
                  items={[
                    { key: '-', label: '-' },
                    { key: '.', label: '.' },
                    { key: '_', label: '_' },
                    { key: ' ', label: '空格' },
                  ]}
                  active={phraseOpts.separator}
                  onChange={(separator) => updatePhraseOptions({ ...phraseOpts, separator })}
                />
              </View>
            </>
          ) : null}

          {mode === 'pin' ? (
            <SliderRow
              label="位数"
              value={pinLen}
              min={4}
              max={16}
              suffix=" 位"
              onChange={updatePinLength}
            />
          ) : null}
        </SurfaceCard>
      </View>
    );
  },
);
