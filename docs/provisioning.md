# Enroll View Managed as Android Device Owner

Use this installer workflow only with the **View Managed** APK on authorized dedicated tablets. Neither Play app supports QR provisioning. For a phone or a tablet that only needs full-screen browsing, install View or View Kiosk normally from Play. A PIN, the Home role, accessibility access or activating a device administrator alone cannot give View Managed ownership.

## Before you start

- Use a **new, unconfigured Android 10 or newer test tablet** with a working camera, internet access and an Android setup wizard that supports enterprise QR enrollment. Check the manufacturer's enrollment and recovery procedures.
- Plan for independent administrator recovery. Removing management can require erasing the tablet. Keep another launcher installed. Verify backups, account recovery and factory reset protection with the owner.
- If another product already manages the tablet, stop. Android allows one device owner. View has no ownership-transfer flow. Arrange an authorized migration with the existing administrator. Never reset an in-use tablet to try this guide.
- Use a trusted, standalone, release-signed View APK. Protect its signing key outside this repository and retain it for updates. Verify the signing certificate against your release records. The generator checks signature validity and package format. It cannot determine which signing identity your organization trusts.
- Provide a stable HTTPS download URL for **those exact bytes**. Use a direct link or a tagged APK asset in this repository's public GitHub Releases. Android setup needs access without credentials or a private CA. Keep the file available for the lifetime of the printed card. The generator never signs, uploads or publishes an APK.

### GitHub Releases

Use the APK's versioned release link, such as [View 0.1.0-beta.1](https://github.com/smartqasa/view-android/releases/download/v0.1.0-beta.1/View-Android-0.1.0-beta.1.apk). The tool accepts one HTTPS redirect from the tagged View asset to GitHub's release file server. It saves the original URL and the verified package checksum in the QR. Never use a temporary storage link, a moving latest URL or the release web page. Allow the tablet to reach both `github.com` and `release-assets.githubusercontent.com` during setup.

Treat a published APK as permanent. Publish a new tag and generate a new QR for different bytes. Preserve the signing identity for Android updates. Debug installs have a different signing identity. Use a spare tablet at Android's welcome screen for the first trial.

## Generate an installer card

Use the project JDK and set `ANDROID_HOME` to an SDK containing Android Build-Tools 36.0.0. From the project root, substitute your signed APK path and actual URL. The example domain is a placeholder.

```powershell
.\gradlew.bat :provisioning:qr "-PviewApk=C:\releases\view-1.0.apk" "-PviewUrl=https://downloads.example.org/view/1.0/view.apk"
```

On macOS or Linux use `./gradlew` and a local path. The desktop tool checks the signature with `apksigner`, checks View's package and provisioning entries with `aapt2`, rejects debug or test APKs, then compares the HTTPS response to your local file. A mismatch stops generation. The generator decodes the resulting QR to check it before writing.

Open the matching **View-Enrollment-…html** in `provisioning/build/qr/` and print it or display it on another screen. The card embeds the QR and works offline. A standalone PNG sits beside it. The code contains the View administrator component, download URL, [URL-safe SHA-256 package checksum](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM) and a request to keep existing system apps enabled. A different APK needs a new code. No Wi-Fi password, Home Assistant credentials, device token, PIN or management opt-ins are included.

## On the tablet

1. At the initial Android welcome screen, [tap the same spot six times](https://developers.google.com/android/management/provision-device#qr_code_method). Scan the verified card. Connect to Wi-Fi when prompted.
2. Check the management disclosures and app identity. Continue only if View is the expected administrator for this dedicated device. Android downloads, checks and installs View. Follow the setup prompts. Stop if you see a different app, checksum error or unexpected reset request.
3. Open **View Managed** and connect to Home Assistant normally. Assign a recognizable device name. Review [the selected permissions](tablets.md#managed-tablet-permissions) for this home and clear any you do not want.
4. Swipe left from the right edge and choose **Settings → Kiosk protection**. Under **Device management**, verify **Device owner** reads **View Managed**. The row appears only when Android reports both active administration and device ownership. A missing row means View Managed cannot issue owner-only commands.
5. Check **Remote administration** for separate **Remote maintenance** and **Reboot Android** permissions. Reboot requires an active Device Owner and an approved connection. Verify the tablet actually restarted after a request. Check [managed updates](updates.md) separately.
6. Test [offline recovery](tablets.md#return-to-the-normal-launcher-offline) before enabling Kiosk protection. **Start on boot** and **Restart recovery** both start on during first setup. Change them independently under **Kiosk protection**. Choose the Home app separately. View's callbacks never switch launchers, lock down the tablet, grant sensor access or enable remote commands.

## What Android verifies

Use the same enrollment QR for Android 10 and newer. On Android 10 and 11, the system handles fully managed enrollment through View’s protected `ViewAdmin` receiver. The mode selection and compliance activity is enabled only on Android 12 or later. Both components require `android.permission.BIND_DEVICE_ADMIN`. On Android 12+, [Android's provisioning flow](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#ACTION_GET_PROVISIONING_MODE) supplies allowed modes. View chooses fully managed only when offered. Missing, malformed or profile-only choices are rejected. View reports compliance only when Android confirms that its own administrator is active and View owns the device. It ignores account details, permissions and policies in QR extras.

## Isolated development checks

Run `./gradlew :provisioning:test :app:testManagedDebugUnitTest :provisioning:labQr`. The lab task verifies a local debug APK and creates **View-Emulator-Only** files. They point exclusively to `http://127.0.0.1:18481/view.apk` on the emulator. They cannot enroll a customer tablet. No server is started. For a camera test, serve just the tested APK on host loopback at that path, reverse only that port on the disposable emulator, and supply the QR to the virtual camera. Verify the decoded fields and downloaded checksum, then remove the reverse and stop the server.

Some emulator images ship without the setup wizard. On such an image, scanning and download verification can be tested separately from ownership. Use [Android's development procedure](https://developer.android.com/work/dpc/dedicated-devices/cookbook) **only on an empty disposable emulator with no accounts or owner**. Check the AVD name and serial. Replace `emulator-PORT` in each command. Never run the owner command on a personal or in-service device.

```sh
adb -s emulator-PORT emu avd name
adb -s emulator-PORT shell dpm list-owners
adb -s emulator-PORT install app/build/outputs/apk/managed/debug/app-managed-debug.apk
adb -s emulator-PORT shell dpm set-device-owner com.smartqasa.view/.mobile.ViewAdmin
adb -s emulator-PORT shell dpm list-owners
```

Require `com.smartqasa.view/.mobile.ViewAdmin` and `DeviceOwner` in Android's result. Before connecting a home or changing any settings, run the read-only Android acceptance check on that same disposable emulator.

```sh
./gradlew :app:assembleManagedDebugAndroidTest
adb -s emulator-PORT install -t app/build/outputs/apk/androidTest/managed/debug/app-managed-debug-androidTest.apk
adb -s emulator-PORT shell am instrument -w -e expectedOwner true com.smartqasa.view.test/androidx.test.runner.AndroidJUnitRunner
```

Use `expectedOwner false` for a baseline before ownership assignment. The test compares Android's owner and active admin records with View's reboot eligibility and checks that home, launcher and policy settings have not been configured. It never issues a reboot.

The development command does not exercise the setup wizard. Verify an end-to-end scan, consent, installation, recovery and signed application update on a spare supported tablet before rollout.
