import AuthenticationServices
import Combine
import CryptoKit
import Foundation
import Security
import UIKit

@MainActor
final class BackendAccess: ObservableObject {
    enum Failure { case signIn, signOut }

    @Published private(set) var sessionID: UUID?
    @Published private(set) var restored = false
    @Published private(set) var restoreFailed = false
    @Published private(set) var working = false
    @Published private(set) var failure: Failure?

    var signedIn: Bool { sessionID != nil }

    private static let clientID = "0522dd21-3f42-44cb-a6c8-cc6d625eadae"
    private static let issuer = URL(string: "https://travny.cloudflareaccess.com/cdn-cgi/access/oauth/")!
    private static let redirectScheme = Bundle.main.bundleIdentifier ?? "com.autka"
    private static let redirectURI = "\(redirectScheme):/oauth/callback"

    private let network: URLSession
    private let images = NSCache<NSURL, NSData>()
    private var credentials: AccessCredentials?
    private var restoring = false
    private var browserSession: ASWebAuthenticationSession?
    private var refreshTask: Task<String, Error>?

    init() {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 30
        network = URLSession(configuration: config, delegate: NoAccessRedirects(), delegateQueue: nil)
        images.countLimit = 48
        images.totalCostLimit = 8 * 1024 * 1024
    }

    nonisolated static func owns(_ url: URL) -> Bool {
        url.scheme == "https"
            && url.host == AppConfiguration.backendBaseURL.host
            && (url.port ?? 443) == 443
            && url.user == nil
            && url.password == nil
    }

    func restore() async {
        guard !restored || restoreFailed, !restoring, !working else { return }
        restoring = true
        restored = false
        restoreFailed = false
        failure = nil
        defer { restoring = false }
        do {
            credentials = try await Task.detached { try AccessKeychain.load() }.value
            if credentials != nil { sessionID = UUID() }
        } catch {
            restoreFailed = true
        }
        restored = true
    }

