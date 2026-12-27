import SwiftUI

#if os(macOS)
  import AppKit
#else
  import UIKit
#endif

@MainActor final class Display: ObservableObject {
  @Published var connection = Identity.load().map(Connection.init)
  @Published var weather: HomeSnapshot?
  @Published var view: HomeSnapshot?
  @Published var page = ""
  @Published var status = ""
  @Published var question = ""
  @Published var answer = ""
  @Published var phase = ""
  @Published var busy = false
  @Published var pictures: [String: Image] = [:]
  @Published var notice = ""
  @Published var opted = false
  let voice = Voice()
  private var socket: URLSessionWebSocketTask?
  private var streamTask, voiceTask, timer, unlockTask: Task<Void, Never>?
  private var epoch = 0
  private var lastActivity = Date()

  func pair(_ invitation: String) {
    guard !busy else { return }
    busy = true
    Task {
      defer { busy = false }
      do {
        let (id, code) = try Identity.ticket(invitation)
        let token = try await Connection(id).field("token", "pair", ["code": code])
        let next = Identity(root: id.root, fingerprint: id.fingerprint, token: token)
        try next.save()
        connection = Connection(next)
        status = ""
        refresh()
      } catch HouseError.storage {
        status = "Keychain unavailable. Revoke this invitation on the gateway."
      } catch { status = "Check the invitation, Wi-Fi and Local Network permission." }
    }
  }

  func refresh() {
    guard let c = connection, view == nil else { return }
    Task {
      let data = try? await c.send("weather")
      guard connection === c, view == nil else { return }
      weather = data.flatMap { try? JSONDecoder().decode(HomeSnapshot.self, from: $0) }
    }
  }

  func unlock(_ pin: String) {
    guard let c = connection, !busy else { return }
    let stamp = epoch
    busy = true
    status = ""
    unlockTask = Task {
      defer { if stamp == epoch { busy = false } }
      do {
        let data = try await c.send("unlock", ["pin": pin])
        guard stamp == epoch else {
          _ = try? await c.send("lock", [:])
          return
        }
        try accept(data)
        lastActivity = Date()
        let ws = c.stream()
        socket = ws
        ws.resume()
        streamTask = Task {
          do {
            while !Task.isCancelled {
              let message = try await ws.receive()
              guard stamp == epoch else { return }
              guard case .string(let str) = message else { throw HouseError.invalid }
              try accept(Data(str.utf8))
            }
          } catch {
            if stamp == epoch {
              lock()
              status = "Connection closed. Unlock to resume."
            }
          }
        }
        timer = Task {
          while stamp == epoch && !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            if stamp == epoch && Date().timeIntervalSince(lastActivity) >= 180 { lock() }
          }
        }
      } catch { if stamp == epoch { status = "Unable to unlock. Check PIN and connection." } }
    }
  }

  func accept(_ data: Data) throws {
    let next = try JSONDecoder().decode(HomeSnapshot.self, from: data)
    let updatePhoto = view?.day != next.day || view == nil
    view = next
    if next.art && updatePhoto { picture("exterior", replace: true) }
    if next.actions.contains("vehicle") && pictures["vehicle"] == nil { picture("vehicle") }
    if opted, let reason = next.incoming?.first {
      notice = reason.replacingOccurrences(of: "_", with: " ")
    }
  }

  func lock(forget: Bool = false) {
    epoch += 1
    let wasActive = view != nil || unlockTask != nil
    streamTask?.cancel()
    socket?.cancel(with: .goingAway, reason: nil)
    socket = nil
    timer?.cancel()
    unlockTask = nil
    stop()
    pictures = [:]
    page = ""
    view = nil
    busy = false
    opted = false
    notice = ""
    status = ""
    if let c = connection, wasActive { Task { _ = try? await c.send("lock", [:]) } }
    if forget {
      Identity.erase()
      connection = nil
      weather = nil
    }
  }

  func signal(_ value: String) {
    if value == "activity" { lastActivity = Date() }
    socket?.send(.string(value)) { _ in }
  }

  func open(_ key: String) {
    if key == "lock" {
      lock()
      return
    }
    signal("activity")
    if page == "ask" { stop() }
    page = key
    if key == "vehicle" || key.hasPrefix("floor") && key != "floors" { picture(key) }
    if key == "floors" { for i in view?.floors.indices ?? 0..<0 { picture("floor" + String(i)) } }
  }

  func picture(_ key: String, replace: Bool = false) {
    guard let c = connection, replace || pictures[key] == nil else { return }
    let stamp = epoch
    Task {
      guard let data = try? await c.send("media/" + key), stamp == epoch else { return }
      #if os(macOS)
        if let img = NSImage(data: data) { pictures[key] = Image(nsImage: img) }
      #else
        if let img = UIImage(data: data) { pictures[key] = Image(uiImage: img) }
      #endif
    }
  }

  func stop() {
    voiceTask?.cancel()
    voice.silence()
    question = ""
    answer = ""
    phase = ""
    if let c = connection, page == "ask" { Task { _ = try? await c.send("end", [:]) } }
  }

  func ask(_ typed: String? = nil, continuous: Bool = false, readAloud: Bool = false) {
    guard let c = connection, phase.isEmpty else { return }
    let began = Date()
    signal("activity")
    answer = ""
    voiceTask = Task {
      defer {
        if !Task.isCancelled {
          phase = ""
          voice.silence()
        }
      }
      do {
        for _ in 0..<(continuous ? 8 : 1) {
          if Date().timeIntervalSince(began) >= 120 { break }
          try Task.checkCancellation()
          var words = typed ?? ""
          if typed == nil {
            #if !os(tvOS)
              phase = "Listening"
              let bytes = try await voice.record()
              phase = "Transcribing"
              words = try await c.field("text", "transcribe", pcm: bytes)
            #else
              return
            #endif
          }
          try Task.checkCancellation()
          question = words
          if continuous
            && ["bye", "goodbye", "stop", "hang up", "end call"].contains(
              words.lowercased().trimmingCharacters(in: .punctuationCharacters))
          {
            stop()
            break
          }
          phase = "Thinking"
          let reply = try await c.field("answer", "ask", ["text": words])
          try Task.checkCancellation()
          answer = reply
          if typed == nil || readAloud {
            phase = "Speaking"
            let audio = try await c.send("speak", [:])
            try Task.checkCancellation()
            try await voice.play(audio)
          }
        }
      } catch {
        if !Task.isCancelled && answer.isEmpty {
          answer = "No reply. Try typing or check the local voice connection."
        }
      }
    }
  }
}
