import SwiftUI
import UniformTypeIdentifiers

#if os(macOS)
  @main struct HouseEntry {
    @MainActor static func main() async {
      let args = CommandLine.arguments.dropFirst()
      if args.count == 1, let mode = args.first,
        ["--check-invitation", "--pair-invitation"].contains(mode)
      {
        exit(await MacSetup.run(save: mode == "--pair-invitation"))
      }
      HouseApp.main()
    }
  }
#else
  @main struct HouseEntry {
    @MainActor static func main() { HouseApp.main() }
  }
#endif

struct HouseApp: App {
  @StateObject var display = Display()
  var body: some Scene {
    #if os(macOS)
      Window("House View", id: "home") {
        HouseRoot().environmentObject(display).frame(minWidth: 560, minHeight: 530)
      }
      .defaultSize(width: 1240, height: 840)
    #else
      WindowGroup { HouseRoot().environmentObject(display) }
    #endif
  }
}

struct HouseRoot: View {
  @EnvironmentObject private var display: Display
  @Environment(\.scenePhase) var scene
  @State private var invitation = ""
  @State private var pin = ""
  @State private var draft = ""
  @State private var importing = false
  @State private var forgetting = false

  var body: some View {
    ZStack {
      LinearGradient(
        colors: [Color(red: 0.09, green: 0.16, blue: 0.24), .black], startPoint: .top,
        endPoint: .bottomTrailing
      ).ignoresSafeArea()
      if let model = display.view {
        if display.page.isEmpty {
          HomeSurface(
            model: model, exterior: display.pictures["exterior"],
            vehicle: display.pictures["vehicle"]
          ) { key in
            if key == "voice" {
              display.open("ask")
              display.ask()
            } else {
              display.open(key)
            }
          }
        } else {
          detail(model)
        }
        if !display.notice.isEmpty {
          VStack {
            Text("House update · " + display.notice).font(.title2)
            Button("Review") {
              display.open(display.notice == "charger" ? "vehicle" : "system")
              display.notice = ""
            }
            if model.actions.contains("ask") {
              Button("Answer locally") {
                let words = display.notice == "charger" ? "How is charging?" : "How are my backups?"
                display.notice = ""
                display.open("ask")
                display.ask(words, readAloud: true)
              }
            }
            Button("Dismiss") { display.notice = "" }
          }.padding(38).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 24))
        }
      } else {
        gate
      }
    }
    .preferredColorScheme(.dark)
    .foregroundStyle(.white).tint(HomeSurface.ember)
    .onChange(of: scene) { _, next in
      #if os(macOS)
        let leaveScreen = next != .active
      #else
        let leaveScreen = next == .background
      #endif
      if leaveScreen {
        draft = ""
        pin = ""
        invitation = ""
        forgetting = false
        display.lock()
      } else if next == .active {
        display.refresh()
      }
    }
    .onChange(of: display.page) { _, _ in draft = "" }
    .task {
      while !Task.isCancelled {
        display.refresh()
        try? await Task.sleep(for: .seconds(120))
      }
    }
    #if os(tvOS)
      .onExitCommand {
        if !display.page.isEmpty { display.open("") } else { display.lock() }
      }
    #else
      .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
        guard case .success(let file) = result else { return }
        let scoped = file.startAccessingSecurityScopedResource()
        defer { if scoped { file.stopAccessingSecurityScopedResource() } }
        guard (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 999) ?? 999 < 512,
          let text = try? String(contentsOf: file, encoding: .utf8)
        else {
          display.status = "Choose a House View invitation."
          return
        }
        display.pair(text)
      }
    #endif
  }

  var gate: some View {
    ScrollView {
      VStack(spacing: 22) {
        if display.connection != nil {
          LockedClock(
            temperature: display.weather?.temperature, condition: display.weather?.condition)
          SecureField("Screen PIN", text: $pin)
            #if os(iOS)
              .keyboardType(.numberPad)
            #endif
            .onSubmit { unlock() }
          Button("Unlock") { unlock() }.disabled(display.busy || !(6...12).contains(pin.count))
          Button("Forget this display") { forgetting = true }
            .confirmationDialog(
              "A new invitation will be required. Revoke lost screens on the gateway.",
              isPresented: $forgetting
            ) {
              Button("Forget", role: .destructive) {
                pin = ""
                display.lock(forget: true)
              }
            }
        } else {
          Image(systemName: "house.lodge").font(.system(size: 54, weight: .thin)).foregroundStyle(
            HomeSurface.ember)
          Text("House View").font(.largeTitle.weight(.semibold))
          Text(
            "Pair this screen with your own home. Create a one-use invitation on the home computer."
          ).multilineTextAlignment(.center)
          #if !os(tvOS)
            Button("Choose invitation file") { importing = true }.disabled(display.busy)
          #endif
          Button("Explore a sample home") {
            if let url = Bundle.main.url(forResource: "Birch", withExtension: "json"),
              let data = try? Data(contentsOf: url)
            {
              invitation = ""
              try? display.accept(data)
            }
          }.disabled(display.busy)
          SecureField("Paste private invitation", text: $invitation)
          Button("Pair screen") {
            display.pair(invitation)
            invitation = ""
          }.disabled(invitation.isEmpty || display.busy)
        }
        if display.busy { ProgressView() }
        Text(display.status).multilineTextAlignment(.center)
      }.padding(display.connection == nil ? 40 : 24).frame(maxWidth: 620).background(
        .ultraThinMaterial, in: RoundedRectangle(cornerRadius: 32)
      )
      .frame(maxWidth: .infinity).padding(.vertical, display.connection == nil ? 65 : 24).padding(
        .horizontal, 20)
    }.controlSize(.large)
  }

  func unlock() {
    display.unlock(pin)
    pin = ""
  }

  func detail(_ model: HomeSnapshot) -> some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 26) {
        HStack {
          Button("Home") { display.open("") }
          Spacer()
          Button("Lock") { display.lock() }
        }
        if display.page == "devices" && model.actions.contains("devices") {
          ControlPanel(group: "")
        } else if display.page == "ask" {
          talk
        } else if display.page == "floors" {
          Text("Floors").font(.largeTitle)
          ForEach(Array(model.floors.indices.reversed()), id: \.self) { index in
            let key = "floor" + String(index)
            Button {
              display.open(key)
            } label: {
              HStack {
                if let img = display.pictures[key] {
                  img.resizable().scaledToFit().frame(maxHeight: 200)
                }
                Spacer()
                Text(model.floors[index]).font(.title2)
                Image(systemName: "chevron.forward")
              }.padding()
            }
          }
        } else if let index = Int(display.page.dropFirst(5)), model.floors.indices.contains(index) {
          Button("All floors") { display.open("floors") }
          Text(model.floors[index]).font(.title)
          if let img = display.pictures[display.page] {
            img.resizable().scaledToFit().overlay {
              if let pin = model.pins?[index],
                let zone = model.tiles.first(where: { $0.id == pin.zone })
              {
                GeometryReader { geo in
                  Button(zone.value) { display.open(zone.id) }
                    .padding(6).background(.black.opacity(0.75), in: Capsule())
                    .position(x: geo.size.width * pin.x / 100, y: geo.size.height * pin.y / 100)
                }
              }
            }
          }
        } else if let tile = model.tiles.first(where: { $0.id == display.page }) {
          Text(tile.label).font(.largeTitle)
          if let image = display.pictures[tile.id] {
            image.resizable().scaledToFit().frame(maxHeight: 235)
          }
          ForEach(model.details[tile.id] ?? [], id: \.self) { line in Text(line).font(.title3) }
          if model.canReceive && tile.id == "system" {
            Toggle("Local updates while unlocked", isOn: $display.opted)
              .onChange(of: display.opted) { _, v in
                display.signal(v ? "allow-local-calls" : "mute")
              }
          }
          if model.actions.contains("devices") && tile.id != "system" {
            ControlPanel(group: tile.id).id(tile.id)
          } else if let url = model.controlURL, tile.id != "system",
            ["http", "https"].contains(url.scheme ?? "")
          {
            #if os(tvOS)
              Text(
                "For controls, open the signed-in Home Assistant dashboard on a phone or tablet.")
            #else
              Link("Controls in Home Assistant", destination: url)
            #endif
          }
        }
      }.frame(maxWidth: 1100, alignment: .leading).padding(36).frame(maxWidth: .infinity)
    }.controlSize(.large)
  }

  @ViewBuilder var talk: some View {
    Text("Ask home").font(.largeTitle)
    if !display.question.isEmpty { Text(display.question).foregroundStyle(.secondary) }
    if !display.answer.isEmpty {
      Text(display.answer).font(.title3).fixedSize(horizontal: false, vertical: true)
    }
    if display.phase.isEmpty {
      #if !os(tvOS)
        Button("Talk") { display.ask() }
        Button("Start conversation") { display.ask(continuous: true) }
      #else
        Text("Use Siri Remote dictation in the question field or type.")
      #endif
      TextField("Ask about your home", text: $draft).onSubmit { submit() }
        .onChange(of: draft) { _, value in if !value.isEmpty { display.signal("activity") } }
      Button("Send") { submit() }.disabled(draft.isEmpty)
      #if os(tvOS)
        Button("Send and read aloud") {
          display.ask(String(draft.prefix(800)), readAloud: true)
          draft = ""
        }.disabled(draft.isEmpty)
      #endif
    } else {
      Text(display.phase + "…")
      if display.phase == "Listening" { Button("Stop and send") { display.voice.finish() } }
      Button("End conversation") { display.stop() }
    }
  }
  func submit() {
    if !draft.isEmpty {
      display.ask(String(draft.prefix(800)))
      draft = ""
    }
  }
}
