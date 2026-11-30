# iOS host

Open `iosApp.xcodeproj` in Xcode. Simulator builds do not need signing.

For a physical iPhone, set `TEAM_ID` in `Configuration/Config.xcconfig` to your Apple Developer team ID before building. The Kotlin framework is built and embedded automatically by the Xcode build phase.

## Cloudflare Access

- **Sign in to Autka** in Search or Sources. System browser → Access email PIN → Autka.
- Managed OAuth public iOS client. PKCE and RFC 8707 resource binding.
- Exact callback: `com.autka:/oauth/callback`. Keep the bundle ID and Access registration aligned.
- Device Keychain session. Clear the local session from the Search account menu.
- Device check: sign in, reopen, load offers and source diagnostics, run one indexed search, sign out.
