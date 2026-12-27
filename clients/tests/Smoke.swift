import Foundation

@main struct Smoke {
  static func main() async {
    var stage = "invitation"
    do {
      let (id, code) = try Identity.ticket(readLine() ?? "")
      guard let pin = readLine() else { exit(1) }
      stage = "wrong certificate"
      let wrong = Identity(root: id.root, fingerprint: String(repeating: "0", count: 64), token: "")
      do {
        _ = try await Connection(wrong).field("token", "pair", ["code": code])
        exit(2)
      } catch { guard (error as NSError).domain == NSURLErrorDomain else { throw error } }
      stage = "pair"
      let token = try await Connection(id).field("token", "pair", ["code": code])
      let client = Connection(Identity(root: id.root, fingerprint: id.fingerprint, token: token))
      stage = "weather"
      let weather = try await client.send("weather")
      guard try JSONDecoder().decode(HomeSnapshot.self, from: weather).tiles.isEmpty else {
        exit(3)
      }
      stage = "unlock"
      let data = try await client.send("unlock", ["pin": pin])
      let model = try JSONDecoder().decode(HomeSnapshot.self, from: data)
      guard !model.tiles.isEmpty && !model.canReceive else { exit(4) }
      stage = "websocket"
      let live = client.stream()
      live.resume()
      guard case .string(let line) = try await live.receive() else { exit(5) }
      let snapshot = try JSONDecoder().decode(HomeSnapshot.self, from: Data(line.utf8))
      guard snapshot.title == model.title else { exit(6) }
      try await live.send(.string("activity"))
      stage = "lock"
      _ = try await client.send("lock", [:])
      do {
        _ = try await client.send("view")
        exit(7)
      } catch HouseError.denied {}
      live.cancel(with: .goingAway, reason: nil)
      print("Swift client passed pinned TLS, scope, pairing, unlock, live updates and lock.")
    } catch {
      print("Failed at", stage, (error as NSError).domain, (error as NSError).code)
      exit(8)
    }
  }
}
