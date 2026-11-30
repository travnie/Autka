import SwiftUI

struct BackendSignInSection: View {
    @EnvironmentObject private var access: BackendAccess

    var body: some View {
        if !access.signedIn {
            Section {
                if access.restored {
                    Button("Sign in to Autka") {
                        Task { await access.signIn() }
                    }
                    .disabled(access.working)

                    if access.working {
                        ProgressView("Signing in…")
                    } else if access.operationFailed {
                        Text("Could not sign in. Try again.")
                            .foregroundStyle(.red)
                    }
                } else {
                    ProgressView("Checking session…")
                }
            }
        }
    }
}
