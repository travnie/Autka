import Foundation

enum AppConfiguration {
    static let backendResource = "https://cargate.travny.workers.dev"
    static let backendBaseURL = URL(string: backendResource + "/")!
}
