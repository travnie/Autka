import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var access: BackendAccess

    var body: some View {
        TabView {
            ListingsView()
                .tabItem {
                    Label("Search", systemImage: "magnifyingglass")
                }

            ImportCalculatorView()
                .tabItem {
                    Label("Import", systemImage: "shippingbox")
                }

            VinDecoderView()
                .tabItem {
                    Label("VIN", systemImage: "barcode.viewfinder")
                }

            SourceHealthView()
                .tabItem {
                    Label("Sources", systemImage: "server.rack")
                }
        }
        .task { await access.restore() }
    }
}

#Preview {
    ContentView().environmentObject(BackendAccess())
}
