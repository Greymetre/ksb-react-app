package com.fieldkonnect.ksb.location

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fieldkonnect.ksb.MainActivity
import com.fieldkonnect.ksb.R
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class LocationForegroundService : Service() {
  private val fusedLocationClient by lazy { LocationServices.getFusedLocationProviderClient(this) }
  private lateinit var workerThread: HandlerThread
  private lateinit var workerHandler: Handler
  private val mainHandler = Handler(Looper.getMainLooper())
  private var running = false
  private var updatesRequested = false

  // Fused location updates are what keep the feed going while the phone sleeps: Android delivers
  // them to a location foreground service even in Doze, where a plain Handler timer stops ticking
  // (it runs on uptime, which does not advance in deep sleep). The Handler stays as a backup.
  private val locationCallback = object : LocationCallback() {
    override fun onLocationResult(result: LocationResult) {
      val location = result.lastLocation ?: return
      if (!LocationStorage.isActive(this@LocationForegroundService) || !isCaptureDue()) return
      onLocationCaptured(location)
    }
  }

  private data class ApiResponse(
    val code: Int,
    val body: String,
    val success: Boolean,
  )

  override fun onCreate() {
    super.onCreate()
    workerThread = HandlerThread("FieldKonnectLocationWorker").also { it.start() }
    workerHandler = Handler(workerThread.looper)
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        if (!ensureForeground("Stopping live location tracking")) {
          // Punch-out must still end tracking even if Android will not show the notification.
          LocationStorage.setActive(this, false)
          stopSelf()
          return START_NOT_STICKY
        }
        if (!LocationStorage.isActive(this)) {
          stopSelf()
          return START_NOT_STICKY
        }
        stopTracking()
      }
      ACTION_SYNC -> {
        if (!ensureForeground("Syncing pending live locations") || !LocationStorage.isActive(this)) {
          stopSelf()
          return START_NOT_STICKY
        }
        syncPendingLocations(stopIfInactive = true)
      }
      ACTION_CAPTURE_NOW -> {
        if (!ensureForeground("Capturing live location")) {
          stopSelf()
          return START_NOT_STICKY
        }
        captureLocation(force = true)
      }
      else -> if (!startTracking(intent)) return START_NOT_STICKY
    }
    return START_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    running = false
    mainHandler.removeCallbacksAndMessages(null)
    stopLocationUpdates()
    workerThread.quitSafely()
    super.onDestroy()
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (LocationStorage.isActive(this)) {
      Log.d(TAG, "App swiped from recent apps; keeping foreground location service alive")
      scheduleServiceRestart()
    }
    super.onTaskRemoved(rootIntent)
  }

  /** False when tracking could not start; the service has then already stopped itself. */
  private fun startTracking(intent: Intent?): Boolean {
    val token = intent?.getStringExtra(EXTRA_TOKEN) ?: LocationStorage.token(this)
    val userData = intent?.getStringExtra(EXTRA_USER_DATA)
    // Foreground first: a service started with startForegroundService that stops before calling
    // startForeground crashes the app (ForegroundServiceDidNotStartInTimeException).
    if (!ensureForeground("Location tracking is active after punch-in.")) {
      stopSelf()
      return false
    }
    if (token.isNullOrBlank()) {
      Log.e(TAG, "Punch-in tracking start blocked: missing token")
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return false
    }

    LocationStorage.setActive(this, true, token, userData)
    Log.d(TAG, "Foreground service started")

    if (!running) {
      running = true
      captureLocation(force = true)
      startLocationUpdates()
      scheduleNextCapture()
    }
    return true
  }

  private fun stopTracking() {
    Log.d(TAG, "Punch-out tracking stopped")
    running = false
    mainHandler.removeCallbacksAndMessages(null)
    stopLocationUpdates()
    syncPendingLocations(stopIfInactive = false) {
      LocationStorage.setActive(this, false)
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  /**
   * Shows the tracking notification. Android refuses (SecurityException, or
   * ForegroundServiceStartNotAllowedException) when location permission is missing or the start
   * came from the background without "Allow all the time"; that used to crash the whole app. Now it
   * answers false and the caller stops the service. The app asks the user to turn location back on
   * the next time it is opened, and tracking resumes from there.
   */
  private fun ensureForeground(message: String): Boolean {
    if (!LocationPermissions.hasForeground(this)) {
      Log.w(TAG, "Location permission missing; not starting the foreground service")
      return false
    }
    return try {
      startForeground(NOTIFICATION_ID, notification(message))
      true
    } catch (error: Exception) {
      Log.w(TAG, "Android refused the foreground service", error)
      false
    }
  }

  private fun scheduleNextCapture() {
    mainHandler.removeCallbacksAndMessages(null)
    if (!LocationStorage.isActive(this)) return

    mainHandler.postDelayed({
      captureLocation(force = false)
      scheduleNextCapture()
    }, LOCATION_SYNC_INTERVAL_MS)
  }

  /** A point is due once the interval has passed, less a small allowance: the last-captured time
   *  is stamped a few seconds after the timer fires, so a strict check skipped every other tick
   *  and points landed at twice the interval. */
  private fun isCaptureDue(): Boolean =
    System.currentTimeMillis() - LocationStorage.lastCapturedAt(this) >= LOCATION_SYNC_INTERVAL_MS - CAPTURE_ALLOWANCE_MS

  @android.annotation.SuppressLint("MissingPermission")
  private fun startLocationUpdates() {
    if (updatesRequested || !hasLocationPermission()) return
    val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, LOCATION_SYNC_INTERVAL_MS)
      .setMinUpdateIntervalMillis(LOCATION_SYNC_INTERVAL_MS - CAPTURE_ALLOWANCE_MS)
      .setWaitForAccurateLocation(false)
      .build()
    try {
      fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
      updatesRequested = true
    } catch (error: Exception) {
      Log.e(TAG, "Location updates could not start", error)
    }
  }

  private fun stopLocationUpdates() {
    if (!updatesRequested) return
    fusedLocationClient.removeLocationUpdates(locationCallback)
    updatesRequested = false
  }

  private fun captureLocation(force: Boolean) {
    if (!LocationStorage.isActive(this)) return
    if (!force && !isCaptureDue()) return
    startLocationUpdates()

    if (!hasLocationPermission()) {
      Log.e(TAG, "Location permission missing; cannot capture")
      updateNotification("Location permission required")
      return
    }

    updateNotification("Capturing live location")
    fusedLocationClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
      .addOnSuccessListener { location ->
        if (location != null) {
          onLocationCaptured(location)
        } else {
          fusedLocationClient.lastLocation
            .addOnSuccessListener { lastLocation ->
              if (lastLocation != null && isFresh(lastLocation)) {
                onLocationCaptured(lastLocation)
              } else {
                Log.e(TAG, "Location capture returned empty location")
                updateNotification("Waiting for location")
              }
            }
            .addOnFailureListener { error ->
              Log.e(TAG, "Last location failed", error)
              updateNotification("Location capture failed")
            }
        }
      }
      .addOnFailureListener { error ->
        Log.e(TAG, "Location capture failed", error)
        updateNotification("Location capture failed")
      }
  }

  private fun onLocationCaptured(location: Location) {
    // Drop faked fixes: a mock / fake-GPS app must never reach the live-tracking queue or the
    // server. The in-app gate blocks the UI separately; this keeps the background feed clean too.
    if (isMockLocation(location)) {
      Log.w(TAG, "Mock location ignored: ${location.latitude}, ${location.longitude}")
      return
    }
    LocationStorage.enqueue(this, location.latitude, location.longitude)
    LocationStorage.markCaptured(this)
    Log.d(TAG, "Location captured: ${location.latitude}, ${location.longitude}")
    updateNotification("Location captured at ${LocationStorage.apiDateTime()}")
    syncPendingLocations(stopIfInactive = false)
  }

  /** A cached fix is only used when it is recent; an old one would be stored with the current time. */
  private fun isFresh(location: Location): Boolean =
    SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos <= MAX_CACHED_FIX_AGE_MS * 1_000_000L

  private fun isMockLocation(location: Location): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      location.isMock
    } else {
      @Suppress("DEPRECATION")
      location.isFromMockProvider
    }

  private fun syncPendingLocations(stopIfInactive: Boolean, onComplete: (() -> Unit)? = null) {
    // Keep the CPU awake until the upload finishes, so a point captured while the phone sleeps is
    // sent now instead of waiting for the screen to come on. Released in finish, or by the timeout.
    val wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FieldKonnect:LocationSync")
      .apply { setReferenceCounted(false); acquire(SYNC_WAKE_LOCK_MS) }
    workerHandler.post {
      val finish = {
        if (wakeLock.isHeld) wakeLock.release()
        if (stopIfInactive && !LocationStorage.isActive(this)) stopSelf()
        onComplete?.let { callback -> mainHandler.post(callback) }
      }
      val queue = LocationStorage.queued(this)
      if (queue.isEmpty()) {
        finish()
        return@post
      }
      if (!isOnline()) {
        Log.d(TAG, "API hit failed and saved locally: offline (${queue.size})")
        updateNotification("Offline: ${queue.size} locations pending")
        finish()
        return@post
      }

      val token = LocationStorage.token(this)
      if (token.isNullOrBlank()) {
        Log.e(TAG, "API hit failed and saved locally: missing token")
        finish()
        return@post
      }

      try {
        val response = postLocations(queue, token)
        if (response.success) {
          LocationStorage.removeQueued(this, queue.map { it.id }.toSet())
          Log.d(TAG, "Pending locations synced: ${queue.size}")
          updateNotification("Location synced at ${LocationStorage.apiDateTime()}")
        } else {
          Log.e(TAG, "API hit failed and saved locally: HTTP ${response.code} ${response.body.take(LOG_BODY_LIMIT)}")
          updateNotification("Location sync failed")
        }
      } catch (error: Exception) {
        Log.e(TAG, "API hit failed and saved locally", error)
        updateNotification("Location sync failed")
      } finally {
        finish()
      }
    }
  }

  private fun postLocations(locations: List<QueuedLocation>, token: String): ApiResponse {
    val payloadLocations = JSONArray()
    locations.forEach { item ->
      payloadLocations.put(JSONObject().apply {
        put("latitude", item.latitude.toString())
        put("longitude", item.longitude.toString())
        put("time", item.time)
      })
    }
    val payload = JSONObject().put("locations", payloadLocations).toString()
    val connection = (URL("${BASE_URL}api/updateLiveLocation").openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      connectTimeout = 30000
      readTimeout = 30000
      doOutput = true
      setRequestProperty("Authorization", "Bearer $token")
      setRequestProperty("Accept", "application/json")
      setRequestProperty("Content-Type", "application/json")
    }
    OutputStreamWriter(connection.outputStream).use { it.write(payload) }
    val code = connection.responseCode
    val body = readResponseBody(connection, code)
    val success = isSuccessfulLocationResponse(code, body)
    Log.d(
      TAG,
      if (success) {
        "API hit success: HTTP $code ${body.take(LOG_BODY_LIMIT)}"
      } else {
        "API hit failed: HTTP $code ${body.take(LOG_BODY_LIMIT)}"
      },
    )
    connection.disconnect()
    return ApiResponse(code = code, body = body, success = success)
  }

  private fun readResponseBody(connection: HttpURLConnection, code: Int): String {
    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
    if (stream == null) return ""

    return BufferedReader(InputStreamReader(stream)).use { reader ->
      reader.readText()
    }
  }

  private fun isSuccessfulLocationResponse(code: Int, body: String): Boolean {
    if (code !in 200..299) return false
    if (body.isBlank()) return true

    return try {
      val json = JSONObject(body)
      val status = json.optString("status").lowercase()
      val success = json.optString("success").lowercase()
      status == "success" || success == "true" || status.isBlank()
    } catch (_: Exception) {
      true
    }
  }

  private fun hasLocationPermission(): Boolean {
    val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    // "While using the app" is enough here: this location foreground service is started from the
    // app on screen at punch-in, which Android lets read location in the background. Requiring
    // "Allow all the time" as well silently skipped every point for users who had not chosen it.
    return fine || coarse
  }

  private fun isOnline(): Boolean {
    val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = connectivityManager.activeNetwork ?: return false
    val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHANNEL_ID, "Live location tracking", NotificationManager.IMPORTANCE_LOW).apply {
      description = "Shows when KSB-AAROH is tracking location after punch-in"
      setShowBadge(false)
    }
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun notification(message: String): Notification {
    val launchIntent = Intent(this, MainActivity::class.java)
    val pendingIntent = PendingIntent.getActivity(
      this,
      0,
      launchIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle("KSB-AAROH live location")
      .setContentText(message)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(pendingIntent)
      .build()
  }

  private fun updateNotification(message: String) {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    manager.notify(NOTIFICATION_ID, notification(message))
  }

  private fun scheduleServiceRestart() {
    val intent = Intent(this, LocationForegroundService::class.java).setAction(ACTION_START)
    val pendingIntent = PendingIntent.getService(
      this,
      101,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
    alarmManager.setAndAllowWhileIdle(
      AlarmManager.RTC_WAKEUP,
      System.currentTimeMillis() + 2000,
      pendingIntent,
    )
  }

  companion object {
    private const val TAG = "FieldKonnectLocation"
    private const val BASE_URL = "https://app.ksbindia.co.in/FieldKonnect_API/"
    private const val CHANNEL_ID = "fieldkonnect_live_location"
    private const val NOTIFICATION_ID = 9301
    private const val LOCATION_SYNC_INTERVAL_MS = 12 * 60 * 1000L
    private const val CAPTURE_ALLOWANCE_MS = 90 * 1000L
    private const val MAX_CACHED_FIX_AGE_MS = 5 * 60 * 1000L
    private const val SYNC_WAKE_LOCK_MS = 60 * 1000L
    private const val LOG_BODY_LIMIT = 500

    const val ACTION_START = "com.fieldkonnect.ksb.location.START"
    const val ACTION_STOP = "com.fieldkonnect.ksb.location.STOP"
    const val ACTION_SYNC = "com.fieldkonnect.ksb.location.SYNC"
    const val ACTION_CAPTURE_NOW = "com.fieldkonnect.ksb.location.CAPTURE_NOW"
    const val EXTRA_TOKEN = "token"
    const val EXTRA_USER_DATA = "userData"
  }
}
