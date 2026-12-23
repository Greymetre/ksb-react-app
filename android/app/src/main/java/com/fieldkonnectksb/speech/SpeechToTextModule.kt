package com.fieldkonnect.ksb.speech

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod

/**
 * Voice typing for free-text fields (the check-out remark). Opens the phone's own speech dialog
 * (Google speech services) and resolves with what was said. The dialog handles the microphone
 * itself, so the app needs no RECORD_AUDIO permission, and it stops on its own when the user
 * stops speaking. Language "en-IN" types English and Hinglish in Roman letters; "hi-IN" types
 * Hindi in Devanagari.
 */
class SpeechToTextModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext), ActivityEventListener {

  private var pending: Promise? = null

  init {
    reactContext.addActivityEventListener(this)
  }

  override fun getName(): String = "SpeechToText"

  @ReactMethod
  fun isAvailable(promise: Promise) {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    promise.resolve(intent.resolveActivity(reactContext.packageManager) != null)
  }

  @ReactMethod
  fun recognize(language: String?, prompt: String?, promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null) {
      promise.reject("no_activity", "The app is not on screen")
      return
    }
    pending?.reject("cancelled", "A new voice input started")
    pending = promise
    val locale = language?.takeIf { it.isNotBlank() } ?: "en-IN"
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
      putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
      putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
      putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
      if (!prompt.isNullOrBlank()) putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }
    try {
      activity.startActivityForResult(intent, REQUEST_CODE)
    } catch (error: ActivityNotFoundException) {
      pending = null
      promise.reject("not_available", "Voice typing is not available on this phone")
    }
  }

  override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
    if (requestCode != REQUEST_CODE) return
    val promise = pending ?: return
    pending = null
    if (resultCode != Activity.RESULT_OK) {
      // Back pressed, nothing heard, or no network: not an error worth showing.
      promise.resolve("")
      return
    }
    val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
    promise.resolve(text)
  }

  override fun onNewIntent(intent: Intent) = Unit

  companion object {
    private const val REQUEST_CODE = 7311
  }
}
