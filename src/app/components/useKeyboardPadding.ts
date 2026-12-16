/**
 * 统一跨平台软键盘底部留白 Hook：
 * 在 Android Edge-to-Edge + adjustResize 环境下，为 ScrollView / BottomSheet 提供稳定一致的键盘避让高度，
 * 避免 KeyboardAvoidingView behavior="height" 在部分机型上产生双重压缩或收起后残留空白。
 */
import { useEffect, useState } from 'react';
import { Keyboard, Platform } from 'react-native';

export function useKeyboardPadding(extraOffset = 0): number {
  const [keyboardHeight, setKeyboardHeight] = useState(0);

  useEffect(() => {
    const showEvent = Platform.OS === 'ios' ? 'keyboardWillShow' : 'keyboardDidShow';
    const hideEvent = Platform.OS === 'ios' ? 'keyboardWillHide' : 'keyboardDidHide';
    const showSub = Keyboard.addListener(showEvent, (e) => {
      const h = e.endCoordinates?.height ?? 0;
      setKeyboardHeight(h > 0 ? Math.max(0, h + extraOffset) : 0);
    });
    const hideSub = Keyboard.addListener(hideEvent, () => {
      setKeyboardHeight(0);
    });
    return () => {
      showSub.remove();
      hideSub.remove();
    };
  }, [extraOffset]);

  return keyboardHeight;
}