    func signIn() async {
        guard restored, !signedIn, !working else { return }
        working = true
        failure = nil
        defer { working = false }

        do {
            let verifier = try Self.randomString()
            let state = try Self.randomString()
            let challenge = Self.base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
            let url = try authorizationURL(state: state, challenge: challenge)
            let callback = try await openBrowser(url)
            let code = try authorizationCode(from: callback, expectedState: state)
            guard let session = try await requestCredentials([
                "grant_type": "authorization_code",
                "code": code,
                "redirect_uri": Self.redirectURI,
                "code_verifier": verifier
            ]) else { throw AccessError.invalidResponse }
            try replace(session)
            restoreFailed = false
        } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
            return
        } catch {
            failure = .signIn
        }
    }

    func signOut() {
        guard !working else { return }
        failure = nil
        do {
            try replace(nil)
            refreshTask?.cancel()
        } catch {
            failure = .signOut
        }
    }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        guard let url = request.url, Self.owns(url) else { throw AccessError.invalidResponse }
        guard let sessionID else { throw AccessError.signInRequired }
        let token = try await accessToken()
        let result = try await send(request, bearer: token, session: sessionID)
        guard result.1.statusCode == 401 else { return result }

        try expire(token)
        let method = request.httpMethod?.uppercased() ?? "GET"
        guard method == "GET" || method == "HEAD", self.sessionID == sessionID else { return result }
        try Task.checkCancellation()
        let renewed = try await accessToken()
        let retry = try await send(request, bearer: renewed, session: sessionID)
        if retry.1.statusCode == 401 { try expire(renewed) }
        return retry
    }

    func image(at url: URL) async throws -> UIImage? {
        guard Self.owns(url), let sessionID else { return nil }
        if let cached = images.object(forKey: url as NSURL) {
            return UIImage(data: cached as Data)
        }
        let (data, response) = try await self.data(for: URLRequest(url: url))
        guard self.sessionID == sessionID, (200...299).contains(response.statusCode),
              !Task.isCancelled, let image = UIImage(data: data) else { return nil }
        images.setObject(data as NSData, forKey: url as NSURL, cost: data.count)
        return image
    }

    private func send(
        _ request: URLRequest, bearer: String, session: UUID
    ) async throws -> (Data, HTTPURLResponse) {
        try Task.checkCancellation()
        guard sessionID == session else { throw AccessError.signInRequired }
        var authorized = request
        authorized.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization")
        let (data, response) = try await network.data(for: authorized)
        guard sessionID == session else { throw AccessError.signInRequired }
        guard let http = response as? HTTPURLResponse else { throw AccessError.invalidResponse }
        return (data, http)
    }

    private func expire(_ token: String) throws {
        guard var current = credentials, current.accessToken == token, current.expiresAt != .distantPast else {
            return
        }
        if current.refreshToken == nil {
            try replace(nil)
        } else {
            current.expiresAt = .distantPast
            credentials = current
            try AccessKeychain.save(current)
        }
    }

    private func accessToken() async throws -> String {
        guard let current = credentials else { throw AccessError.signInRequired }
        if current.expiresAt.timeIntervalSinceNow > 30 { return current.accessToken }
        if let refreshTask { return try await refreshTask.value }
        guard let refresh = current.refreshToken else {
            try replace(nil)
            throw AccessError.signInRequired
        }

        let task = Task {
            defer { refreshTask = nil }
            let renewed = try await requestCredentials([
                "grant_type": "refresh_token",
                "refresh_token": refresh
            ], previousRefreshToken: refresh)
            try Task.checkCancellation()
            try replace(renewed)
            guard let renewed else { throw AccessError.signInRequired }
            return renewed.accessToken
        }
        refreshTask = task
        return try await task.value
    }

    private func replace(_ session: AccessCredentials?) throws {
        try AccessKeychain.save(session)
        credentials = session
        if session == nil {
            images.removeAllObjects()
            sessionID = nil
        } else if sessionID == nil {
            sessionID = UUID()
        }
    }

    private func authorizationURL(state: String, challenge: String) throws -> URL {
        var components = URLComponents(url: Self.issuer.appendingPathComponent("authorization"), resolvingAgainstBaseURL: false)
        components?.queryItems = [
            URLQueryItem(name: "client_id", value: Self.clientID),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "redirect_uri", value: Self.redirectURI),
            URLQueryItem(name: "resource", value: AppConfiguration.backendResource),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "code_challenge_method", value: "S256")
        ]
        guard let url = components?.url else { throw AccessError.invalidResponse }
        return url
    }

    private func authorizationCode(from callback: URL, expectedState: String) throws -> String {
        guard var components = URLComponents(url: callback, resolvingAgainstBaseURL: false),
              components.fragment == nil else { throw AccessError.invalidResponse }
        let items = components.queryItems ?? []
        components.query = nil
        let states = items.filter { $0.name == "state" }
        let codes = items.filter { $0.name == "code" }
        guard components.string == Self.redirectURI, states.count == 1, states.first?.value == expectedState,
              !items.contains(where: { $0.name == "error" }),
              codes.count == 1, let code = codes.first?.value, !code.isEmpty else {
            throw AccessError.invalidResponse
        }
        return code
    }

    private func openBrowser(_ url: URL) async throws -> URL {
        guard let window = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .filter({ $0.activationState == .foregroundActive })
            .compactMap(\.keyWindow)
            .first else { throw AccessError.invalidResponse }

        let presenter = AccessBrowserAnchor(window: window)
        defer {
            browserSession = nil
            withExtendedLifetime(presenter) {}
        }
        return try await withCheckedThrowingContinuation { continuation in
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: Self.redirectScheme) { callback, error in
                if let error {
                    continuation.resume(throwing: error)
                } else if let callback {
                    continuation.resume(returning: callback)
                } else {
                    continuation.resume(throwing: AccessError.invalidResponse)
                }
            }
            session.presentationContextProvider = presenter
            session.prefersEphemeralWebBrowserSession = true
            browserSession = session
            if !session.start() { continuation.resume(throwing: AccessError.invalidResponse) }
        }
    }

    private func requestCredentials(
        _ parameters: [String: String], previousRefreshToken: String? = nil
    ) async throws -> AccessCredentials? {
        var form = parameters
        form["client_id"] = Self.clientID
        form["resource"] = AppConfiguration.backendResource
        let formCharacters = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        let body = form.map { key, value in
            key + "=" + (value.addingPercentEncoding(withAllowedCharacters: formCharacters) ?? "")
        }.joined(separator: "&")

        var request = URLRequest(url: Self.issuer.appendingPathComponent("token"))
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = Data(body.utf8)
        let (data, response) = try await network.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw AccessError.invalidResponse }
        if http.statusCode == 400,
           (try? JSONDecoder().decode(AccessTokenError.self, from: data).error) == "invalid_grant" { return nil }
        guard http.statusCode == 200,
              let token = try? JSONDecoder().decode(AccessTokenResponse.self, from: data),
              token.tokenType.lowercased() == "bearer", token.expiresIn > 0,
              !token.accessToken.isEmpty, token.accessToken.utf8.allSatisfy({ (33...126).contains($0) }) else {
            throw AccessError.invalidResponse
        }
        return AccessCredentials(
            accessToken: token.accessToken,
            refreshToken: token.refreshToken ?? previousRefreshToken,
            expiresAt: Date(timeIntervalSinceNow: Double(min(token.expiresIn, 86_400)))
        )
    }

    private static func randomString() throws -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        let result = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        guard result == errSecSuccess else { throw AccessError.invalidResponse }
        return base64URL(Data(bytes))
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

private enum AccessError: Error {
    case signInRequired
    case invalidResponse
}

private struct AccessTokenResponse: Decodable {
    let accessToken: String
    let refreshToken: String?
    let tokenType: String
    let expiresIn: Int

    enum CodingKeys: String, CodingKey {
        case accessToken = "access_token"
        case refreshToken = "refresh_token"
        case tokenType = "token_type"
        case expiresIn = "expires_in"
    }
}

private struct AccessTokenError: Decodable {
    let error: String
}

private final class AccessBrowserAnchor: NSObject, ASWebAuthenticationPresentationContextProviding {
    private let window: ASPresentationAnchor

    init(window: ASPresentationAnchor) {
        self.window = window
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor { window }
}

private final class NoAccessRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
