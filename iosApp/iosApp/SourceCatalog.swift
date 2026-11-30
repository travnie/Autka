import AutkaShared
import Foundation

enum SourceCatalog {
    @MainActor
    static func fetch(using access: BackendAccess) async -> [SourceHealth]? {
        let url = AppConfiguration.backendBaseURL.appendingPathComponent("sources")
        do {
            let (data, response) = try await access.data(for: URLRequest(url: url))
            guard (200...299).contains(response.statusCode),
                  let payload = String(data: data, encoding: .utf8) else {
                return nil
            }
            return SourceHealthDecoder.shared.decodeJsonOrNull(payload: payload)
        } catch {
            return nil
        }
    }
}
