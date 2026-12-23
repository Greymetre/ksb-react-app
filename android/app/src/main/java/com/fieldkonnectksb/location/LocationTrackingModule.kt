package com.fieldkonnect.ksb.location

import android.annotation.SuppressLint
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource

class LocationTrackingModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  override fun getName(): String = "LocationTracking"

  @ReactMethod
  fun startLocationTrackingAfterPunchIn(userData: ReadableMap?, token: String?, promise: Promise) {
    try {
      val authToken = token?.takeIf { it.isNotBlank() } ?: LocationStorage.token(reactContext)
      if (authToken.isNullOrBlank()) {
        promise.reject("missing_token", "Cannot start live location tracking without an auth token")
        return
      }
      if (!LocationPermissions.hasForeground(reactContext)) {
        promise.reject("permission_missing", "Location permission is required for live location tracking")
        return
      }
      val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
        action = LocationForegroundService.ACTION_START
        putExtra(LocationForegroundService.EXTRA_TOKEN, authToken)
        userData?.let { putExtra(LocationForegroundService.EXTRA_USER_DATA, it.toHashMap().toString()) }
      }
      ContextCompat.startForegroundService(reactContext, intent)
      android.util.Log.d("FieldKonnectLocation", "Punch-in tracking started")
      promise.resolve(true)
    } catch (error: Exception) {
      promise.reject("start_failed", error)
    }
  }

  @ReactMethod
  fun stopLocationTrackingAfterPunchOut(promise: Promise) {
    try {
      if (!LocationPermissions.hasForeground(reactContext)) {
        // The service cannot come to the foreground without permission; just end tracking.
        LocationStorage.setActive(reactContext, false)
        reactContext.stopService(Intent(reactContext, LocationForegroundService::class.java))
        promise.resolve(true)
        return
      }
      val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
        action = LocationForegroundService.ACTION_STOP
      }
      ContextCompat.startForegroundService(reactContext, intent)
      promise.resolve(true)
    } catch (error: Exception) {
      promise.reject("stop_failed", error)
    }
  }

  @ReactMethod
  fun syncPendingLocations(promise: Promise) {
    try {
      if (!LocationStorage.isActive(reactContext)) {
        promise.resolve(true)
        return
      }

      if (!LocationPermissions.hasForeground(reactContext)) {
        promise.resolve(false)
        return
      }
      val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
        action = LocationForegroundService.ACTION_SYNC
      }
      ContextCompat.startForegroundService(reactContext, intent)
      promise.resolve(true)
    } catch (error: Exception) {
      promise.reject("sync_failed", error)
    }
  }

  @ReactMethod
  fun getTrackingStatus(promise: Promise) {
    try {
      val status = LocationStorage.status(reactContext)
      val map = Arguments.createMap().apply {
        putBoolean("active", status.optBoolean("active"))
        putDouble("startedAt", status.optLong("startedAt").toDouble())
        putDouble("lastCapturedAt", status.optLong("lastCapturedAt").toDouble())
        putInt("pendingCount", status.optInt("pendingCount"))
      }
      promise.resolve(map)
    } catch (error: Exception) {
      promise.reject("status_failed", error)
    }
  }

  /**
   * Reliable, Play-safe fake-GPS check: take a fresh fix from the Fused provider and read its
   * mock flag (Location.isMock on API 31+, isFromMockProvider below). This is the only dependable
   * way on modern Android — scanning installed apps is filtered away by package visibility on
   * Android 11+. Resolves { available, isMock }. When a fix cannot be obtained (no permission,
   * location off), available=false and isMock=false so the app does not lock the user out on a
   * blank reading; the JS gate treats only a definite isMock=true as blocking.
   */
  @SuppressLint("MissingPermission")
  @ReactMethod
  fun getLocationIntegrity(promise: Promise) {
    try {
      if (!LocationPermissions.hasForeground(reactContext)) {
        promise.resolve(buildIntegrity(available = false, isMock = false))
        return
      }
      val fused = LocationServices.getFusedLocationProviderClient(reactContext)
      val cts = CancellationTokenSource()
      fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
        .addOnSuccessListener { location ->
          if (location != null) {
            promise.resolve(buildIntegrity(available = true, isMock = isMock(location)))
          } else {
            // No fresh fix: fall back to the last known location before giving up.
            fused.lastLocation
              .addOnSuccessListener { last ->
                if (last != null) promise.resolve(buildIntegrity(true, isMock(last)))
                else promise.resolve(buildIntegrity(false, false))
              }
              .addOnFailureListener { promise.resolve(buildIntegrity(false, false)) }
          }
        }
        .addOnFailureListener {
          fused.lastLocation
            .addOnSuccessListener { last ->
              if (last != null) promise.resolve(buildIntegrity(true, isMock(last)))
              else promise.resolve(buildIntegrity(false, false))
            }
            .addOnFailureListener { promise.resolve(buildIntegrity(false, false)) }
        }
    } catch (error: Exception) {
      promise.reject("integrity_failed", error)
    }
  }

  private fun isMock(location: Location): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      location.isMock
    } else {
      @Suppress("DEPRECATION")
      location.isFromMockProvider
    }

  private fun buildIntegrity(available: Boolean, isMock: Boolean) =
    Arguments.createMap().apply {
      putBoolean("available", available)
      putBoolean("isMock", isMock)
    }

  /** The two phone settings live tracking depends on: location "Allow all the time" and the app
   *  left out of battery optimisation (otherwise many phones stop it once the screen is off). */
  @ReactMethod
  fun getTrackingHealth(promise: Promise) {
    try {
      val powerManager = reactContext.getSystemService(PowerManager::class.java)
      val batteryUnrestricted = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
        powerManager.isIgnoringBatteryOptimizations(reactContext.packageName)
      promise.resolve(Arguments.createMap().apply {
        putBoolean("foregroundLocation", LocationPermissions.hasForeground(reactContext))
        putBoolean("backgroundLocation", LocationPermissions.hasBackground(reactContext))
        putBoolean("batteryUnrestricted", batteryUnrestricted)
      })
    } catch (error: Exception) {
      promise.reject("health_failed", error)
    }
  }

  @ReactMethod
  fun openBatteryOptimizationSettings(promise: Promise) {
    try {
      val powerManager = reactContext.getSystemService(PowerManager::class.java)
      val packageName = reactContext.packageName
      val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
        !powerManager.isIgnoringBatteryOptimizations(packageName)
      ) {
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
          data = Uri.parse("package:$packageName")
        }
      } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = Uri.parse("package:$packageName")
        }
      }
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      reactContext.startActivity(intent)
      promise.resolve(true)
    } catch (error: Exception) {
      promise.reject("battery_settings_failed", error)
    }
  }
}
