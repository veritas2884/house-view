#if os(macOS)
  import Foundation
  import Security

  // The owner's helper supplies an invitation and PIN over a private pipe. No
  // address, PIN or token is accepted on the command line or printed.
  enum MacSetup {
    static func run(save: Bool) async -> Int32 {
      var input = stat()
      guard fstat(STDIN_FILENO, &input) == 0, input.st_mode & S_IFMT == S_IFIFO,
        let ticket = readLine(), ticket.count < 512, let pin = readLine(),
        pin.wholeMatch(of: #/[0-9]{6,12}/#) != nil
      else { return 10 }
      if save {
        // Refuse to touch existing enrollment, even if Keychain is locked.
        guard SecItemCopyMatching(Identity.query as CFDictionary, nil) == errSecItemNotFound
        else { return 11 }
      }
      var step: Int32 = 12
      var unlocked: Connection?
      do {
        let (base, code) = try Identity.ticket(ticket)
        step = 13
        let value = try await Connection(base).field("token", "pair", ["code": code])
        let device = Identity(root: base.root, fingerprint: base.fingerprint, token: value)
        let client = Connection(device)
        step = 14
        let weather = try JSONDecoder().decode(
          HomeSnapshot.self, from: await client.send("weather"))
        guard weather.tiles.isEmpty, weather.actions.isEmpty, !weather.art else { return step }
        step = 15
        let data = try await client.send("unlock", ["pin": pin])
        unlocked = client
        let view = try JSONDecoder().decode(HomeSnapshot.self, from: data)
        let socket = client.stream()
        socket.resume()
        defer { socket.cancel(with: .goingAway, reason: nil) }
        step = 16
        guard case .string(let line) = try await socket.receive() else { throw HouseError.invalid }
        let live = try JSONDecoder().decode(HomeSnapshot.self, from: Data(line.utf8))
        guard view.tiles.map(\.id) == live.tiles.map(\.id), live.title == view.title
        else { throw HouseError.invalid }
        step = 17
        _ = try await client.send("lock", [:])
        do {
          _ = try await client.send("view")
          throw HouseError.invalid
        } catch HouseError.denied {}
        unlocked = nil
        if save {
          step = 18
          try device.save()
          guard Identity.load()?.token == value else { return 19 }
        }
        return 0
      } catch {
        if let c = unlocked { _ = try? await c.send("lock", [:]) }
        return step
      }
    }
  }
#endif
