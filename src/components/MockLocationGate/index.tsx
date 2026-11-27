import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  AppState,
  BackHandler,
  DeviceEventEmitter,
  Linking,
  Modal,
  Platform,
  Pressable,
  StyleSheet,
  View,
} from 'react-native';
import Svg, { Path } from 'react-native-svg';
import AppText from '../AppText/AppText';
import { BRAND_GRADIENT, colors } from '../../utils/Colors';
import {
  INTEGRITY_EVENT,
  IntegrityReason,
  checkLocationIntegrity,
} from '../../services/locationIntegrity';

/**
 * Blocks the WHOLE app whenever a fake/mock location (or a tampered/jailbroken device) is detected,
 * so a field user cannot run the app with a spoofed GPS. It re-checks on launch, every time the app
 * returns to the foreground, on a short interval, and whenever a location capture reports a mocked
 * fix. The block clears by itself once the mock app is turned off and the user taps Re-check.
 */
const RECHECK_INTERVAL_MS = 15 * 1000;

const MockLocationGate = () => {
  const [reason, setReason] = useState<IntegrityReason>(null);
  const checking = useRef(false);

  const check = useCallback(async () => {
    if (checking.current) return;
    checking.current = true;
    try {
      const result = await checkLocationIntegrity();
      setReason(result.blocked ? result.reason : null);
    } finally {
      checking.current = false;
    }
  }, []);

  useEffect(() => {
    void check();

    const appStateSub = AppState.addEventListener('change', state => {
      if (state === 'active') void check();
    });
    const eventSub = DeviceEventEmitter.addListener(INTEGRITY_EVENT, () => void check());
    const interval = setInterval(() => void check(), RECHECK_INTERVAL_MS);

    return () => {
      appStateSub.remove();
      eventSub.remove();
      clearInterval(interval);
    };
  }, [check]);

  const openDeveloperOptions = async () => {
    try {
      await Linking.sendIntent('android.settings.APPLICATION_DEVELOPMENT_SETTINGS');
    } catch {
      await Linking.openSettings();
    }
  };

  if (!reason) return null;

  const title = reason === 'mock' ? 'Fake location detected' : 'Device not supported';
  const message =
    reason === 'mock'
      ? 'A mock / fake GPS app is active on this device. Turn off the mock location app (and disable "Select mock location app" in Developer options) to continue.'
      : 'This device appears to be rooted or jailbroken, which can fake your location. The app cannot be used on a modified device.';

  return (
    <Modal
      visible
      transparent
      animationType="fade"
      statusBarTranslucent
      onRequestClose={() => BackHandler.exitApp()}
    >
      <View style={styles.backdrop}>
        <View style={styles.card}>
          <View style={styles.iconWrap}>
            <Svg width={34} height={34} viewBox="0 0 24 24" fill="none">
              <Path
                d="M12 22s7-6.2 7-12a7 7 0 1 0-14 0c0 5.8 7 12 7 12Z"
                stroke={colors.primary}
                strokeWidth={1.9}
                strokeLinejoin="round"
              />
              <Path d="m9.5 7.5 5 5m0-5-5 5" stroke={colors.primary} strokeWidth={1.9} strokeLinecap="round" />
            </Svg>
          </View>
          <AppText size={19} family="InterBold" color={colors.navy} align="center">
            {title}
          </AppText>
          <AppText size={14} color="#566477" align="center" style={styles.message}>
            {message}
          </AppText>

          {reason === 'mock' && Platform.OS === 'android' && (
            <Pressable
              style={({ pressed }) => [styles.primary, pressed && styles.pressed]}
              onPress={openDeveloperOptions}
            >
              <AppText size={15} family="InterSemiBold" color={colors.white}>
                Open Developer Options
              </AppText>
            </Pressable>
          )}

          <Pressable
            style={({ pressed }) => [
              reason === 'mock' && Platform.OS === 'android' ? styles.secondary : styles.primary,
              pressed && styles.pressed,
            ]}
            onPress={check}
          >
            <AppText
              size={15}
              family="InterSemiBold"
              color={reason === 'mock' && Platform.OS === 'android' ? colors.navy : colors.white}
            >
              Re-check
            </AppText>
          </Pressable>

          <Pressable
            style={({ pressed }) => [styles.secondary, pressed && styles.pressed]}
            onPress={() => BackHandler.exitApp()}
          >
            <AppText size={15} family="InterSemiBold" color={colors.navy}>
              Close App
            </AppText>
          </Pressable>
        </View>
      </View>
    </Modal>
  );
};

const styles = StyleSheet.create({
  backdrop: {
    flex: 1,
    backgroundColor: 'rgba(17, 50, 91, 0.55)',
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  card: {
    width: '100%',
    maxWidth: 380,
    backgroundColor: '#FFFFFF',
    borderRadius: 22,
    paddingHorizontal: 22,
    paddingTop: 26,
    paddingBottom: 20,
    alignItems: 'center',
  },
  iconWrap: {
    width: 64,
    height: 64,
    borderRadius: 32,
    backgroundColor: colors.orangeSoft,
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 14,
  },
  message: { marginTop: 8, marginBottom: 20, lineHeight: 20 },
  primary: {
    width: '100%',
    height: 48,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: colors.primary,
    experimental_backgroundImage: BRAND_GRADIENT,
  },
  secondary: {
    width: '100%',
    height: 48,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    marginTop: 10,
    borderWidth: 1.2,
    borderColor: '#EAD9B8',
  },
  pressed: { opacity: 0.85 },
});

export default MockLocationGate;
