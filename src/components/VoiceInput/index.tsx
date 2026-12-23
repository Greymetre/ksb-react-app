import React, { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, StyleSheet, View } from 'react-native';
import Svg, { Path } from 'react-native-svg';
import Toast from 'react-native-toast-message';
import { createMMKV } from 'react-native-mmkv';
import AppText from '../AppText/AppText';
import { colors } from '../../utils/Colors';
import { rw } from '../../utils/responsive';
import { isVoiceTypingSupported, listen, stopListening, VoiceLanguage } from '../../services/speechToText';

const storage = createMMKV({ id: 'voice-input-storage' });
const LANGUAGE_KEY = 'voice_input_language_v1';

const LANGUAGES: { value: VoiceLanguage; label: string }[] = [
  { value: 'en-IN', label: 'English' },
  { value: 'hi-IN', label: 'Hindi' },
];

const MicIcon = ({ color }: { color: string }) => (
  <Svg width={22} height={22} viewBox="0 0 24 24" fill="none">
    <Path d="M12 15a3 3 0 0 0 3-3V6a3 3 0 1 0-6 0v6a3 3 0 0 0 3 3Z" fill={color} />
    <Path d="M18 11.5a6 6 0 0 1-12 0M12 17.5V21M8.5 21h7" stroke={color} strokeWidth={1.8} strokeLinecap="round" />
  </Svg>
);

/** Language choice (remembered) for the mic. English also covers Hinglish in Roman letters. */
export const VoiceLanguageToggle = ({ value, onChange }: { value: VoiceLanguage; onChange: (value: VoiceLanguage) => void }) => (
  <View style={styles.toggle}>
    {LANGUAGES.map(item => {
      const active = item.value === value;
      return (
        <Pressable key={item.value} onPress={() => onChange(item.value)} style={[styles.toggleItem, active && styles.toggleItemActive]}>
          <AppText size={11} color={active ? 'white' : '#4A5568'} family="InterSemiBold">{item.label}</AppText>
        </Pressable>
      );
    })}
  </View>
);

export const useVoiceLanguage = () => {
  const [language, setLanguage] = useState<VoiceLanguage>(
    (storage.getString(LANGUAGE_KEY) as VoiceLanguage) || 'en-IN',
  );
  const change = (value: VoiceLanguage) => {
    storage.set(LANGUAGE_KEY, value);
    setLanguage(value);
  };
  return [language, change] as const;
};

interface VoiceInputButtonProps {
  language: VoiceLanguage;
  /** Called with the finished text, to be added to the field. */
  onText: (text: string) => void;
  /** iOS only: the text heard so far, while listening. */
  onPartial?: (text: string) => void;
  onListeningChange?: (listening: boolean) => void;
}

/** Round mic button for typing by voice into a text field. */
const VoiceInputButton: React.FC<VoiceInputButtonProps> = ({ language, onText, onPartial, onListeningChange }) => {
  const [listening, setListening] = useState(false);
  const mounted = useRef(true);

  useEffect(() => () => {
    mounted.current = false;
    void stopListening();
  }, []);

  if (!isVoiceTypingSupported()) return null;

  const setState = (value: boolean) => {
    if (!mounted.current) return;
    setListening(value);
    onListeningChange?.(value);
  };

  const press = async () => {
    if (listening) {
      await stopListening();
      return;
    }
    setState(true);
    try {
      const text = (await listen(language, onPartial)).trim();
      if (mounted.current && text) onText(text);
      if (mounted.current && !text) {
        Toast.show({ type: 'info', text1: 'Nothing heard', text2: 'Tap the mic and speak again.', position: 'top' });
      }
    } catch (error: any) {
      Toast.show({
        type: 'error',
        text1: 'Voice typing unavailable',
        text2: error?.message || 'Please type the remark instead.',
        position: 'top',
      });
    } finally {
      setState(false);
    }
  };

  return (
    <Pressable
      onPress={press}
      hitSlop={8}
      accessibilityRole="button"
      accessibilityLabel={listening ? 'Stop voice typing' : 'Type by voice'}
      style={[styles.mic, listening && styles.micListening]}
    >
      {listening && !onPartial ? <ActivityIndicator color="white" /> : <MicIcon color="white" />}
    </Pressable>
  );
};

const styles = StyleSheet.create({
  mic: {
    width: rw(44),
    height: rw(44),
    borderRadius: rw(22),
    backgroundColor: colors.blue,
    alignItems: 'center',
    justifyContent: 'center',
    elevation: 3,
    shadowColor: '#000',
    shadowOpacity: 0.15,
    shadowRadius: 4,
    shadowOffset: { width: 0, height: 2 },
  },
  micListening: { backgroundColor: '#E53935' },
  toggle: { flexDirection: 'row', backgroundColor: '#EDF2F7', borderRadius: rw(14), padding: 2 },
  toggleItem: { paddingHorizontal: rw(10), paddingVertical: rw(4), borderRadius: rw(12) },
  toggleItemActive: { backgroundColor: colors.blue },
});

export default VoiceInputButton;
