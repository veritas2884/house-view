import SwiftUI

struct HomeSurface: View {
  let model: HomeSnapshot
  let exterior: Image?
  var vehicle: Image? = nil
  let open: (String) -> Void

  private static let known: [String: (title: String, symbol: String)] = [
    "ask": ("Ask", "sparkles"), "floors": ("Floors", "square.stack.3d.up"),
    "devices": ("Devices", "switch.2"), "voice": ("Talk", "mic"), "lock": ("Lock", "lock"),
  ]
  static let ember = Color(red: 0.63, green: 0.82, blue: 0.96)

  /// Declared actions (if the snapshot provides them) plus lock, de-duplicated, limited to supported routes.
  private var actions: [String] {
    var declared = model.actions
    #if !os(tvOS)
      if declared.contains("ask") { declared.insert("voice", at: 0) }
    #endif
    var seen = Set<String>()
    return (["lock"] + declared.map { $0.lowercased() }).filter {
      Self.known[$0] != nil && seen.insert($0).inserted
    }
  }

  var body: some View {
    GeometryReader { geo in
      let w = geo.size.width
      let wide = w > 960 && w > geo.size.height
      let pad = min(max(16, w * 0.027), 54)
      let heroHeight =
        wide ? min(max(geo.size.height * 0.50, 260), 600) : max(255, min(w * 0.65, 540))
      ScrollView {
        VStack(alignment: .leading, spacing: pad * 0.75) {
          hero(height: heroHeight)
          shortcuts(width: w)
          if wide {
            HStack(alignment: .top, spacing: pad) {
              insights.frame(maxWidth: w * 0.36, alignment: .leading)
              controls(columns: w >= 1450 ? 4 : 2)
            }
          } else {
            insights
            controls(columns: w < 360 ? 1 : 2)
          }
        }
        .padding(pad)
      }
    }
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.04, green: 0.04, blue: 0.08), Color(red: 0.08, green: 0.06, blue: 0.12),
        ],
        startPoint: .top, endPoint: .bottom
      ).ignoresSafeArea()
    )
    .environment(\.colorScheme, .dark)
  }

  private func hero(height: CGFloat) -> some View {
    ZStack(alignment: .bottomLeading) {
      Color.clear.overlay {
        if let exterior {
          exterior.resizable().scaledToFill().blur(radius: 36).opacity(0.26)
          exterior.resizable().scaledToFit().overlay {
            if let paths = model.particles, !paths.isEmpty {
              SkyLayer(particles: paths, snow: model.snow ?? false)
            }
          }
        } else {
          DuskHouse()
        }
      }
      .clipped()
      LinearGradient(
        colors: [.clear, .black.opacity(0.2), .black.opacity(0.82)], startPoint: .top,
        endPoint: .bottom)
      HStack(alignment: .bottom, spacing: 16) {
        VStack(alignment: .leading, spacing: 6) {
          Text(model.title).font(.largeTitle.weight(.semibold)).lineLimit(2).minimumScaleFactor(0.6)
          Text(model.condition).font(.title3).foregroundStyle(.white.opacity(0.75)).lineLimit(1)
        }
        Spacer(minLength: 12)
        VStack(alignment: .trailing, spacing: 2) {
          Text(model.temperature)
            .font(.system(size: min(max(height * 0.16, 40), 104), weight: .thin, design: .rounded))
            .lineLimit(1).minimumScaleFactor(0.5)
          TimelineView(.periodic(from: .now, by: 30)) { context in
            Text(context.date, format: .dateTime.hour().minute())
              .font(.headline.monospacedDigit()).foregroundStyle(.white.opacity(0.8))
          }
        }
      }
      .foregroundStyle(.white)
      .padding(min(max(height * 0.07, 18), 40))
    }
    .frame(height: height)
    .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
    .overlay(
      RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(.white.opacity(0.08))
    )
    .shadow(color: .black.opacity(0.5), radius: 30, y: 16)
    .accessibilityElement(children: .combine)
  }

  @ViewBuilder private var insights: some View {
    let lines = Array(model.insights.prefix(3))
    if !lines.isEmpty {
      VStack(alignment: .leading, spacing: 14) {
        Text("Insights").font(.caption.weight(.semibold)).textCase(.uppercase).tracking(2)
          .foregroundStyle(.white.opacity(0.5))
        ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
          HStack(alignment: .top, spacing: 12) {
            Circle().fill(Self.ember).frame(width: 6, height: 6).padding(.top, 8)
            Text(line).foregroundStyle(.white.opacity(0.88)).fixedSize(
              horizontal: false, vertical: true)
          }
        }
      }
      .padding(22)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(RoundedRectangle(cornerRadius: 22, style: .continuous).fill(.white.opacity(0.05)))
    }
  }

  private func controls(columns: Int) -> some View {
    VStack(alignment: .leading, spacing: 16) {
      if !model.tiles.isEmpty {
        LazyVGrid(
          columns: Array(
            repeating: GridItem(.flexible(), spacing: 14), count: min(model.tiles.count, columns)),
          spacing: 14
        ) {
          ForEach(model.tiles) { tile in
            Button {
              open(tile.id)
            } label: {
              FocusCard {
                VStack(alignment: .leading, spacing: 6) {
                  Text(tile.label).font(.caption.weight(.semibold)).textCase(.uppercase).tracking(
                    1.5
                  )
                  .foregroundStyle(.white.opacity(0.6)).lineLimit(1)
                  if ["first", "second"].contains(tile.id) {
                    ZStack {
                      Circle().fill(.black).overlay(
                        Circle().strokeBorder(
                          AngularGradient(
                            colors: [
                              Color(red: 0.62, green: 0.43, blue: 0.23), .white,
                              Color(red: 0.78, green: 0.62, blue: 0.38), .white,
                              Color(red: 0.62, green: 0.43, blue: 0.23),
                            ], center: .center), lineWidth: 9))
                      Text(tile.value).font(.title.weight(.medium)).lineLimit(1).minimumScaleFactor(
                        0.5
                      ).padding(11)
                    }.frame(width: 110, height: 110)
                  } else {
                    if tile.id == "vehicle", let vehicle {
                      vehicle.resizable().scaledToFit().frame(maxHeight: 92)
                    }
                    Text(tile.value).font(.system(.title, design: .rounded).weight(.light))
                      .foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.6)
                  }
                  Text(tile.detail).font(.footnote).foregroundStyle(.white.opacity(0.55)).lineLimit(
                    2)
                }
              }
            }
            .buttonStyle(.plain)
          }
        }
      }
    }
    .frame(maxWidth: .infinity)
  }

  private func shortcuts(width: CGFloat) -> some View {
    let count = width < 565 ? min(2, actions.count) : actions.count
    return VStack {
      LazyVGrid(
        columns: Array(repeating: GridItem(.flexible(), spacing: 12), count: count), spacing: 12
      ) {
        ForEach(actions, id: \.self) { key in
          Button {
            open(key)
          } label: {
            FocusCard {
              Label(Self.known[key]?.title ?? key, systemImage: Self.known[key]?.symbol ?? "circle")
                .font(.headline).foregroundStyle(.white).lineLimit(1)
            }
          }
          .buttonStyle(.plain)
        }
      }
    }
    .frame(maxWidth: .infinity)
  }
}

