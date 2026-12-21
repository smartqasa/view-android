# View Android

[![Android checks](https://github.com/smartqasa/view-android/actions/workflows/checks.yml/badge.svg)](https://github.com/smartqasa/view-android/actions/workflows/checks.yml)

**View** by SmartQasa opens your Home Assistant dashboard, including SmartQasa Dash, on an Android phone or tablet. This is a developer preview built in Kotlin. Home Assistant handles sign-in and decides which dashboards and administration pages you can use.

## Connect a home

1. Choose **Phone** for regular browsing or **Kiosk** for a dedicated display. Kiosk asks for confirmation. **Go back** cancels without starting setup.
2. Tap **Find my Home Assistant server** and allow nearby access when Android asks. Choose a server you recognize and check its address with the owner. Discovery never signs you in.
3. To skip discovery or if nothing appears, tap **Enter address manually**. You can paste an address with its dashboard path. Away from home, paste the remote address from **Home Assistant → Settings → Home Assistant Link → Remote access**. Older versions call this Home Assistant Cloud. See [Nabu Casa’s guide](https://support.nabucasa.com/hc/en-us/articles/40244529243037-How-the-companion-apps-use-Home-Assistant-Link).
4. For local HTTP, check the address and make sure you are on a trusted network. Tap **Continue with HTTP** to start sign-in. Both sign-in and device registration use this unencrypted connection. If you switch networks during setup, check the address again and restart sign-in.
5. Sign in on Home Assistant’s page. Name the device and choose **Register and share status**, or uncheck **Share device status with this home** and choose **Register device**. New connections require Home Assistant’s Mobile App integration. If registration fails, check the integration and retry. Your previous setup stays saved until the new connection is complete.
6. After registration, choose a [connection security level](#local-http) for local HTTP. HTTPS connections skip this step.
7. If Home Assistant offers an HTTPS Link address, verify it before approving it. Choose **Use remote access everywhere** for an HTTPS-only connection or **Keep my current address** to continue without Link. With **Most secure**, you can also choose **Use local at home and remote away**. With **Less secure**, you can approve Link just for alerts and remote controls.

The next launch opens the saved dashboard. Use **View settings → Dashboard path** to choose a different route. Use **Connect to another address** for a new server or a changed remote URL. View keeps one active home.

### Local HTTP

Prefer HTTPS. An address without a scheme uses HTTPS. For local HTTP, enter the full address including `http://` and port. Anyone able to intercept HTTP traffic could read or change it, including your login. Never paste a password, token or sign-in link into setup.

- **Most secure (recommended)** limits HTTP to the home network you choose. Select the current Wi-Fi name, Ethernet or VPN. Android needs precise location access while View is open to identify Wi-Fi. Choosing Ethernet trusts any wired connection. Choosing VPN trusts any active VPN. Away from home, View opens the same dashboard path through your approved HTTPS Link or waits for the selected network. A matching network name cannot verify the server’s identity.
- **Less secure** tries your local HTTP address on any network without asking for location. Another network could have a different server at that same address. Only select **Allow HTTP on any network** if you accept that risk. This choice does not make a local address reachable from the internet.

Change your choice in **View settings → Connection security** on a phone or **Back → Connection security** in Kiosk mode. Upgrading a saved HTTP connection may prompt you to choose a level once, especially if you previously allowed any network. Your sign-in, device registration and reporting choice stay saved.

### Find a registered home’s local address

If you originally signed in through an external HTTPS address and approved a separate Home Assistant Link, View can ask both addresses for this home’s local URL. This requires a registered device with a saved home Wi-Fi name. A Link-only setup does not have both addresses to check.

1. Join the saved home Wi-Fi. Open **Connection security** as described above. If both HTTPS addresses are saved but you still need to choose Wi-Fi, select **Use local at home and remote away**, choose your Wi-Fi, then reopen **Connection security**.
2. Tap **Find this home’s local address**. Both HTTPS connections must report matching addresses, including a private HTTP address such as `http://192.168.1.10:8123`. View checks the reported addresses without sending anything to the local server yet.
3. Review the address and the HTTP warning. Choose **Continue with HTTP** and allow local network access if Android asks. **Go back** keeps the current connection.

View keeps your dashboard path, sign-in, device registration and preferences. It uses the local address on the selected Wi-Fi and Link elsewhere. Alerts and remote controls continue over HTTPS. HTTP traffic on the LAN remains unencrypted.

## Use View

Read the [SmartQasa View privacy policy](https://www.smartqasa.com/view-privacy) online or open the offline copy during setup, in **View settings** on a phone, or under **Back → Privacy policy** in Kiosk mode. The [Android permissions review](docs/play-permissions.md) explains each permission and the remaining Play release checks.

View follows your device’s light or dark setting and uses SmartQasa Dash’s default colors. Your Home Assistant dashboard keeps its own theme.

| Mode | Controls |
| --- | --- |
| **Phone** | Tap the roof to open your saved dashboard. The toolbar also has sign-in help, reload and settings. Android Back follows page history and exits at the beginning. Tap an outside HTTPS link to confirm opening it in another app. |
| **Kiosk** | Full screen with optional keep-awake and window brightness. Swipe from an edge to reveal system navigation if needed, then use **Back** for kiosk controls and **Exit to phone mode**. These controls work offline. |

**Kiosk starts with an open Back menu.** Set a local PIN to protect View controls. Restricting other apps requires Android managed lock task. Use a dedicated, non-admin Home Assistant account. Both modes share the same signed-in session. Switching modes leaves the account signed in. Sign out before sharing a device. In phone settings, **Clear local data** resets the app after confirmation. It cannot revoke a server session.

### Assist and device status

In Phone or Kiosk mode, tap the **Assist** microphone between **Media** and **More** in the bottom dock of a compatible SmartQasa Dash dashboard. A Home Assistant dashboard’s Assist action also opens View’s native dialog. View never adds a floating shortcut, even on dashboards without a dock microphone.

Type a question or choose **Tap to talk**. Allow microphone access only if you want voice. Use **Stop listening** to finish or **Cancel** to stop the active request. Your home’s preferred Assist pipeline controls speech processing, actions and responses unless the dashboard specifies a pipeline. A pipeline may use a cloud provider chosen by the owner.

A registered device can report battery, charging, screen activity, display mode and last check-in. Turn **Share device status with this home** off during naming or in settings to stop updates. There is no background tracking or always-on listening. See [Mobile App setup and reporting](docs/mobile-app.md).

### Device settings

Open **View settings → Device settings** in Phone or **Back → Device settings** in Kiosk. Adjust Media and Alarms directly or see **More channels**. Kiosk adds brightness, keep-awake, a clock screensaver with a local picture, wallpaper, optional front-camera motion wake, PIN protection and automatic recovery. See the [feature list and offline recovery steps](docs/tablets.md).

**Remote controls, home notifications and Find my phone are off by default.** Choose them separately on the device. The [optional Home Assistant scripts and dashboard buttons](home-assistant/README.md) adjust sound and display settings, ring a phone, restart View, clear the web cache or request an authorized Android reboot. They use the existing Mobile App registration over HTTPS. No extra integration is required.

Settings commands need the connected dashboard in the foreground. Opting into notifications or Find my phone keeps a visible Android connection service running for alerts. Device sleep or loss of connectivity can interrupt delivery. Find my phone requests maximum alarm volume and leaves it there.

### Update managed tablets

On an enrolled Android 12+ Kiosk, open **Back → Device settings → View updates**. Choose Stable or Beta. You can check and install on the tablet, allow [Home Assistant to update one tablet or a group](docs/updates.md), or opt into overnight updates. Stable is the default. The first updater is in 0.1.0-beta.2. Older builds require one signed in-place upgrade.

For a local HTTP dashboard, approve Home Assistant Link and choose **Use local at home and remote away** with **Most secure** or **Use Link for alerts and controls** with **Less secure**. View uses the approved HTTPS Link for remote controls and notifications. The local dashboard can keep working during an internet outage. Link commands and GitHub downloads need internet.

### Make View the Home app

With **Kiosk** configured, use **Back → Use View as Home app** and confirm in Android. Installing View or choosing the kiosk display mode alone leaves your launcher unchanged. Home returns to your saved dashboard. After a restart, Android decides when to open the default Home app, normally after unlock. View never bypasses the lock screen.

To switch back, open **Back → Change Home app** and choose your usual launcher. **Exit to phone mode** also guides you through this if View is still Home. Cancel to keep your current selection. Device settings provide a separate route under **Apps → Default apps → Home app**. See [recovery and managed tablets](docs/tablets.md).

### Enroll a dedicated device

An installer can [generate a provisioning QR and printable card](docs/provisioning.md) for an authorized, unconfigured Android tablet. Android handles management consent and installation. View accepts fully managed enrollment only. Verify **Device settings → Device owner → SmartQasa View** after setup. Kiosk, the Home app, lockdown and remote maintenance each remain separate choices. For personal devices use ordinary installation.

### Trouble connecting

| Problem | What to try |
| --- | --- |
| Nothing appears nearby | Check Wi-Fi, local network access and whether the network allows multicast. Try **Search again** or paste the address. Discovery uses IPv4 on the local network. A server may advertise a named HTTPS address. |
| Offline or unavailable | Reconnect, check that Home Assistant is running, then tap **Try again**. Check the saved address and dashboard path. A local address may only work at home. |
| Certificate error | Check the address, date and time. Ask the owner to fix the server certificate. View never offers a certificate bypass. |
| Forgot your Home Assistant login | Ask your home’s owner to reset your user password. Owners can use the [Home Assistant recovery guide](https://www.home-assistant.io/docs/locked_out/). |
| Forgot your Nabu Casa account password | Use [Nabu Casa recovery](https://account.nabucasa.com/forgot-password). This is a separate account. The dashboard still uses your Home Assistant login. |

**Sign-in help** includes recovery links on phones. Kiosk help stays on the tablet and does not launch other apps.

## Build and run

Use Android Studio with JDK 21 or 25, Android SDK Platform 37.0, Build-Tools 36.0.0 and an Android 8.0 or newer device or emulator with a current WebView. The project targets API 37 and emits JVM 17 bytecode. Robolectric’s Android 17 tests need JDK 21 or newer. The wrapper pins Gradle 9.4.1 and verifies the distribution checksum.

Open this repository’s root in Studio, sync Gradle, select **app** and run on a virtual device. For a command-line build, set `JAVA_HOME` to your JDK and `ANDROID_HOME` to your SDK. Studio also recognizes the local SDK path in its generated `local.properties`.

```sh
./gradlew :core:test :app:testDebugUnitTest :provisioning:test :app:lintDebug :app:assembleDebug
```

On Windows PowerShell use `.\gradlew.bat` in place of `./gradlew`. The debug APK is in `app/build/outputs/apk/debug/`. No server credentials, cloud accounts or release keys are required to build. GitHub Actions runs the same checks on main and on pull requests. It does not publish an APK or deploy anything.

## How it fits together

- `core` contains platform-independent address validation, navigation, nearby home suggestions and display settings.
- `app` owns setup, Android network discovery, WebView and resource-based light/dark styling. Android’s splash hands off to a skippable native animation while the screen loads. Disabling system animations skips the custom motion.
- `app/.../kiosk` contains display, volume, motion, recovery, Home and managed lock task controls. `app/.../provisioning` responds to Android's system setup callbacks.
- `provisioning` is a desktop installer tool. Its QR encoder and SDK checks stay out of the Android APK.
- [Development and test notes](docs/development.md) describe the trust boundaries and emulator checks. [Companion review](docs/companion-review.md) explains how to evaluate upstream improvements selectively.

## Roadmap

1. Validate more routers, private HTTPS hostnames, IPv6 discovery, local permissions and real Home Assistant/Dash login and recovery flows.
2. Handle Home Assistant Link URL rotation, additional trusted networks and optional migration between alternate addresses for the same home.
3. Test Home behavior across tablet manufacturers and validate managed lock task, offline recovery, wallpaper and motion on dedicated test hardware.
4. Test voice hardware, long sessions and interrupted connections on a wider set of Android versions. Validate alert delivery across vendor battery policies. Cloud push relays, wake words, location automation, file handling and concurrent profiles are outside this preview.

View is an independent Android shell. It does not bundle Home Assistant Companion or proprietary kiosk software. No project license has been selected. Third-party components retain their own terms.
