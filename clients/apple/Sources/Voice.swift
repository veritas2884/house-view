import AVFoundation
import Foundation

@MainActor final class Voice {
  private var player: AVAudioPlayer?
  private var stopRequested = false
  private var epoch = 0
  #if !os(tvOS)
    private var recorder: AVAudioRecorder?
  #endif

  func silence() {
    epoch += 1
    player?.stop()
    player = nil
    #if !os(tvOS)
      recorder?.stop()
      recorder = nil
    #endif
    #if os(iOS)
      try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    #endif
  }

  func finish() { stopRequested = true }

  #if !os(tvOS)
    func record() async throws -> Data {
      let stamp = epoch
      guard await AVCaptureDevice.requestAccess(for: .audio), stamp == epoch else {
        throw HouseError.denied
      }
      try Task.checkCancellation()
      #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker])
        try session.setActive(true)
      #endif
      let path = FileManager.default.temporaryDirectory.appendingPathComponent(
        UUID().uuidString + ".wav")
      let mic = try AVAudioRecorder(
        url: path,
        settings: [
          AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1,
          AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false,
          AVLinearPCMIsBigEndianKey: false,
        ])
      defer {
        mic.stop()
        try? FileManager.default.removeItem(at: path)
        if stamp == epoch { recorder = nil }
      }
      recorder = mic
      stopRequested = false
      mic.isMeteringEnabled = true
      guard mic.record() else { throw HouseError.unavailable }
      var heard = 0
      var gap = 0
      for tick in 0..<235 {
        try await Task.sleep(for: .milliseconds(100))
        guard stamp == epoch else { throw CancellationError() }
        mic.updateMeters()
        if mic.averagePower(forChannel: 0) > -39 {
          gap = 0
          heard += 1
        } else {
          gap += 1
        }
        if stopRequested || (heard >= 2 && gap >= 11) || (heard < 2 && tick >= 70) { break }
      }
      mic.stop()
      guard heard >= 2 else { throw HouseError.unavailable }
      let file = try AVAudioFile(
        forReading: path, commonFormat: .pcmFormatInt16, interleaved: false)
      guard file.length > 0, file.length <= 400000, file.processingFormat.sampleRate == 16000,
        let buffer = AVAudioPCMBuffer(
          pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length))
      else { throw HouseError.unavailable }
      try file.read(into: buffer)
      guard let samples = buffer.int16ChannelData?[0] else { throw HouseError.unavailable }
      return Data(bytes: samples, count: Int(buffer.frameLength) * 2)
    }
  #endif

  func play(_ data: Data) async throws {
    let sound = try AVAudioPlayer(data: data)
    player = sound
    guard sound.play() else { throw HouseError.unavailable }
    while sound.isPlaying { try await Task.sleep(for: .milliseconds(100)) }
    try Task.checkCancellation()
  }
}