/// Card face that reacts to native focus (tvOS remote, macOS/iPadOS keyboard focus).
private struct FocusCard<Content: View>: View {
  @Environment(\.isFocused) private var focused
  @ViewBuilder let content: Content

  var body: some View {
    let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
    content
      .padding(.vertical, 16).padding(.horizontal, 18)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(shape.fill(.white.opacity(focused ? 0.18 : 0.06)))
      .overlay(
        shape.strokeBorder(
          focused ? HomeSurface.ember : .white.opacity(0.08), lineWidth: focused ? 2 : 1)
      )
      .contentShape(shape)
      .scaleEffect(focused ? 1.05 : 1)
      .shadow(color: .black.opacity(focused ? 0.45 : 0), radius: 18, y: 10)
      .animation(.easeOut(duration: 0.18), value: focused)
  }
}

/// Fallback exterior: a multi-gable house under a dusk sky, drawn entirely in Canvas.
private struct DuskHouse: View {
  var body: some View {
    Canvas { ctx, size in
      let w = size.width
      let h = size.height
      let ground = h * 0.82
      let sky = Gradient(colors: [
        Color(red: 0.06, green: 0.12, blue: 0.20), Color(red: 0.22, green: 0.32, blue: 0.45),
        Color(red: 0.64, green: 0.73, blue: 0.79),
      ])
      ctx.fill(
        Path(CGRect(origin: .zero, size: size)),
        with: .linearGradient(sky, startPoint: .zero, endPoint: CGPoint(x: 0, y: ground)))
      func fract(_ v: Double) -> CGFloat { CGFloat(abs(v).truncatingRemainder(dividingBy: 1)) }
      for i in 0..<70 {
        let x = fract(sin(Double(i) * 12.9898) * 43758.5453) * w
        let y = fract(sin(Double(i) * 78.233) * 24634.6345) * ground * 0.5
        let r = 0.6 + fract(Double(i) * 0.37) * 1.2
        ctx.fill(
          Path(ellipseIn: CGRect(x: x, y: y, width: r, height: r)),
          with: .color(.white.opacity(0.35 + Double(fract(Double(i) * 0.61)) * 0.5)))
      }
      let mr = min(w, h) * 0.045
      let moon = CGPoint(x: w * 0.8, y: h * 0.2)
      var halo = ctx
      halo.addFilter(.blur(radius: mr * 1.5))
      halo.fill(
        Path(
          ellipseIn: CGRect(x: moon.x - mr * 2, y: moon.y - mr * 2, width: mr * 4, height: mr * 4)),
        with: .color(.white.opacity(0.25)))
      ctx.fill(
        Path(ellipseIn: CGRect(x: moon.x - mr, y: moon.y - mr, width: mr * 2, height: mr * 2)),
        with: .color(Color(red: 1, green: 0.96, blue: 0.88)))
      var hills = Path()
      hills.move(to: CGPoint(x: 0, y: ground - h * 0.06))
      hills.addQuadCurve(
        to: CGPoint(x: w * 0.55, y: ground - h * 0.04),
        control: CGPoint(x: w * 0.25, y: ground - h * 0.16))
      hills.addQuadCurve(
        to: CGPoint(x: w, y: ground - h * 0.08), control: CGPoint(x: w * 0.8, y: ground - h * 0.14))
      hills.addLine(to: CGPoint(x: w, y: h))
      hills.addLine(to: CGPoint(x: 0, y: h))
      hills.closeSubpath()
      ctx.fill(hills, with: .color(Color(red: 0.16, green: 0.10, blue: 0.22)))
      ctx.fill(
        Path(CGRect(x: 0, y: ground, width: w, height: h - ground)),
        with: .color(Color(red: 0.06, green: 0.05, blue: 0.09)))

      let W = min(w * 0.64, h * 1.15)
      let H = W * 0.42
      let x0 = (w - W) / 2
      let wall = Color(red: 0.11, green: 0.09, blue: 0.15)
      let roof = Color(red: 0.05, green: 0.04, blue: 0.08)
      let warm = Color(red: 0.97, green: 0.92, blue: 0.82)
      func window(_ r: CGRect) {
        var glow = ctx
        glow.addFilter(.blur(radius: r.width * 0.5))
        glow.fill(
          Path(r.insetBy(dx: -r.width * 0.25, dy: -r.width * 0.25)),
          with: .color(warm.opacity(0.55)))
        ctx.fill(Path(roundedRect: r, cornerRadius: 2), with: .color(warm))
        var bars = Path()
        bars.move(to: CGPoint(x: r.midX, y: r.minY))
        bars.addLine(to: CGPoint(x: r.midX, y: r.maxY))
        bars.move(to: CGPoint(x: r.minX, y: r.midY))
        bars.addLine(to: CGPoint(x: r.maxX, y: r.midY))
        ctx.stroke(bars, with: .color(wall), lineWidth: max(1, r.width * 0.07))
      }
      func gable(_ a: CGFloat, _ b: CGFloat, wallTop: CGFloat, peak: CGFloat, door: Bool = false) {
        let l = x0 + a * W
        let r = x0 + b * W
        let top = ground - wallTop * H
        let apex = ground - peak * H
        ctx.fill(Path(CGRect(x: l, y: top, width: r - l, height: ground - top)), with: .color(wall))
        var p = Path()
        p.move(to: CGPoint(x: l - W * 0.025, y: top))
        p.addLine(to: CGPoint(x: (l + r) / 2, y: apex))
        p.addLine(to: CGPoint(x: r + W * 0.025, y: top))
        p.closeSubpath()
        ctx.fill(p, with: .color(roof))
        let ww = (r - l) * 0.17
        let wh = (ground - top) * 0.3
        for f: CGFloat in door ? [0.22, 0.78] : [0.3, 0.7] {
          window(
            CGRect(
              x: l + (r - l) * f - ww / 2, y: top + (ground - top) * 0.22, width: ww, height: wh))
        }
        let attic = ww * 0.7
        window(
          CGRect(
            x: (l + r) / 2 - attic / 2, y: top - (top - apex) * 0.55, width: attic, height: attic))
        if door {
          let dw = (r - l) * 0.16
          let dh = (ground - top) * 0.48
          ctx.fill(
            Path(
              roundedRect: CGRect(x: (l + r) / 2 - dw / 2, y: ground - dh, width: dw, height: dh),
              cornerRadius: 3),
            with: .color(warm.opacity(0.85)))
        }
      }
      ctx.fill(
        Path(CGRect(x: x0 + W * 0.56, y: ground - H * 1.12, width: W * 0.05, height: H * 0.4)),
        with: .color(roof))
      gable(0.0, 0.34, wallTop: 0.45, peak: 0.8)
      gable(0.64, 1.0, wallTop: 0.5, peak: 0.86)
      gable(0.27, 0.71, wallTop: 0.62, peak: 1.12, door: true)
      for (cx, s) in [(0.08 as CGFloat, 0.9 as CGFloat), (0.93, 1.1)] {
        let tw = W * 0.14 * s
        let th = H * 1.1 * s
        let tx = cx * w
        ctx.fill(
          Path(ellipseIn: CGRect(x: tx - tw / 2, y: ground - th, width: tw, height: th)),
          with: .color(Color(red: 0.04, green: 0.04, blue: 0.07)))
      }
    }
    .accessibilityHidden(true)
  }
}
