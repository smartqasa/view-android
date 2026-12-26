# View, View Kiosk and View Managed for Android

[![Android checks](https://github.com/smartqasa/view-android/actions/workflows/checks.yml/badge.svg)](https://github.com/smartqasa/view-android/actions/workflows/checks.yml)

SmartQasa’s three Android apps open SmartQasa Portal or another Home Assistant dashboard on a phone or tablet. This is a developer preview built in Kotlin. Home Assistant handles sign-in and decides which dashboards and administration pages you can use.

Set **Server settings → Dashboard path** to `/smartqasa-portal` and update any saved Portal links. Update View and Suite together when changing the panel address.

## Connect a home

1. Choose **View** for personal use, **View Kiosk** for a dedicated display or **[View Managed](docs/provisioning.md)** for an enrolled tablet. The first two are Google Play apps. Only View Managed supports QR enrollment, full Android restrictions and the managed APK updater. The app you install determines the configuration.
2. Tap **Connect to my Home Assistant server**. On your home network, allow nearby access when Android asks. Check the server name and address and tap **Connect**, or choose **Enter address manually**. On cellular alone, View opens the address field directly. You can also use **Learn more → Enter address manually** to skip discovery. Enter your Home Assistant Link or another HTTPS address when away. A dashboard path is optional.
3. For local HTTP, review the unencrypted connection warning. Sign in on Home Assistant’s page. If the network changes during sign-in or registration, verify the address and restart sign-in.
4. If the home uses **SmartQasa View 0.3.0 or later**, name the device and choose **Register and share status** or uncheck sharing and choose **Register device**. A failed registration needs attention before continuing. If the signed-in server has no View integration, continue with just the dashboard. Device reporting, remote controls and alerts need registration. You can add it later in **View settings**.
5. For a local server, **Local by default** confirms the local connection. If Home Assistant offers an HTTPS Link address, you can check it and opt in here. Tap **Got it** to continue. No Link subscription or second sign-in is required for local access.
6. For registered devices, choose **Share my location** or **Do not share my location**. Personal View can report coordinates or zone membership for automations. Live Tracking defaults to 30 minutes and stops after at most six hours. Remote tracking requires device approval. Android first asks for foreground location, then you can choose whether to allow background updates. This is separate from status reports and Wi-Fi recognition. See [location for automations](docs/mobile-app.md#location-for-automations).
7. For HTTP, choose a [connection security level](#local-http). **Only on my home network** asks for your home network. Check or edit the suggested Wi-Fi name and tap **Next**. HTTPS skips these screens.
8. **Home notifications** and **Find my phone** start selected during first registration. Clear either to decline. Android may ask for notification permission when the dashboard opens. You can change these choices later in **View settings → Settings → Notifications**.

On a registered device, open **View settings → Settings → Server settings** to change **Home network**, **Internal connection URL** or **Home Assistant URL** for the same home. Tablet settings use your existing PIN.

In **Home Assistant URL**, turn on **Use Home Assistant Cloud** for Home Assistant Link, including a custom domain configured with Nabu Casa. If View finds a new address, check it and tap **Save changes**. Turn the switch off to enter a manual HTTPS address. **Use remote access everywhere** keeps the external connection even at home. If you see **Home network required**, tap **Home Assistant URL** to connect from away.

Use **Dashboard path** to change the page that opens. With a dashboard-only connection look under **Dashboard settings**. Use **Connect to another address** to replace the home.

### Local HTTP

Prefer HTTPS. An address without a scheme uses HTTPS. For local HTTP, enter the full address including `http://` and port. Anyone able to intercept HTTP traffic could read or change it, including your login. Never paste a password, token or sign-in link into setup.

- **Only on my home network** limits HTTP to the home network you choose. Confirm the prefilled Wi-Fi name or enter its exact spelling. You can also choose Ethernet or VPN when connected. Android needs precise location access while View is open to identify Wi-Fi. Choosing Ethernet trusts any wired connection. Choosing VPN trusts any active VPN. Away from home, View opens the same dashboard path through your approved HTTPS Link or waits for the selected network. A matching network name cannot verify the server’s identity.
- **On any network** allows your local HTTP address on any network without checking the Wi-Fi name. If you set an external URL, View uses that address until you select a trusted home network. Another network could have a different server at that same address. Only select **Allow HTTP on any network** if you accept that risk. This choice does not make a local address reachable from the internet.

Change your choice in **View settings → Settings → Server settings → Connection security** on any device. Upgrading a saved HTTP connection may prompt you to choose a level once, especially if you previously allowed any network. View now identifies itself to Home Assistant as **https://www.smartqasa.com**. If you signed in with the previous GitHub address, sign in again with the same Home Assistant account. Check local HTTP access and remote permissions after signing in.

### Find a registered home’s local address

For a device registered through **one HTTPS address**, including a custom domain or a Link URL, you can add a separate internal URL. If you started on your LAN and already see your local dashboard, you can skip these steps.

1. Open **View settings → Settings → Server settings → Home network**. Choose the home Wi-Fi, Ethernet or VPN if needed.
2. Open **Internal connection URL**. Enter an address such as `http://homeassistant.local:8123` or tap **Find this home’s local address** to ask the signed-in server once.
3. Confirm that the address is the same Home Assistant installation. Review the HTTP warning if shown. Tap **Save changes** for a manual address or confirm the suggested address. Allow nearby access if Android asks. Cancel to leave the saved connection unchanged.

View uses this address on the chosen network and the original HTTPS address elsewhere, or the Link you previously approved. The dashboard path, installation ID, registration, sign-in and preferences stay with the same home. **Remove internal URL** returns to the external address. Alerts and remote controls for a paired connection use HTTPS unless you also approve **Local HTTP access**.

## Use View

The [bundled privacy policy](app/src/main/res/raw/privacy_policy.html) describes this development build. Open it during setup or under **View settings → Settings → Help and privacy → Privacy policy**. The [public policy](https://www.smartqasa.com/view-privacy) needs review before distributing these changes. See the [permissions review](docs/play-permissions.md).

View follows your device’s light or dark setting and uses SmartQasa Portal’s default colors. Your Home Assistant dashboard keeps its own theme.

Swipe left from the right edge to open **View settings**. Aim for the middle of the edge on older Android devices. In Portal, drag the Area handle on the left edge to the right to choose an area. You can also open the Home Assistant sidebar and tap **View settings**. On administrator accounts **Settings → Companion app** also works. This uses the Home Assistant app interface and works on a standard dashboard without SmartQasa components. When Portal hides the sidebar, use **More → View settings** if the site allows More. View respects a hidden sidebar. Earlier or changed frontends may show the original **App settings** label.

- **View** stays in portrait on phones and follows Android rotation on tablets. Android navigation stays visible. If the dashboard hides both menus, press and hold the app icon on a launcher that supports shortcuts, then choose **View settings**.
- **View Kiosk** and **View Managed** fill the screen. On tablets with button navigation, the Android **Back** button also opens settings. When protected you can also tap the top-left corner five times. Set a 4–10 digit PIN and keep the recovery code private. A PIN protects access to settings. The separate **Kiosk protection** switch in View Managed restricts Android itself. See [tablet setup](docs/tablets.md).
- **Offline**, use the local settings button or **Retry now**. View reconnects automatically. Screen Off and the idle screen keep priority over the reconnect screen.

At the bottom of the settings drawer, **Device IP** shows the address on the device’s current network when available. **Exit** on tablets and **Exit View** on phones close the dashboard and keep your sign-in and device registration. If View is your Home app, it opens another Android launcher for this exit, or Android’s Home settings if none is available. The Home button still returns to View. On a protected tablet, exiting from unlocked settings pauses protection until View opens again.

### Assist and device status

In all three versions of View, tap the **Assist** microphone between **Media** and **More** in the bottom dock of SmartQasa Portal. A Home Assistant dashboard’s Assist action also opens View’s native dialog. In personal View, you can also press and hold the app icon on a supported launcher and choose **Assist**.

Type a question or choose **Tap to talk**. Allow microphone access only if you want voice. Use **Stop listening** to finish or **Cancel** to stop the active request. In [Assist settings](docs/assist.md), choose a preferred assistant, keyboard or voice entry, spoken replies and room context. A dashboard can select a pipeline for an individual conversation. A pipeline may use a cloud provider chosen by the owner.

A registered device can report battery, charging, screen activity, display mode and last check-in. Clear the status option during naming or turn off **Settings → Status and location → Share with this home**. Optional location sharing has its own controls, including separate Android permission for background updates. See [View registration, migration and reporting](docs/mobile-app.md).

With the SmartQasa View integration 0.8.0, choose the update frequency and opt in to background readings under **Settings → Status and location**. In Home Assistant, you can change the frequency, request a fresh reading and see when and why the sensors updated. See [Sensor updates](docs/sensor-updates.md) for the intervals and automation examples.

### Android Auto

In Home Assistant, open **SmartQasa View** in the sidebar and select a registered personal View phone. Set up the [Android Auto tabs and controls](docs/mobile-app.md#android-auto), preview them in day or night mode and choose **Save layout**. The editor is part of the View integration and works independently of Portal.

### Connection, NFC and app lock

Open **Settings → Connection and diagnostics** to check the route, test your registration or choose when View stays connected. On a registered device with NFC, **Settings → NFC tags** lets you scan or write a Home Assistant tag. Personal View also offers **Settings → App lock**. See [connection and security](docs/connection-and-security.md) for setup and troubleshooting.

### Device settings

Open **View settings** for the SmartQasa View drawer. Kiosk requires the PIN or recovery code before showing it. View Kiosk and View Managed offer **Settings**, **Reload Dashboard**, **Play Store** and **Exit**. Personal View offers **Settings**, **Reload dashboard** and **Exit View**. Back moves up one level at a time. You can also swipe the drawer right or tap outside it.

In Suite Pro, use the Portal layout editor to choose what the screensaver shows and when it starts. Portal handles the timer and the first tap to wake. With **Wake on motion** enabled and camera access granted, View Kiosk and View Managed signal movement to Portal locally while the screensaver is visible.

On Phone and Kiosk, View automatically reconnects when Home Assistant is unreachable. Choose **Retry now** for an immediate attempt or **View settings** to check your connection. Kiosk settings still require the PIN.

On a phone, **Settings → Sound** opens the volume sliders directly. On a tablet, choose **Settings → Display and sound → Volume adjustments**. Choose **Status and location** for device reporting and optional location sharing. Use **Kiosk protection** for the PIN and recovery, **Remote administration** for Home Assistant controls and **Notifications** for alerts and Find my phone. See the [full list and offline recovery steps](docs/tablets.md).

**New tablet installations** start with browser recovery on and remote display, volume, maintenance and dashboard capture selected where supported. Newly enrolled View Managed tablets also enable **Start on boot** and **Restart recovery**. They preselect remote reboot, Remote Kiosk protection, app management, remote updates and automatic updates where available. **Local HTTP access** also starts selected for the current trusted home network when an HTTP address is configured. See [first setup](docs/tablets.md#managed-tablet-permissions) for details. Android permissions, location, the Home role and actual Kiosk protection remain separate choices. Updates preserve existing settings. Use the native SmartQasa View device in Home Assistant to manage a Kiosk, send an alert or ring a phone. Each installation registers directly. The app leaves old Mobile App entries and automations alone.

To enable local HTTP after setup, open **View settings**, unlock Kiosk and choose **Remote administration**. If asked, choose **Connection security → Only on my home network**, confirm your trusted home network and tap **Next**. Turn on **Local HTTP access**, check the server and network, then check the features you want. On an HTTP-only home, the selections you kept in setup take effect when you allow local access. This setting also appears under **Notifications** and, on supported managed tablets, **Software updates**. It applies to features already enabled for this home. HTTP is unencrypted. Someone on the network could read credentials or change commands. A Wi-Fi name can be copied. Only choose Ethernet or VPN if you trust every connection of that kind.

Remote volume, display, maintenance and [dashboard capture](docs/mobile-app.md#optional-kiosk-dashboard-capture) are available in View Kiosk and View Managed. Only View Managed supports APK updates and **Remote Kiosk protection**. Remote protection needs its own local permission, a PIN, device status sharing and the SmartQasa View integration 0.3.1 or later. Capture requires a compatible SmartQasa View integration and device status sharing.

Remote display and administration commands need View’s dashboard in the foreground. Live sensor updates, notifications and Find my phone use a visible background service with Android notification permission. For local Wi-Fi delivery while View is in the background, Android must let View read the exact network name. See [notification setup](docs/mobile-app.md#alerts). With only HTTP and no local grant, ordinary messages work while the dashboard is open. Find my phone can leave alarm volume at maximum.

With SmartQasa View 0.7.0 and an updated app, use [Companion-style notifications](docs/notifications.md) on View, View Kiosk and View Managed. Send camera snapshots, offer reply buttons, open dashboards, update or clear a tagged reminder and opt in to spoken announcements under **View settings → Notifications**.

### Open another app

Tap an app shortcut on your signed-in dashboard. View, View Kiosk and View Managed open the installed app directly. There is no app list to configure in View.

Use a same-window link such as `app://org.example.player`. To open a particular launcher, use its full link, such as `app://org.example.player/org.example.player.MainActivity`. View checks the installed launcher when you tap. Targeted Android intent links can also open a launcher that handles the requested data path. Embedded frames, redirects, notifications and remote commands cannot launch apps.

Use HTTPS or your approved home network for local HTTP. On return over HTTP, View rechecks the network and reloads the saved dashboard. Set **Dashboard path** to the page you want to return to. During managed protection, Android 11 or newer temporarily permits View and the opened app. Its full interface is available to the person using the tablet. Use Back or turn the display off and on to return. A recovery timer defaults to 60 minutes. Change it in Apps. Android may defer the timer. Other devices use normal Android navigation.

### Install and remove other apps on a managed tablet

In **View Managed → View settings → Apps**, choose a local APK file or load a public HTTPS link. Check the app name, version and signing certificate, then choose **Install**. Choose **Open** to use the app immediately or **Done** to return. A local file opens Android’s picker. Use a web link while protection is on. Local package management needs Android 12 or later and Device Owner enrollment.

To let Home Assistant administrators install, update, list and remove eligible apps, enable **Apps → Remote app management** on the tablet. Keep View in front. Kiosk protection and the closed settings drawer can stay as they are. No status sharing or notifications are needed.

Use HTTPS with SmartQasa View 0.4.0 or later, or trusted local HTTP with 0.4.1 or later. On your selected network, turn on **Remote administration → Local HTTP access** before enabling **Apps → Remote app management**. If the latter was already on for HTTPS, switch it off and back on to include local access. View checks signed requests and replies and remembers the home’s key after the first successful exchange. Use only a trusted network. HTTP traffic is readable and the first connection must be trusted.

In Home Assistant open **View apps**, select the tablet, paste the direct HTTPS APK link and choose **Install**. For removal, request the list, verify the app and tablet, then choose **Uninstall from tablet**. That action also removes the app’s data. The tablet never launches an app remotely. See the [tablet guide](docs/tablets.md) for limits.

### Answer a doorbell in Portal

View Managed 0.1.2-beta.1 supports targeted camera popups on a registered, unlocked tablet with Portal open, status sharing enabled and **Remote administration → Remote display** allowed. Your home needs compatible Portal and SmartQasa View integration versions and an automation targeting that tablet. The tablet stays on its current screen if View is in the background, blanked, locked or showing its settings. The automation can dismiss Portal’s screensaver.

A new alert plays one chime at the tablet’s notification volume. The camera opens muted. Unmute to listen. For a supported two-way camera, tap **Talk** to use the microphone and **Stop talk** to finish. Before first use, open **View settings → Permissions → Microphone** and allow microphone access. If an Android prompt interrupts Talk, approve it and tap Talk again. View does not grant a website ongoing microphone access. Only use local HTTP on a trusted network. Prefer HTTPS.

With an authorized door lock configured, Portal can offer **Hold to unlock**. The camera popup does not operate the lock automatically. Your Home Assistant account controls access to the camera and lock.

### Update managed tablets

In View Managed on an enrolled Android 10+ tablet, open **View settings → Settings → Software updates**. Choose Stable or Beta. You can check and install on the tablet, allow [Home Assistant to update one tablet or a group](docs/updates.md), or schedule overnight updates. New enrolled tablets start with automatic updates selected on Stable. The first updater is in 0.1.0-beta.2. Older builds require one signed in-place upgrade.

Local commands and alerts can work without internet or Link. Away from home View uses only an approved HTTPS route for these features, or pauses them. You can start with HTTPS and [add an internal URL](#find-a-registered-homes-local-address), or approve a Link during setup. An HTTPS failure never causes a switch to HTTP. GitHub release checks and downloads still need internet.

### Start View when the tablet boots

Open **View settings → Settings → Kiosk protection → Start on boot**. Android may wait until you unlock the tablet.

- On an enrolled **View Managed** tablet, the switch can open your dashboard without changing your launcher. It starts on for new setups. Upgrades preserve the previous **Restart recovery** choice for startup. The two switches then work independently.
- In **View Kiosk** or on a tablet without Device Owner enrollment, select View in the Android Home app picker. Android then opens View at startup and when you press Home.

If View is already your Home app, turning off **Start on boot** opens Android’s Home settings. Select your usual launcher to finish. Cancel to keep your current choice. Enrolled tablets also have a separate **Home app** option for changing the launcher independently.

### Enroll a dedicated device

An installer can [generate a provisioning QR and printable card](docs/provisioning.md) for an authorized, unconfigured Android tablet. Android handles management consent and installation. Only View Managed accepts enrollment. Verify **Settings → Kiosk protection → Device owner → View Managed** after setup. The Home app, Kiosk protection and remote maintenance remain separate choices.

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

[app/editions.yaml](app/editions.yaml) defines what ships in View (`personal`), View Kiosk (`kiosk`) and View Managed (`managed`). Read down a column for one app or across a row to compare a feature. The phone, display and Device Owner blocks each share an Android implementation, so change all rows in a block together. Select one of phone or display. Only View Managed can add Device Owner and it requires display.

Gradle selects the Kotlin sources, manifest, resources and dependencies and generates `Product.kt` from those choices. Sync Gradle after editing the file. Application IDs and release versions stay in [app/build.gradle.kts](app/build.gradle.kts).

Android checks test the product flags and inspect each release for missing features and code or permissions from another edition. To repeat the package check locally, build the [release artifact](docs/development.md#android-products) and run `python3 .github/check_edition.py Personal`, substituting `Kiosk` or `Managed` for the other apps. The check uses PyYAML.

Use Android Studio with JDK 21 or 25, Android SDK Platform 37.0, Build-Tools 36.0.0 and an Android 8.0 or newer device or emulator with a current WebView. The project targets API 37 and emits JVM 17 bytecode. Robolectric’s Android 17 tests need JDK 21 or newer. The wrapper pins Gradle 9.4.1 and verifies the distribution checksum.

Open this repository’s root in Studio, sync Gradle, select **app** and run on a virtual device. For a command-line build, set `JAVA_HOME` to your JDK and `ANDROID_HOME` to your SDK. Studio also recognizes the local SDK path in its generated `local.properties`.

```sh
./gradlew :core:test :provisioning:test :app:testPersonalDebugUnitTest :app:testKioskDebugUnitTest :app:testManagedDebugUnitTest
./gradlew :app:lintPersonalDebug :app:lintKioskDebug :app:lintManagedDebug :app:assembleDebug
```

On Windows PowerShell use `.\gradlew.bat` in place of `./gradlew`. Debug APKs are in `app/build/outputs/apk/<product>/debug/`. See the [build and upgrade matrix](docs/development.md#android-products). No server credentials, cloud accounts or release keys are required to build. GitHub Actions runs the same checks on main and on pull requests. It does not publish an APK or deploy anything.

## How it fits together

- `core` contains platform-independent address validation, navigation, nearby home suggestions and display settings.
- `app` owns setup, Android network discovery, WebView and resource-based light/dark styling. Android’s splash hands off to a skippable native animation while the screen loads. Disabling system animations skips the custom motion.
- `app/.../kiosk` contains display, volume, motion, recovery, Home and managed lock task controls. `app/.../provisioning` responds to Android's system setup callbacks.
- `provisioning` is a desktop installer tool. Its QR encoder and SDK checks stay out of the Android APK.
- [Development and test notes](docs/development.md) describe the trust boundaries and emulator checks. [Companion review](docs/companion-review.md) explains how to evaluate upstream improvements selectively.

## Roadmap

1. Validate more routers, private HTTPS hostnames, IPv6 discovery, local permissions and real login and recovery flows in Home Assistant and Portal.
2. Handle Home Assistant Link URL rotation, additional trusted networks and optional migration between alternate addresses for the same home.
3. Test Home behavior across tablet manufacturers and validate managed lock task, offline recovery, wallpaper and motion on dedicated test hardware.
4. Test voice hardware, long sessions and interrupted connections on a wider set of Android versions. Validate alert delivery and optional background location updates across vendor battery policies. Cloud push relays, wake words, file handling and concurrent profiles are outside this preview.

View is an independent Android shell. It does not bundle Home Assistant Companion or proprietary kiosk software. No project license has been selected. Third-party components retain their own terms.
