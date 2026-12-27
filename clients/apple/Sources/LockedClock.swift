import SwiftUI

/// Deliberately accepts only public readings. The local clock also works offline.
struct LockedClock: View {
  let temperature: String?
  let condition: String?
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.scenePhase) private var scene

  var body: some View {
    TimelineView(.everyMinute) { timeline in
      ClockFace(
        now: timeline.date, temperature: temperature, condition: condition,
        reduceMotion: reduceMotion)
    }.id(scene)
  }
}

struct ClockFace: View {
  let now: Date
  let temperature: String?
  let condition: String?
  let reduceMotion: Bool

  private var weather: String {
    let text = [temperature, condition].compactMap { $0 }
      .filter { !$0.isEmpty && $0 != "—" }.joined(separator: "  ·  ")
    return text.isEmpty ? "Weather unavailable" : text
  }

  var body: some View {
    let phase = Int(now.timeIntervalSince1970 / 60) % 9
    let shift: CGFloat = reduceMotion ? 0 : 3
    VStack(spacing: 6) {
      Text(now, format: .dateTime.weekday(.wide).month(.abbreviated).day())
        .font(.title3).foregroundStyle(.white.opacity(0.78))
      Text(now, format: .dateTime.hour().minute())
        .font(.system(size: 86, weight: .light, design: .rounded).monospacedDigit())
        .lineLimit(1).minimumScaleFactor(0.35)
      Text(weather).font(.title2).foregroundStyle(HomeSurface.ember)
    }
    .multilineTextAlignment(.center)
    .padding(5)
    .offset(x: shift * CGFloat(phase % 3 - 1), y: shift * CGFloat(phase / 3 - 1))
    .accessibilityElement(children: .combine)
  }
}
