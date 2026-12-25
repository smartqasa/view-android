"""Inspect the release Play bundle or Managed APK built by Android checks."""
from pathlib import Path
import sys
from zipfile import ZipFile

from products import ALL, FEATURES, ROOT

# Check concrete implementations. Some classes with the same name have no-op
# alternatives in the other editions (for example AppLock and MotionWake).
MANIFEST = {
    "app_lock": ["android.permission.USE_BIOMETRIC"],
    "phone_sensors": ["com.smartqasa.view.sensors.DeviceNotifications"],
    "personal_location": ["com.smartqasa.view.LocationEvents"],
    "health_connect": ["android.permission.health.READ_STEPS"],
    "android_auto": ["com.smartqasa.view.sensors.HomeCarService"],
    "kiosk": ["android.settings.APPLICATION_DETAILS_SETTINGS"],
    "home_app": ["android.intent.category.HOME"],
    "motion_wake": ["android.permission.CAMERA", "android.hardware.camera.front"],
    "wallpaper": ["android.permission.SET_WALLPAPER"],
    "device_owner": ["android.permission.BIND_DEVICE_ADMIN", "com.smartqasa.view.mobile.ViewAdmin"],
    "provisioning": ["com.smartqasa.view.provisioning.ProvisioningActivity"],
    "app_management": ["android.permission.QUERY_ALL_PACKAGES", "android.permission.REQUEST_DELETE_PACKAGES",
                       "com.smartqasa.view.apps.PackageResult"],
    "managed_updates": ["android.permission.REQUEST_INSTALL_PACKAGES", "com.smartqasa.view.updates.OvernightJob"],
    "restart_recovery": ["com.smartqasa.view.kiosk.RecoveryReceiver"],
}
CLASSES = {
    "app_lock": ["com/smartqasa/view/UnlockHandoff"],
    "phone_sensors": ["com/smartqasa/view/sensors/DeviceSensors"],
    "personal_location": ["com/google/android/gms/location/FusedLocationProviderClient"],
    "health_connect": ["androidx/health/connect/client/HealthConnectClient", "com/smartqasa/view/health/AndroidHealth"],
    "android_auto": ["androidx/car/app/CarAppService", "com/smartqasa/view/auto/AutoClient"],
    "motion_wake": ["androidx/camera/lifecycle/ProcessCameraProvider"],
    "wallpaper": ["com/smartqasa/view/kiosk/WallpaperKt"],
    "device_owner": ["com/smartqasa/view/mobile/ViewAdmin"],
    "provisioning": ["com/smartqasa/view/provisioning/ProvisioningActivity"],
    "app_management": ["com/smartqasa/view/apps/PackageWork"],
    "managed_updates": ["com/smartqasa/view/updates/Installer", "com/smartqasa/view/updates/Updates"],
    "restart_recovery": ["com/smartqasa/view/kiosk/ReturnService"],
}


def check(product, archive):
    if MANIFEST.keys() != FEATURES.keys():
        raise ValueError(f"Missing or obsolete edition checks: {MANIFEST.keys() ^ FEATURES.keys()}")
    with ZipFile(archive) as package:
        files = package.namelist()
        bundle = archive.suffix == ".aab"
        manifest = package.read("base/manifest/AndroidManifest.xml" if bundle else "AndroidManifest.xml")
        dex = b"".join(package.read(name) for name in files if name.endswith(".dex"))
        if any(Path(name).name == "editions.yaml" for name in files):
            raise ValueError("The build policy leaked into the app")

    def expect(feature, present, item):
        if present != FEATURES[feature][product.lower()]:
            raise ValueError(f"{product} {feature}: {'unexpected' if present else 'missing'} {item}")

    for feature, names in MANIFEST.items():
        for name in names:
            # Bundle manifests use protobuf strings. APK string pools can use UTF-16.
            expect(feature, name.encode() in manifest or name.encode("utf-16-le") in manifest, name)
    for feature, names in CLASSES.items():
        for name in names:
            expect(feature, f"L{name};".encode() in dex, name)
    expect("motion_wake", any(name.endswith("/libimage_processing_util_jni.so") for name in files), "CameraX")
    print(f"{archive.name} passed all {len(FEATURES)} edition checks")


if __name__ == "__main__":
    product, = sys.argv[1:]
    if product not in ALL:
        raise SystemExit(f"Expected one of {ALL}")
    outputs = ROOT / "app/build/outputs"
    if product == "Managed":
        archive = outputs / "apk/managed/release/app-managed-release-unsigned.apk"
    else:
        archive = outputs / f"bundle/{product.lower()}Release/app-{product.lower()}-release.aab"
    check(product, archive)
