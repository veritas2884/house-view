import CryptoKit
import Foundation
import Security

struct Track: Decodable {
  let x, y, dx, dy, period, phase, size: Double
}
struct Marker: Decodable {
  let zone: String
  let x, y: Double
}
struct HouseTile: Decodable, Identifiable {
  let id, label, value, detail: String
}
struct HomeSnapshot: Decodable {
  let title, condition, temperature: String
  let tiles: [HouseTile]
  let actions, insights, floors: [String]
  let details: [String: [String]]
  let art, canReceive: Bool
  let day, snow: Bool?
  let particles: [Track]?
  let pins: [Marker]?
  let incoming: [String]?
  let controlURL: URL?
}

enum HouseError: Error { case invalid, denied, unavailable, storage }

struct Identity: Codable {
  let root, fingerprint, token: String

  static func ticket(_ text: String) throws -> (Identity, String) {
    let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).components(separatedBy: "|")
    guard parts.count == 3,
      parts[0].wholeMatch(
        of:
          #/https:\/\/(?:10\.[0-9]{1,3}|192\.168|172\.(?:1[6-9]|2[0-9]|3[01])|127\.0)\.[0-9]{1,3}\.[0-9]{1,3}:18473/#
      ) != nil,
      parts[1].wholeMatch(of: #/[0-9a-f]{64}/#) != nil,
      parts[2].wholeMatch(of: #/[a-zA-Z0-9_-]{32}/#) != nil
    else { throw HouseError.invalid }
    return (Identity(root: parts[0], fingerprint: parts[1], token: ""), parts[2])
  }

  static var query: [String: Any] {
    [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: "app.houseview.client",
      kSecAttrAccount as String: "display",
    ]
  }
  static func load() -> Identity? {
    var q = query
    q[kSecReturnData as String] = true
    var value: CFTypeRef?
    guard SecItemCopyMatching(q as CFDictionary, &value) == errSecSuccess,
      let data = value as? Data
    else { return nil }
    return try? JSONDecoder().decode(Self.self, from: data)
  }
  static func erase() { SecItemDelete(query as CFDictionary) }
  func save() throws {
    var q = Self.query
    q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
    q[kSecValueData as String] = try JSONEncoder().encode(self)
    guard SecItemAdd(q as CFDictionary, nil) == errSecSuccess else { throw HouseError.storage }
  }
}

final class TrustPin: NSObject, URLSessionDelegate, URLSessionTaskDelegate, @unchecked Sendable {
  let identity: Identity
  init(_ id: Identity) { identity = id }
  func urlSession(
    _ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
  ) {
    let space = challenge.protectionSpace
    guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
      space.host == URL(string: identity.root)?.host, space.port == 18473,
      let trust = space.serverTrust,
      let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
      let leaf = chain.first,
      SHA256.hash(data: SecCertificateCopyData(leaf) as Data)
        .map({ String(format: "%02x", $0) }).joined() == identity.fingerprint,
      SecTrustSetAnchorCertificates(trust, [leaf] as CFArray) == errSecSuccess,
      SecTrustSetAnchorCertificatesOnly(trust, true) == errSecSuccess,
      SecTrustEvaluateWithError(trust, nil)
    else {
      completionHandler(.cancelAuthenticationChallenge, nil)
      return
    }
    completionHandler(.useCredential, URLCredential(trust: trust))
  }
  func urlSession(
    _ session: URLSession, task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse,
    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void
  ) {
    completionHandler(nil)
  }
}

final class Connection {
  let identity: Identity
  private let session: URLSession
  init(_ identity: Identity) {
    self.identity = identity
    let config = URLSessionConfiguration.ephemeral
    config.timeoutIntervalForRequest = 45
    config.urlCache = nil
    config.httpCookieStorage = nil
    config.urlCredentialStorage = nil
    config.connectionProxyDictionary = [:]
    session = URLSession(configuration: config, delegate: TrustPin(identity), delegateQueue: nil)
  }
  deinit { session.invalidateAndCancel() }
  private func request(_ route: String) -> URLRequest {
    let base =
      route == "live"
      ? identity.root.replacingOccurrences(of: "https://", with: "wss://") : identity.root
    var req = URLRequest(url: URL(string: base + "/v1/" + route)!)
    if !identity.token.isEmpty {
      req.setValue("Bearer " + identity.token, forHTTPHeaderField: "Authorization")
    }
    return req
  }
  func stream() -> URLSessionWebSocketTask { session.webSocketTask(with: request("live")) }
  func send(_ route: String, _ body: [String: String]? = nil, pcm: Data? = nil) async throws -> Data
  {
    var req = request(route)
    if body != nil || pcm != nil {
      req.httpMethod = "POST"
      req.setValue(
        pcm == nil ? "application/json" : "application/octet-stream",
        forHTTPHeaderField: "Content-Type")
      if let pcm { req.httpBody = pcm } else { req.httpBody = try JSONEncoder().encode(body!) }
    }
    let (data, response) = try await session.data(for: req)
    guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
      throw HouseError.denied
    }
    return data
  }
  func field(_ name: String, _ route: String, _ body: [String: String]? = nil, pcm: Data? = nil)
    async throws -> String
  {
    let bytes = try await send(route, body, pcm: pcm)
    guard
      let value = (try JSONSerialization.jsonObject(with: bytes) as? [String: Any])?[name]
        as? String
    else {
      throw HouseError.invalid
    }
    return value
  }
}
