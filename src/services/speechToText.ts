import { NativeEventEmitter, NativeModules, Platform } from 'react-native';

/**
 * Voice typing. Android opens the phone's speech dialog and returns the text when the user stops
 * speaking. iOS listens with Apple's Speech framework, reports the text as it is heard
 * (onPartial), and stops by itself after a short pause or when stopListening() is called.
 *
 * "en-IN" types English and Hinglish in Roman letters; "hi-IN" types Hindi in Devanagari.
 */
export type VoiceLanguage = 'en-IN' | 'hi-IN';

const { SpeechToText } = NativeModules;
const emitter = Platform.OS === 'ios' && SpeechToText ? new NativeEventEmitter(SpeechToText) : null;

export const isVoiceTypingSupported = () => Boolean(SpeechToText);

export const listen = (language: VoiceLanguage, onPartial?: (text: string) => void): Promise<string> => {
  if (!SpeechToText) return Promise.reject(new Error('Voice typing is not available on this phone.'));

  if (Platform.OS === 'android') {
    return SpeechToText.recognize(language, language === 'hi-IN' ? 'Speak in Hindi' : 'Speak now').then(
      (text: string | null) => text ?? '',
    );
  }

  return new Promise<string>((resolve, reject) => {
    const partial = emitter!.addListener('SpeechToTextPartial', event => onPartial?.(event?.text ?? ''));
    const end = emitter!.addListener('SpeechToTextEnd', event => {
      partial.remove();
      end.remove();
      resolve(event?.text ?? '');
    });
    SpeechToText.start(language).catch((error: any) => {
      partial.remove();
      end.remove();
      reject(error);
    });
  });
};

export const stopListening = async () => {
  if (Platform.OS === 'ios' && SpeechToText?.stop) await SpeechToText.stop();
};
