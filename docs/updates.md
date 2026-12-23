# Update View Managed on enrolled tablets

Only View Managed contains this updater. View and View Kiosk use Google Play for updates. For in-place updates, use Android 10 or later with View Managed enrolled as [Device Owner](provisioning.md) and configured as Kiosk. Builds through beta.19 need Android 12 or later for this feature. For an enrolled tablet running beta 1, install the newer signed APK over the existing app once. Leave View installed and keep its data. The QR is for initial enrollment only.

## Prepare one tablet

1. Connect View to Home Assistant and register the tablet with a unique name. Enable **Share device status with this home** to see version and progress sensors.
2. Swipe left from the right edge or choose **View settings** from the Home Assistant sidebar. Enter the kiosk PIN and choose **Software updates** under **Settings**. On beta.10 the label is **View Managed updates**. Earlier versions may show **View updates** or put the updater under **Device settings**.
3. Select **Stable** for routine use. **Beta** follows the newest approved build across both channels. It can receive previews. Returning to Stable waits for a newer stable build. The app never downgrades. A channel with no published version shows **No release**.
4. **Software updates** shows the installed build, channel, latest release and live status. Tap **Check for updates** to refresh the result. To install, tap **Update now** (**Update software** on beta.11) and confirm. View checks the selected channel again before installing.
5. Check **Remote updates**. On a new eligible Device Owner, it starts selected in the [first setup review](tablets.md#managed-tablet-permissions). On beta.9 or beta.10 upgrades, an Off setting stays off. Turn it on here if you want remote updates. An authorized Home Assistant administrator can choose either channel, enable or disable overnight installs and request an immediate update. Limit access to trusted administrators. The regular Remote maintenance switch does not authorize updates. Home Assistant cannot grant itself access.
6. **Automatic updates** starts selected on a newly enrolled Android 10+ tablet. You can turn it off independently of Remote updates. View requests installation between 2 and 5 AM in tablet time. The first eligible check that finds no update or verifies a download consumes that night's attempt. Android can defer background jobs. A missed window waits for a later night. A manual request can install at any hour. Turning off Remote updates leaves the overnight setting unchanged.

With either option enabled View checks for new releases periodically while open, typically every six hours. The automatic option also requests a persistent hourly network job from Android. Force-stop, sleep restrictions, power loss or lack of connectivity may delay checks. Use a test tablet on Beta before approving a release for other tablets.

## Choose how this tablet receives commands

Already signed in through HTTPS? Open **Server settings → Home network** on a registered Kiosk, choose a home network and [set the internal URL](../README.md#find-a-registered-homes-local-address). The original HTTPS address can carry secure commands without another Link address or device registration.

On a new View Managed tablet, **Local HTTP access** starts selected when connected to the chosen trusted HTTP home network. Check the address and network before saving. To enable it later, open **Software updates → Local HTTP access**. If prompted, use **Connection security → Only on my home network**, choose the trusted home network and tap **Next**. Check the displayed address and network before approving unencrypted access. Check **Remote updates** and close settings. If you selected it at setup, the local approval prompt lists it. This works independently of home notifications and location sharing. Android requires precise location access to read the Wi-Fi name.

The same local grant covers the home’s enabled controls, finder and alerts. Anyone intercepting HTTP traffic could read your session or alter commands. Use HTTPS whenever possible. Changing the home network rule or internal address requires new local approval. **On any network** alone cannot authorize local commands.

While internet is down, an approved local connection can still receive update commands, including channel and schedule changes. Version checks and APK downloads still need GitHub over HTTPS. Send a missed or failed manual request again after connectivity returns. View never accepts an APK or download address from a command.

## Set up the Home Assistant controls

Open **Settings → Devices & services → SmartQasa View** in Home Assistant. Choose the registered tablet. With fresh Kiosk status and **Remote updates** enabled locally, the supported update controls appear on the device in SmartQasa View 0.3.2, subject to your entity settings. On 0.3.1 use the device configuration gear to allow them as well. Keep View on the dashboard with no settings panel open.

For an immediate update, leave View on the dashboard and use an administrator account in Home Assistant.

1. On the tablet’s Home Assistant device page, check **View release channel**. Choose Beta for preview builds.
2. Press **Check for View updates** to refresh availability. This check alone never installs a release.
3. When a newer build is available, open **View app → Update**. The tablet downloads and verifies the newest eligible release on the selected channel immediately, even if **Automatic updates** is off. Earlier integrations call the switch **Overnight View updates**.
4. After View reconnects, check **View installed version** and **Last check-in** to confirm installation.

Delivery confirms receipt only. A disconnected tablet may need a new request. Older Mobile App blueprints target previous clients. The Play distribution uses Google Play for updates and has no remote APK installation.

## Verification and recovery

On an Android 17 emulator, Beta 5 could leave the launch logo over the dashboard after an update or when selected as the Home app. Tap the logo once to reveal the dashboard on that version. Starting with Beta 6, View starts its animation on the first draw and removes it within two seconds even if Android skips the splash exit callback. Check the tablet after a trial upgrade before updating a group.

The [release index](../updates/channels.json) contains version, increasing Android version code, byte size and SHA-256 for each channel. View constructs a tagged GitHub URL for this repository. It accepts a single HTTPS redirect to this repository's release assets, checks length and checksum, and compares the APK package name, version and signing certificate with the release record and installed app. A Home Assistant command cannot supply a URL, APK or hash.

Android's [PackageInstaller](https://developer.android.com/work/dpc/dedicated-devices/cookbook) performs the replacement. If Android requests interaction, View stops and records an error. The status changes to installed only after the running package matches the expected build. A failure leaves the previous installation available. Check the network, available storage, owner status and channel before retrying. If recovery is necessary, use a newer signed build from the same signing key. Preserve tablet data and follow the [offline recovery guide](tablets.md).

For maintainers, publish a signed tagged APK and checksum first. Verify both anonymously. Only then advance the corresponding channel in a separate reviewed commit. Keep the other channel untouched. Use a strictly increasing version code across both channels and a new tag for each APK. Never replace the bytes behind a published QR. The initial Stable entry remains empty until the first approved stable release.
