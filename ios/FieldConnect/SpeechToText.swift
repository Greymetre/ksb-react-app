import AVFoundation
import Foundation
import React
import Speech

/// Voice typing for free-text fields (the check-out remark), using Apple's Speech framework.
/// start() begins listening and sends "SpeechToTextPartial" events with the text so far; the
/// session ends by itself after a short pause in speech (or 60 s), or when stop() is called, and
/// then sends "SpeechToTextEnd" with the final text. "en-IN" types English and Hinglish in Roman
/// letters; "hi-IN" types Hindi in Devanagari.
@objc(SpeechToText)
class SpeechToText: RCTEventEmitter {
  private let audioEngine = AVAudioEngine()
  // Audio session and engine work stays off the main thread (it can block the UI).
  private let audioQueue = DispatchQueue(label: "SpeechToText.audio")
  private var tapInstalled = false
  private var request: SFSpeechAudioBufferRecognitionRequest?
  private var task: SFSpeechRecognitionTask?
  private var latestText = ""
  private var silenceTimer: Timer?
  private var limitTimer: Timer?
  private var hasListeners = false
  private var finished = true

  override static func requiresMainQueueSetup() -> Bool { false }

  override func supportedEvents() -> [String]! {
    ["SpeechToTextPartial", "SpeechToTextEnd", "SpeechToTextError"]
  }

  override func startObserving() { hasListeners = true }
  override func stopObserving() { hasListeners = false }

  private func send(_ name: String, _ body: [String: Any]) {
    if hasListeners { sendEvent(withName: name, body: body) }
  }

  @objc(isAvailable:rejecter:)
  func isAvailable(resolve: @escaping RCTPromiseResolveBlock, rejecter reject: @escaping RCTPromiseRejectBlock) {
    resolve(SFSpeechRecognizer(locale: Locale(identifier: "en-IN"))?.isAvailable ?? false)
  }

  @objc(start:resolver:rejecter:)
  func start(language: String, resolve: @escaping RCTPromiseResolveBlock, rejecter reject: @escaping RCTPromiseRejectBlock) {
    SFSpeechRecognizer.requestAuthorization { status in
      guard status == .authorized else {
        reject("speech_denied", "Allow Speech Recognition for KSB-AAROH in Settings to use voice typing.", nil)
        return
      }
      AVAudioSession.sharedInstance().requestRecordPermission { granted in
        guard granted else {
          reject("mic_denied", "Allow Microphone for KSB-AAROH in Settings to use voice typing.", nil)
          return
        }
        self.audioQueue.async {
          do {
            try self.begin(language: language.isEmpty ? "en-IN" : language)
            resolve(true)
          } catch {
            self.cleanUp()
            reject("start_failed", error.localizedDescription, error)
          }
        }
      }
    }
  }

  @objc(stop:rejecter:)
  func stop(resolve: @escaping RCTPromiseResolveBlock, rejecter reject: @escaping RCTPromiseRejectBlock) {
    audioQueue.async {
      self.finish()
      resolve(true)
    }
  }

  private func begin(language: String) throws {
    cleanUp()
    guard let recognizer = SFSpeechRecognizer(locale: Locale(identifier: language)), recognizer.isAvailable else {
      throw NSError(domain: "SpeechToText", code: 1, userInfo: [NSLocalizedDescriptionKey: "Voice typing is not available right now."])
    }
    let session = AVAudioSession.sharedInstance()
    try session.setCategory(.record, mode: .measurement, options: .duckOthers)
    try session.setActive(true, options: .notifyOthersOnDeactivation)

    let request = SFSpeechAudioBufferRecognitionRequest()
    request.shouldReportPartialResults = true
    self.request = request
    latestText = ""
    finished = false

    let input = audioEngine.inputNode
    let format = input.outputFormat(forBus: 0)
    // No usable microphone (a simulator without mic access, a headset being switched): the format
    // comes back empty, and installing a tap with it would crash the app.
    guard format.sampleRate > 0, format.channelCount > 0 else {
      throw NSError(domain: "SpeechToText", code: 2, userInfo: [NSLocalizedDescriptionKey: "Microphone not available. Please type the remark instead."])
    }
    input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
      request.append(buffer)
    }
    tapInstalled = true
    audioEngine.prepare()
    try audioEngine.start()

    task = recognizer.recognitionTask(with: request) { [weak self] result, error in
      self?.audioQueue.async {
        guard let self = self, !self.finished else { return }
        if let result = result {
          self.latestText = result.bestTranscription.formattedString
          self.send("SpeechToTextPartial", ["text": self.latestText])
          self.restartSilenceTimer()
          if result.isFinal { self.finish() }
        } else if error != nil {
          self.finish()
        }
      }
    }
    // Stop by itself once the user has been quiet for a moment, like the Android dialog.
    restartSilenceTimer(initial: true)
    DispatchQueue.main.async {
      self.limitTimer?.invalidate()
      self.limitTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: false) { [weak self] _ in
        self?.audioQueue.async { self?.finish() }
      }
    }
  }

  /// Timers run on the main run loop; what they trigger runs on the audio queue.
  private func restartSilenceTimer(initial: Bool = false) {
    DispatchQueue.main.async {
      self.silenceTimer?.invalidate()
      self.silenceTimer = Timer.scheduledTimer(withTimeInterval: initial ? 6 : 2, repeats: false) { [weak self] _ in
        self?.audioQueue.async { self?.finish() }
      }
    }
  }

  private func finish() {
    guard !finished else { return }
    finished = true
    let text = latestText
    cleanUp()
    send("SpeechToTextEnd", ["text": text])
  }

  private func cleanUp() {
    DispatchQueue.main.async {
      self.silenceTimer?.invalidate(); self.silenceTimer = nil
      self.limitTimer?.invalidate(); self.limitTimer = nil
    }
    if audioEngine.isRunning { audioEngine.stop() }
    if tapInstalled {
      audioEngine.inputNode.removeTap(onBus: 0)
      tapInstalled = false
    }
    request?.endAudio(); request = nil
    task?.cancel(); task = nil
    try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
  }
}
