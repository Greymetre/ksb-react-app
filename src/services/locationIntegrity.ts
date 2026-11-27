// locationIntegrity.ts
// Fake GPS / mock-location + tampered-device detection.
//
// Why this exists: field users must not be able to punch in / check in with a faked location.
//
// How detection works (and why):
//  - Android: we read the real mock flag off a live GPS fix via the native LocationTracking module
//    (Location.isMock on API 31+, isFromMockProvider below). This is the only reliable AND
//    Play-safe method on modern Android — scanning installed apps for a fake-GPS app is filtered
//    away by Android 11+ package visibility and needs QUERY_ALL_PACKAGES (a Play policy problem).
//  - iOS: there is no mock-location API; fake GPS on iOS is only possible on a jailbroken device,
//    so a jailbreak is treated as the block signal there.
//  - As a secondary signal on both platforms, a rooted/jailbroken device is also blocked, since it
//    can inject a system-level mock.
//
// The app is blocked only on a DEFINITE positive. When a fix cannot be read (permission off,
// location services off) we do NOT block, so honest users are never locked out by a blank reading.

import { DeviceEventEmitter, NativeModules, Platform } from 'react-native';
import JailMonkey from 'jail-monkey';

const { LocationTracking } = NativeModules as {
  LocationTracking?: {
    getLocationIntegrity?: () => Promise<{ available: boolean; isMock: boolean }>;
  };
};

export type IntegrityReason = 'mock' | 'jailbreak' | null;

export interface IntegrityResult {
  blocked: boolean;
  reason: IntegrityReason;
}

// Capture points emit this after seeing a mocked fix so the gate re-checks immediately instead of
// waiting for its next poll.
export const INTEGRITY_EVENT = 'locationIntegrityChanged';

const isDeviceJailBroken = (): boolean => {
  try {
    return JailMonkey.isJailBroken();
  } catch {
    return false;
  }
};

/**
 * Returns whether the device must be blocked right now and why.
 * Safe to call often; never throws.
 */
export const checkLocationIntegrity = async (): Promise<IntegrityResult> => {
  if (Platform.OS === 'ios') {
    return isDeviceJailBroken()
      ? { blocked: true, reason: 'jailbreak' }
      : { blocked: false, reason: null };
  }

  // Android: the live-fix mock flag is the primary, reliable signal.
  try {
    const res = await LocationTracking?.getLocationIntegrity?.();
    if (res?.available && res?.isMock) {
      return { blocked: true, reason: 'mock' };
    }
  } catch {
    // Could not read a fix (permission/location off): fall through, do not block on this alone.
  }

  // Secondary: a rooted device can mock at system level.
  if (isDeviceJailBroken()) {
    return { blocked: true, reason: 'jailbreak' };
  }

  return { blocked: false, reason: null };
};

/** Ask any mounted gate to re-check now (called by location capture guards on a mocked fix). */
export const requestIntegrityRecheck = (): void => {
  DeviceEventEmitter.emit(INTEGRITY_EVENT);
};
