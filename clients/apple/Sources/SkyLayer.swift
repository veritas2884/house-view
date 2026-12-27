import Foundation
import SwiftUI

struct SkyLayer: View {
  let particles: [Track]
  let snow: Bool

  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    content
      .clipped()
      .allowsHitTesting(false)
      .accessibilityHidden(true)
  }

  @ViewBuilder
  private var content: some View {
    if reduceMotion {
      sky(at: 0)
    } else {
      TimelineView(.animation(minimumInterval: 1.0 / 24.0, paused: false)) { timeline in
        sky(at: timeline.date.timeIntervalSince1970)
      }
    }
  }

  private func sky(at time: Double) -> some View {
    let particles = particles
    let snow = snow
    return Canvas(opaque: false, rendersAsynchronously: true) { context, size in
      SkyRenderer.draw(in: &context, size: size, particles: particles, snow: snow, time: time)
    }
  }
}

private enum SkyRenderer {
  static let levels = 6

  static func draw(
    in context: inout GraphicsContext, size: CGSize, particles: [Track], snow: Bool, time: Double
  ) {
    let w = Double(size.width)
    let h = Double(size.height)
    guard w > 1, h > 1, !particles.isEmpty else { return }
    context.clip(to: Path(CGRect(origin: .zero, size: size)))

    let unit = max(0.5, min(w, h) / 360.0)
    let fall = snow ? 0.76 : 0.86
    var primary = [Path](repeating: Path(), count: levels)
    var rings = [Path](repeating: Path(), count: levels)
    var drops = [Path](repeating: Path(), count: levels)

    for t in particles {
      guard t.period.isFinite, t.period > 0.05,
        t.x.isFinite, t.y.isFinite, t.dx.isFinite, t.dy.isFinite
      else { continue }
      let s = min(max(t.size.isFinite ? t.size : 1, 0.4), 1.5)
      let phase = t.phase.isFinite ? t.phase : 0
      let c = fract(time / t.period + phase)
      let sx = t.x * w
      let sy = t.y * h
      let vx = t.dx * w
      let vy = t.dy * h
      let ex = sx + vx
      let ey = sy + vy
      let weight = 0.55 + 0.45 * (s - 0.4) / 1.1

      if snow {
        let r = (0.9 + 1.1 * s) * unit
        if c < fall {
          let u = c / fall
          let env = min(1, (1 - u) * 4)
          let sway = sin(2 * Double.pi * (u * 1.3 + phase)) * 3.5 * unit * s * env
          let px = sx + vx * u + sway
          let py = sy + vy * u
          if let i = level(smooth(min(1, u / 0.12)) * weight) {
            primary[i].addEllipse(in: CGRect(x: px - r, y: py - r, width: 2 * r, height: 2 * r))
          }
        } else {
          let v = (c - fall) / (1 - fall)
          let k = smooth(min(1, v / 0.2))
          let cw = r * (2 + 0.8 * k)
          let ch = r * (2 - 1.2 * k)
          let cy = ey - ch / 2 + r * (1 - k)
          let fade = 1 - smooth(max(0, (v - 0.4) / 0.6))
          if let i = level(weight * fade) {
            primary[i].addEllipse(in: CGRect(x: ex - cw / 2, y: cy - ch / 2, width: cw, height: ch))
          }
        }
      } else {
        if c < fall {
          let u = c / fall
          let len = hypot(vx, vy)
          let ux = len > 0.001 ? vx / len : 0
          let uy = len > 0.001 ? vy / len : 1
          let hx = sx + vx * u
          let hy = sy + vy * u
          let tail = min((6 + 8 * s) * unit, u * len)
          if tail > 0.25, let i = level(smooth(min(1, u / 0.12)) * weight) {
            primary[i].move(to: CGPoint(x: hx - ux * tail, y: hy - uy * tail))
            primary[i].addLine(to: CGPoint(x: hx, y: hy))
          }
        } else {
          let v = (c - fall) / (1 - fall)
          let e = 1 - (1 - v) * (1 - v)
          let fade = (1 - v) * (1 - v) * weight
          if let i = level(fade) {
            let rx = (1.5 + 5 * e) * unit * s
            let ry = rx * 0.32
            rings[i].addEllipse(in: CGRect(x: ex - rx, y: ey - ry, width: 2 * rx, height: 2 * ry))
            let lift = sin(Double.pi * v) * 3.5 * unit * s
            let dr = 0.55 * unit * (0.6 + 0.4 * s)
            for side in stride(from: -1.0, through: 1.0, by: 2.0) {
              let qx = ex + side * (1 + 4.5 * e) * unit * s
              let qy = ey - lift
              drops[i].addEllipse(in: CGRect(x: qx - dr, y: qy - dr, width: 2 * dr, height: 2 * dr))
            }
          }
        }
      }
    }

    let rain = Color(red: 0.86, green: 0.91, blue: 1.0)
    let dropStyle = StrokeStyle(lineWidth: unit, lineCap: .round)
    let ringStyle = StrokeStyle(lineWidth: 0.8 * unit, lineCap: .round)
    for i in 0..<levels {
      let lv = (Double(i) + 0.5) / Double(levels)
      if snow {
        if !primary[i].isEmpty {
          context.fill(primary[i], with: .color(Color.white.opacity(0.85 * lv)))
        }
      } else {
        if !primary[i].isEmpty {
          context.stroke(primary[i], with: .color(rain.opacity(0.42 * lv)), style: dropStyle)
        }
        if !rings[i].isEmpty {
          context.stroke(rings[i], with: .color(rain.opacity(0.32 * lv)), style: ringStyle)
        }
        if !drops[i].isEmpty {
          context.fill(drops[i], with: .color(rain.opacity(0.38 * lv)))
        }
      }
    }
  }

  private static func level(_ a: Double) -> Int? {
    guard a > 0.03 else { return nil }
    return min(levels - 1, Int(min(a, 1) * Double(levels)))
  }

  private static func fract(_ v: Double) -> Double {
    v - floor(v)
  }

  private static func smooth(_ x: Double) -> Double {
    let c = min(max(x, 0), 1)
    return c * c * (3 - 2 * c)
  }
}
