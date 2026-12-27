import SwiftUI

struct DeviceRow: Decodable, Identifiable {
  let id, name, area, group, kind, state: String
  let online: Bool
  let actions: [DeviceAction]
}
struct DeviceAction: Decodable, Identifiable {
  let id, label, value: String
  let options: [String]
  let min, max, step: Double?
}

private enum Palette {
  static let ink = Color(red: 0.035, green: 0.05, blue: 0.09)
  static let panel = Color(red: 0.07, green: 0.10, blue: 0.17)
  static let blue = Color(red: 0.40, green: 0.68, blue: 1.0)
  static let text = Color(red: 0.89, green: 0.93, blue: 1.0)
  static let dim = Color(red: 0.56, green: 0.64, blue: 0.77)
  static let live = Color(red: 0.42, green: 0.88, blue: 0.80)
  static let off = Color(red: 1.0, green: 0.56, blue: 0.47)
}

/// Focus-aware style: visible ring on tvOS / macOS keyboard focus, dimmed when disabled.
private struct ChipStyle: ButtonStyle {
  enum Look { case normal, selected, prominent, flat }
  var look: Look = .normal
  func makeBody(configuration: Configuration) -> some View {
    ChipBody(c: configuration, look: look)
  }

  private struct ChipBody: View {
    let c: ButtonStyleConfiguration
    let look: Look
    @Environment(\.isFocused) private var focused
    @Environment(\.isEnabled) private var enabled
    var body: some View {
      let filled = look == .selected || look == .prominent
      let flat = look == .flat
      let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
      c.label.font(.callout.weight(.semibold))
        .padding(.horizontal, flat ? 6 : 14).padding(.vertical, flat ? 4 : 9)
        .foregroundStyle(filled ? Palette.ink : Palette.text)
        .background(
          shape.fill(filled ? Palette.blue : Palette.blue.opacity(flat && !focused ? 0 : 0.14))
        )
        .overlay(
          shape.stroke(
            focused ? Palette.text : Palette.blue.opacity(flat ? 0 : 0.35),
            lineWidth: focused ? 2.5 : 1)
        )
        .contentShape(shape)
        .scaleEffect(c.isPressed ? 0.97 : (focused && !flat ? 1.05 : 1))
        .opacity(enabled ? 1 : 0.4)
        .animation(.easeOut(duration: 0.15), value: focused)
    }
  }
}

/// Pure view. Every control only calls `review(rowID, actionID, value)`; the parent confirms and executes.
struct DevicePicker: View {
  let rows: [DeviceRow]
  let group: String
  let busy: Bool
  let review: (String, String, String) -> Void

  @State private var query = ""
  @State private var expanded: Set<String> = []
  @State private var drafts: [String: Double] = [:]

  private static let titles = [
    "first": "First thermostat", "second": "Second thermostat", "vehicle": "Vehicle",
  ]
  private static let posix = Locale(identifier: "en_US_POSIX")
  private var isCatalog: Bool { group.isEmpty }

  private var visible: [DeviceRow] {
    if !isCatalog { return rows.filter { $0.group == group } }
    let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
    return q.isEmpty
      ? rows
      : rows.filter {
        $0.area.localizedCaseInsensitiveContains(q) || $0.name.localizedCaseInsensitiveContains(q)
      }
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      HStack {
        Text(isCatalog ? "Devices" : Self.titles[group] ?? "Devices").font(.title2.bold())
          .foregroundStyle(Palette.text)
        Spacer()
        if busy {
          ProgressView()
          Text("Working…").font(.caption).foregroundStyle(Palette.dim)
        }
      }.accessibilityElement(children: .combine)
      if isCatalog { search }
      if !isCatalog && Self.titles[group] == nil {
        note("Unknown group.", icon: "questionmark.circle")
      } else if visible.isEmpty {
        note(isCatalog ? "No matching devices." : "No devices in this group.", icon: "tray")
      } else {
        LazyVStack(spacing: 10) { ForEach(visible) { card($0) } }
      }
    }
    .padding(18)
    .frame(maxWidth: 1100, alignment: .leading)
    .background(Palette.ink, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    .frame(maxWidth: .infinity)
    .tint(Palette.blue)
    .environment(\.colorScheme, .dark)
  }

