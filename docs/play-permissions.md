# SmartQasa View · Android permissions and Google Play review

SmartQasa LLC · December 20, 2026 · `com.smartqasa.view` · target API 37

This review covers the changes after 0.1.0-beta.6. Enabling control and alert delivery on trusted HTTP networks uses existing permissions. Recheck the final distribution build and declarations before submission.

## Privacy policy and app behavior

Play Console saved the [public privacy policy](https://www.smartqasa.com/view-privacy) as a draft change on December 20, 2026. The [bundled policy](../app/src/main/res/raw/privacy_policy.html) now covers the new location and notification features. The public copy predates these changes. Review, approve and synchronize both versions before distributing the new flow.

New connections require successful registration with SmartQasa View 0.3.0 or later. Earlier connections require explicit registration with the new integration. For a new home, the status option starts checked. The action reads **Register and share status** until the user unchecks reporting, then **Register device**. No status report should be sent just because the box is checked. Confirm the disclosure and affirmative action before transmission on the final build. See [Google Play’s consent requirements](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en).

## Keep the two update paths separate

The original review covered 14 Android permissions. The integrated beta.2 build adds `REQUEST_INSTALL_PACKAGES` alongside a GitHub APK downloader and installer. Google Play [restricts package installation](https://support.google.com/googleplay/android-developer/answer/12085295?hl=en) and [requires Play-distributed apps to use its update mechanism](https://support.google.com/googleplay/android-developer/answer/9888379?hl=en). View’s main purpose is displaying a home dashboard. Optional management of a kiosk does not establish eligibility for an enterprise management exception.

- **Play bundle** — Use Google Play updates. Exclude the installation permission, GitHub APK downloads, installer, overnight update job, installation receiver and remote update commands from this build. Check the merged manifest and final signed bundle. Hiding an update button leaves the underlying permission and code in place.
- **Separately distributed managed APK** — If the GitHub updater ships, review the update checks, downloads, schedule, command authorization and local update records before distribution. Update the policy and in-app disclosure for contact with GitHub and its download hosts, including IP addresses and requested versions. Check which update status fields reach Home Assistant and whether reporting respects the user’s choice. The current public policy covers the reviewed build.

## Other release priorities

1. **Review local HTTP before Play distribution.** Sign-in and registration can use cleartext HTTP. With a matching home rule, HTTP can also carry optional device location when no HTTPS route exists. Ordinary messages can use the active HTTP dashboard connection. Separate local approval allows opted-in background alerts, finder and control commands over unencrypted HTTP on the selected network. Background Wi-Fi recognition uses precise and background location permission even if coordinate sharing is off. Avoid claiming all traffic is encrypted. Assess whether to require HTTPS for sensitive transfers in a Play build against [Google Play User Data](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en) and [Android cleartext risks](https://developer.android.com/privacy-and-security/risks/cleartext-communications).
2. **Review the accessibility service separately.** Its only purpose is an independent control for spoken feedback. View is a dashboard app. Keep the accessibility tool designation off. The app shows a separate explanation with a choice before opening Android settings, but users reach it through device settings. Google requires prominent disclosure in normal use. Review that placement, evaluate a narrower alternative or exclude this service from Play builds if unnecessary. If retained, document it in the listing, complete the declaration and record both accept and decline paths with the feature in use. [Google Play accessibility guidance](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en)
3. **Justify ongoing alerts.** The manifest includes a special-use service description. Show why a delayed job cannot deliver a live alert or ring request. Demonstrate user activation, the visible notification, a received message, ringing, stopping the ring and disconnecting. Test notification revocation, channel blocking, battery restrictions and loss of connectivity on real devices. [Foreground service declarations](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en) and [Android service types](https://developer.android.com/develop/background-work/services/fgs/service-types)
4. **Check the release date against upcoming rules.** Google lists January 27, 2027 for the API 37 precise-location declaration and location button requirements, and August 25, 2027 for the local-network declaration. Recheck at submission. Document repeated Wi-Fi matching and why an occasional location result cannot identify the Wi-Fi network. Explain discovery, manual local URLs and ongoing direct access to a user-selected server. Assess the Android system picker before filing. [Permission policy and dates](https://support.google.com/googleplay/android-developer/answer/9888170?hl=en)
5. **Resolve background location eligibility.** [Google Play’s background location rules](https://support.google.com/googleplay/android-developer/answer/9799150?hl=en) require a significant benefit tied to core functionality. View’s optional automation feature may not qualify as a core use. Before submitting a build requesting this permission, document the use in the store listing, prepare the declaration, disclosure and video, and review the policy. If the use does not qualify, remove background access and its job from the Play build. Verify denial, approximate access, foreground-only operation, revocation and the in-app off switch.

## Android permissions

The merged local release manifest requests **16 Android permissions** plus the AndroidX-generated private signature permission for non-exported receivers. Retain each permission only while its feature ships.

| Permission | When View uses it | Review and user control |
| --- | --- | --- |
| `INTERNET` | Browser, Home Assistant API, Assist and alert connections | Required for dashboards, including local network connections. Review HTTP above. |
| `ACCESS_NETWORK_STATE` | Check connectivity and network changes | Used for routing and recovery. No coordinates. |
| `ACCESS_LOCAL_NETWORK` | Discover nearby servers and connect to local addresses on API 37 | Requested on demand. A remote address can be entered directly, before searching. [Android local network access](https://developer.android.com/privacy-and-security/local-network-permission) |
| `ACCESS_WIFI_STATE` | Read the Wi-Fi name when selecting or matching trusted Wi-Fi | The name is kept on device. A service-only session cannot read it. Wi-Fi hardware is optional. |
| `ACCESS_COARSE_LOCATION` | Allow approximate coordinates for opted-in automations. Also requested alongside precise Wi-Fi permission. | Approximate access alone cannot read the Wi-Fi name. [Android runtime location guidance](https://developer.android.com/develop/sensors-and-location/location/permissions/runtime) |
| `ACCESS_FINE_LOCATION` | Optional precise coordinates for automations or reading the current Wi-Fi name | A Wi-Fi choice does not enable sharing. A missing name never counts as a match. [Android Wi-Fi information](https://developer.android.com/reference/android/net/wifi/WifiInfo) |
| `ACCESS_BACKGROUND_LOCATION` | Periodic location updates for an opted-in home while View is closed | Separate request after foreground permission. With only foreground access the dashboard still works. Recheck eligibility and the [incremental Android request](https://developer.android.com/develop/sensors-and-location/location/permissions/background). |
| `RECORD_AUDIO` | Send speech to the chosen Home Assistant Assist pipeline | Tap to talk and runtime approval. Recording stops on cancellation, leaving the app, speech endpoint or a 30-second limit. Typing remains available. The configured speech provider may be remote. |
| `CAMERA` | Optional kiosk motion wake | Consent then runtime permission. Front camera frames are sampled in memory only during the visible screensaver. Blanking, pausing and waking stop analysis. |
| `MODIFY_AUDIO_SETTINGS` | System volume controls, approved remote volume and Find my phone | Changes affect Android audio. Find my phone can leave alarm volume at maximum. No access to call content or call logs. |
| `SET_WALLPAPER` | Apply the selected picture to Android wallpaper | Confirm the target. The picker grants access to the selected image only. Reset wallpaper separately. |
| `RECEIVE_BOOT_COMPLETED` | Optional recovery on a fully managed kiosk | Checks local opt-in, Device Owner and kiosk mode. No ordinary boot enrollment or alarm subscription. |
| `REQUEST_INSTALL_PACKAGES` | Managed APK updates from GitHub | Exclude the external installer and this permission from the Google Play build. |
| `POST_NOTIFICATIONS` | Ordinary home messages, finder and connection status | Offer ordinary messages after first dashboard load. Finder stays separate. Without local delivery approval, HTTP-only text messages require an open dashboard. Foreground controls work without this permission. |
| `FOREGROUND_SERVICE` | Direct alert connection while the dashboard is closed | User initiated, with a status notification. Disconnect disables both alert choices. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Live, authenticated connection for home alerts and the audible finder | No vendor push relay. Requires review and evidence for both uses. |

## Other Android access

- **Accessibility** uses a system-protected service binding. Its XML disables screen retrieval, key filtering and gestures. No event types are requested. If enabled, the accessibility volume level can be included in reports only when remote volume and status sharing are both on.
- **Managed devices** use system-protected Device Admin and provisioning components. The ordinary app install does not grant Device Owner. Admin and PIN checks guard changes to the allowed apps. Android handles enrollment. The optional Home role is separate.
- **Package visibility** is limited to launcher and Home intents. View checks the current launcher, and an enrolled owner can list launchable apps after confirmation for the on-device allowlist. No all-packages permission. [Android package visibility](https://developer.android.com/training/package-visibility/declaring)
- **Other exclusions** include contacts, SMS, phone numbers, call logs, broad photo or file access, notification listener, exact alarms, overlay access and advertising ID. No separate analytics, advertising or crash-reporting SDK appeared in the reviewed runtime dependencies. Review scripts and integrations delivered by the selected home separately.

## Data safety working notes

Treat data sent to a user-selected Home Assistant server as off-device for the initial inventory. Google distinguishes collection, sharing, user-directed transfers, service providers and processing on the device. Confirm the scope of the embedded Home Assistant pages and any customer-managed providers. A permission alone does not establish collection. Use the [Google Play Data safety definitions](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en) before submitting answers.

| Flow | Candidate disclosure and purpose | Choice and retention |
| --- | --- | --- |
| Sign-in and dashboard | Account identifiers, authentication, dashboard interactions and commands for account access and app functionality. Consider embedded pages, IP handling and external resources. | Existing Home Assistant account. View does not provide separate SmartQasa account creation. Administrator and provider retention varies. |
| Registration | Public key and per-home installation ID, device name and platform metadata for identification and delivery | Required for new connections. A registration can exist even if later setup is canceled. Remove obsolete devices on the server. |
| Device reports | Diagnostics, device activity and check-in times. Inspect how status and command receipts are classified. | Optional, preselected for a new home. Uncheck before registering or turn off **Share with this home** under Dashboard settings. Prior readings may remain on the server. |
| Location | Approximate or precise device coordinates and accuracy sent for Home Assistant automations, including periodic background updates with permission | Separate opt-in. View keeps no location history. Server history may persist. Wi-Fi recognition alone never sends coordinates or the network name. |
| Assist | Voice recordings and typed user content for processing a request | Optional. Home Assistant may use cloud speech or AI providers. Do not assume ephemeral processing without confirming the entire path. |
| Notifications and commands | Incoming message text and commands, outgoing receipt IDs and enabled status values for reliable delivery | Separate opt-ins. Android controls lock-screen visibility. Local command history is bounded. |
| Dashboard capture | A still image may include personal details or camera feeds. Sent to the selected Home Assistant server after an administrator request. | Kiosk only, default off, separately authorized and revoked on exit. No system screen capture or storage permission. Reassess images and other visible data, local HTTP and the public disclosure before publication. |
| On-device features | Trusted Wi-Fi name or wired subnet and gateway, motion frames, selected screensaver picture, kiosk PIN verifier and list of launchable apps | No automatic transfer to the home for these features. Camera frames are discarded. Wallpaper, managed policies and original photos are separate from View storage. |
| Support correspondence | Email address, message and voluntary attachments for responding to requests | Kept as needed for support and legal obligations. Deletion requests go to support@smartqasa.net. Distinguish direct email from app transmission. |

Home Assistant authenticates the user before [device registration](mobile-app.md). Registration identifies the installation. Home Assistant account permissions still control access. Do not use registration as proof that a particular device or user was approved by an administrator.

## Before submission

- Before each release, compare the [public policy](https://www.smartqasa.com/view-privacy) in a signed-out browser with the copy in the app. Google requires [public access and in-app text or a link](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en).
- Verify opt-out on a dedicated test home. Registration should succeed with no sensor updates when unchecked. Test existing opt-outs, denied permissions, a missing or outdated View integration, removal and deliberate re-registration, a failed retry, changing networks and clearing local data. Confirm a stored installation continues after an update.
- Use a demonstration home for policy videos. Keep personal dashboards, sign-in secrets and recovery codes out of recordings. Supply reviewer access privately in Play Console.
- Inspect the exact signed distribution artifact and exercise it on a phone and managed tablet. The local build and automated tests do not establish policy approval or hardware behavior.
