import SwiftUI

@main
@MainActor
struct AutkaApp: App {
    @StateObject private var access = BackendAccess()

    var body: some Scene {
        WindowGroup {
            ContentView().environmentObject(access)
        }
    }
}
