import Foundation
import Security

struct AccessCredentials: Codable, Sendable {
    let accessToken: String
    let refreshToken: String?
    var expiresAt: Date
}

enum AccessKeychain {
    private static var item: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.autka.cloudflare-access",
            kSecAttrAccount as String: AppConfiguration.backendResource
        ]
    }

    static func load() throws -> AccessCredentials? {
        var query = item
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        try check(status)
        guard let data = result as? Data else { return nil }
        return try JSONDecoder().decode(AccessCredentials.self, from: data)
    }

    static func save(_ session: AccessCredentials?) throws {
        guard let session else {
            let status = SecItemDelete(item as CFDictionary)
            if status != errSecItemNotFound { try check(status) }
            return
        }

        let attributes: [String: Any] = [kSecValueData as String: try JSONEncoder().encode(session)]
        let status = SecItemUpdate(item as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var entry = item.merging(attributes) { _, value in value }
            entry[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            try check(SecItemAdd(entry as CFDictionary, nil))
        } else {
            try check(status)
        }
    }

    private static func check(_ status: OSStatus) throws {
        if status != errSecSuccess { throw KeychainError(status: status) }
    }

    private struct KeychainError: Error {
        let status: OSStatus
    }
}