  private var search: some View {
    HStack(spacing: 8) {
      Image(systemName: "magnifyingglass").foregroundStyle(Palette.dim).accessibilityHidden(true)
      TextField("Search room or device", text: $query)

        #if !os(tvOS)
          .textFieldStyle(.plain)
        #endif
        .foregroundStyle(Palette.text)
    }
    .padding(10)
    .background(Palette.panel, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    .frame(maxWidth: 420)
  }

  private func card(_ r: DeviceRow) -> some View {
    let open = !isCatalog || expanded.contains(r.id)
    return VStack(alignment: .leading, spacing: 12) {
      if isCatalog {
        Button {
          withAnimation(.easeOut(duration: 0.2)) { expanded.formSymmetricDifference([r.id]) }
        } label: {
          summary(r, open: open)
        }
        .buttonStyle(ChipStyle(look: .flat))
        .accessibilityHint(open ? "Collapse details" : "Expand details")
      } else {
        summary(r, open: true)
      }
      if open { details(r) }
    }
    .padding(12)
    .background(Palette.panel, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    .overlay(
      RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(
        r.online ? Palette.blue.opacity(0.2) : Palette.off.opacity(0.55)))
  }

  private func summary(_ r: DeviceRow, open: Bool) -> some View {
    HStack(spacing: 10) {
      Image(systemName: r.online ? "circle.fill" : "wifi.slash").font(.caption2).foregroundStyle(
        r.online ? Palette.live : Palette.off)
      VStack(alignment: .leading, spacing: 2) {
        Text(r.name).font(.headline).foregroundStyle(Palette.text)
        Text(
          [r.area, r.kind.replacingOccurrences(of: "_", with: " ")].filter { !$0.isEmpty }.joined(
            separator: " · ")
        ).font(.caption).foregroundStyle(Palette.dim)
      }
      Spacer(minLength: 8)
      Text(r.online ? r.state : "Offline").font(.subheadline.monospacedDigit()).foregroundStyle(
        r.online ? Palette.blue : Palette.off)
      if isCatalog {
        Image(systemName: open ? "chevron.up" : "chevron.down").foregroundStyle(Palette.dim)
          .accessibilityHidden(true)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .accessibilityElement(children: .combine)
  }

  private func details(_ r: DeviceRow) -> some View {
    VStack(alignment: .leading, spacing: 14) {
      if !r.online {
        note(
          "Controls are unavailable until this device reconnects.", icon: "wifi.slash",
          color: Palette.off)
      } else if r.actions.isEmpty {
        note("No actions available.", icon: "minus.circle")
      } else {
        note(
          "Controls open a review step. Nothing runs until you confirm.", icon: "checkmark.shield")
        ForEach(r.actions) { action(r, $0) }.disabled(busy)
      }
    }
  }

  @ViewBuilder private func action(_ r: DeviceRow, _ a: DeviceAction) -> some View {
    if !a.options.isEmpty {
      VStack(alignment: .leading, spacing: 8) {
        Text(a.label).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.dim)
        LazyVGrid(
          columns: [GridItem(.adaptive(minimum: 120), spacing: 8)], alignment: .leading, spacing: 8
        ) {
          ForEach(Array(a.options.enumerated()), id: \.offset) { _, o in
            Button(o) { send(r, a, o) }
              .buttonStyle(ChipStyle(look: o == a.value ? .selected : .normal))
              .accessibilityLabel("\(a.label): \(o)")
              .accessibilityAddTraits(o == a.value ? .isSelected : [])
          }
        }
      }
    } else if a.min == nil {
      Button {
        send(r, a, "")
      } label: {
        Label("\(a.label)…", systemImage: "arrow.right.circle")
      }
      .buttonStyle(ChipStyle())
      .accessibilityHint("Opens review. Does not run yet.")
    } else if let lo = a.min, let hi = a.max, let st = a.step, st > 0, hi >= lo, lo.isFinite,
      hi.isFinite, st.isFinite
    {
      numeric(r, a, lo, hi, st)
    } else {
      note("\(a.label): unsupported control.", icon: "exclamationmark.triangle")
    }
  }

  private func numeric(_ r: DeviceRow, _ a: DeviceAction, _ lo: Double, _ hi: Double, _ st: Double)
    -> some View
  {
    let key = "\(r.id)\u{1F}\(a.id)\u{1F}\(a.value)"  // draft resets when the parent reports a new value
    let v = drafts[key] ?? quantize(Double(a.value) ?? lo, lo, hi, st)
    let shown = format(v, st)
    return VStack(alignment: .leading, spacing: 8) {
      Text(a.label).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.dim)
      HStack(spacing: 16) {
        Button {
          drafts[key] = quantize(v - st, lo, hi, st)
        } label: {
          Image(systemName: "minus").frame(width: 28, height: 28)
        }
        .buttonStyle(ChipStyle()).disabled(v <= lo).accessibilityLabel("Decrease \(a.label)")
        Text(shown).font(.system(size: 46, weight: .bold, design: .rounded).monospacedDigit())
          .foregroundStyle(Palette.text).lineLimit(1).minimumScaleFactor(0.55)
          .accessibilityLabel(a.label).accessibilityValue(shown)
        Button {
          drafts[key] = quantize(v + st, lo, hi, st)
        } label: {
          Image(systemName: "plus").frame(width: 28, height: 28)
        }
        .buttonStyle(ChipStyle()).disabled(v >= hi).accessibilityLabel("Increase \(a.label)")
      }
      HStack {
        Button {
          send(r, a, shown)
        } label: {
          Label("Review…", systemImage: "checkmark.shield")
        }
        .buttonStyle(ChipStyle(look: .prominent))
        .accessibilityHint("Opens review for \(shown). Does not run yet.")
      }
      Text(
        "Current \(a.value.isEmpty ? "—" : a.value) · range \(format(lo, st))–\(format(hi, st)) · not sent until confirmed"
      )
      .font(.caption).foregroundStyle(Palette.dim)
    }
  }

  private func note(_ s: String, icon: String, color: Color = Palette.dim) -> some View {
    Label(s, systemImage: icon).font(.callout).foregroundStyle(color).padding(.vertical, 4)
  }

  private func send(_ r: DeviceRow, _ a: DeviceAction, _ value: String) {
    guard !busy, r.online else { return }
    review(r.id, a.id, value)
  }

  /// Snap to the grid lo + n·step, staying inside [lo, hi].
  private func quantize(_ v: Double, _ lo: Double, _ hi: Double, _ st: Double) -> Double {
    guard v.isFinite else { return lo }
    var q = lo + ((Swift.min(Swift.max(v, lo), hi) - lo) / st).rounded() * st
    if q > hi + 1e-9 { q -= st }
    return Swift.min(Swift.max(q, lo), hi)
  }

  /// One plain decimal number, POSIX locale, fraction digits taken from the step (0–3).
  private func format(_ v: Double, _ st: Double) -> String {
    let d =
      (0...3).first {
        let s = st * pow(10, Double($0))
        return abs(s - s.rounded()) < 1e-6
      } ?? 3
    let s = String(format: "%.\(d)f", locale: Self.posix, v)
    return s.hasPrefix("-") && Double(s) == 0 ? String(s.dropFirst()) : s
  }
}

private struct DeviceList: Decodable { let devices: [DeviceRow] }
private struct PendingReview: Decodable, Identifiable {
  let review, summary: String
  var id: String { review }
}
struct ControlPanel: View {
  @EnvironmentObject var display: Display
  let group: String
  @State private var rows: [DeviceRow] = []
  @State private var pending: PendingReview?
  @State private var busy = false
  @State private var status = ""
  @State private var job: Task<Void, Never>?

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      HStack {
        Button("Refresh") { request("devices") }.disabled(busy)
        Text(status).font(.callout)
      }
      DevicePicker(rows: rows, group: group, busy: busy) { id, action, value in
        request("review", ["id": id, "action": action, "value": value])
      }
    }
    .onAppear { request("devices") }
    .onDisappear {
      job?.cancel()
      pending = nil
      rows = []
    }
    .alert(item: $pending) { entry in
      Alert(
        title: Text("Confirm device action"),
        message: Text(entry.summary + "\n\nThis will operate the device now."),
        primaryButton: .cancel(),
        secondaryButton: .destructive(Text("Confirm")) {
          request("confirm", ["review": entry.review])
        })
    }
  }

  private func request(_ route: String, _ fields: [String: String]? = nil) {
    guard !busy, let connection = display.connection,
      display.view?.actions.contains("devices") == true
    else { return }
    let source = display.page
    busy = true
    status = ""
    display.signal("activity")
    job = Task { @MainActor in
      defer { busy = false }
      do {
        let data = try await connection.send(route, fields)
        guard !Task.isCancelled, display.page == source, display.view != nil else { return }
        let decoder = JSONDecoder()
        if route == "review" {
          pending = try decoder.decode(PendingReview.self, from: data)
        } else if route == "devices" {
          rows = try decoder.decode(DeviceList.self, from: data).devices
        } else {
          rows = []
          status =
            try decoder.decode([String: String].self, from: data)["message"]
            ?? "Refresh for the latest report."
          let fresh = try await connection.send("devices")
          guard !Task.isCancelled, display.page == source, display.view != nil else { return }
          rows = try decoder.decode(DeviceList.self, from: fresh).devices
        }
      } catch {
        status =
          route == "confirm"
          ? "Result uncertain. Check the device before trying again."
          : "Refresh to check the latest settings and limits."
      }
    }
  }
}
