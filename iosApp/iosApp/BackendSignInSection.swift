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
                    } else {
                        if access.failure == .signIn {
                            Text("Could not sign in. Try again.")
                                .foregroundStyle(.red)
                        } else if access.restoreFailed {
                            Text("Could not read the saved session.")
                                .foregroundStyle(.red)
                        }

                        if access.restoreFailed {
                            Button("Retry saved session") {
                                Task { await access.restore() }
                            }
                        }
                    }
                } else {
                    ProgressView("Checking session…")
                }
            }
        }
    }
}
