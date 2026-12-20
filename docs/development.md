# Development and verification

## Platform boundaries

View runs one Android activity. Its entry point ignores incoming addresses and intent extras. A saved configuration opens the dashboard. Otherwise the activity shows the setup form. The native splash shows a small bronze V. Once Android removes it, the animation runs over the already loading screen. Tap to skip. Returning to a live activity or recreating it for a theme change does not schedule another intro.

Android selects the [light](../app/src/main/res/values/colors.xml) or [dark](../app/src/main/res/values-night/colors.xml) SmartQasa Dash palette. The launch artwork, system bars and setup share the same background. The V, roof, buttons and selected mode use the accent. Update both palettes and the contrast checks in `DeviceBehaviorTest` together when the defaults change.

The activity is recreated on a system night-mode change, reads the same preferences and reapplies the kiosk window settings. The new WebView reopens the configured route with the existing cookie and DOM storage profile. In-progress edits or unsaved page state may be lost. WebView conveys [the system theme to web content](https://developer.android.com/develop/ui/views/layout/webapps/dark-theme) through `prefers-color-scheme`. View does not inject CSS or invert pages. A dashboard with a fixed theme can look different from the surrounding app.

## Network and sessions

- **Discovery** uses Android NSD for `_home-assistant._tcp` for up to ten seconds per search. It stops in the background. Android 17 and newer request [local network access](https://developer.android.com/privacy-and-security/local-network-permission) when searching or opening a recognized local address. No location service, scanning of IP ranges, external discovery server or automatic sign-in is involved.
- **Trust** starts with a user-selected address. The app builds suggestions from resolved private IPv4 addresses and ports, strips control characters from names and ignores service-provided paths. A conflicting HTTPS hostname is skipped to avoid suggesting an HTTP downgrade. Discovery data is unauthenticated. Confirm the destination with the owner.
- **HTTP** is a deliberate compatibility exception. Since the local host is selected at runtime, network security configuration permits cleartext at the platform level. Setup permits HTTP only for private IPv4, loopback and `.local` addresses with a confirmation for a new origin. An address that looks local does not guarantee a trusted network. WebView rejects mixed content and the client filters cross-origin cleartext resource requests it sees. These checks do not constitute a network firewall. Prefer a trusted HTTPS address.
- **Navigation** checks scheme, host and effective port for the main frame. The WebView client checks user navigation, intercepts main-frame requests including POST where available, and checks redirects on page start. Android has [callback limitations](https://developer.android.com/reference/android/webkit/WebViewClient). The app does not isolate every subresource or control dashboard scripts. Third-party sign-in that requires leaving the origin is unsupported.
- **Storage** is app-private. The setup form stores a validated address and display choices. The browser profile handles the Home Assistant session. No native password form, token exchange, JavaScript bridge, privileged web permissions or analytics is included. The app denies file and content access and third-party cookies. There is no TLS exception prompt.
- **Failure handling** discards the failing WebView on top-level network, HTTP, TLS or renderer errors and offers retry using saved settings. A 30-second page-load timeout covers stalled loads. Errors inside a loaded single-page dashboard, such as a disconnected web socket, are still handled by Home Assistant.

## Verification checklist

The pure Kotlin suite covers URLs, typed and discovered origin handling, navigation and display policy. Robolectric exercises Android setup, NSD callbacks, permission denial or revocation, restore, history, offline help, kiosk exit, launcher selection and night mode. It simulates Android services. Run the [build checks](../README.md#build-and-run) before testing on a disposable emulator.

1. Start with no data. Verify Phone is selected, Home is unchanged and no permission appears on launch. Tap **Find my home**, deny the request and check manual entry. Test empty, multiple and stale results with a controlled service.
2. Use a test server with fake data, an ordinary account and a separate administrator. Check sign-in, same-origin history, authorized settings, sign-out and a cold restart. Check external links in both modes. Confirm that a bad certificate cannot be bypassed.
3. Switch between light and dark while setup is open and again while signed in. Check system bars, wordmarks, display overrides and the browser color preference. Confirm that a fixed dashboard theme wins. Disable system animation on the emulator and check that there is no custom delay.
4. Try offline startup, 404 and 503 responses, revoked local access and retry. Keep the original address. Try Back from the offline kiosk and check that help stays local.
5. On a dedicated test profile, cancel the Android Home prompt and confirm normal launcher behavior. Test selection, repeated Home presses, restart, unlock and reversal under the [tablet recovery plan](tablets.md). Never enroll or reset a customer device for a test.
6. Before sharing logs, screenshots or reports, remove personal information, server names, keys and session details. Build products, local SDK paths, temporary media and IDE state stay out of version control.
