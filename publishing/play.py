"""Verify both View tracks or update one internal test release. No production path."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import HTTPRedirectHandler, Request, build_opener

APPS = {"publish-view": "com.smartqasa.view", "publish-kiosk": "com.smartqasa.view.kiosk"}
API = "https://androidpublisher.googleapis.com"
REPO = "repos/smartqasa/view-android/releases"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def play(method, url, payload=None):
    if not url.startswith(API + "/"):
        raise ValueError("Unexpected Google endpoint")
    binary = isinstance(payload, bytes)
    data = payload if payload is None or binary else json.dumps(payload).encode()
    request = Request(url, method=method, data=data, headers={
        "Content-Type": "application/octet-stream" if binary else "application/json",
        "Authorization": "Bearer " + os.environ["GOOGLE_PLAY_TOKEN"],
    })
    try:
        with build_opener(NoRedirect).open(request, timeout=180) as response:
            return json.loads(response.read() or b"{}")
    except HTTPError as error:
        # Never log the Authorization header, edit ID or raw response.
        message = "Google Play refused the request"
        try:
            message = json.loads(error.read())["error"]["message"]
        except (ValueError, KeyError, TypeError):
            pass
        raise RuntimeError(f"Play API {error.code}: {message[:350]}") from None


def bundle_path():
    return Path(os.environ["RUNNER_TEMP"]) / "signed-view.aab"


def checked(data, expected):
    if not re.fullmatch("[a-f0-9]{64}", expected) or hashlib.sha256(data).hexdigest() != expected:
        raise ValueError("Signed bundle digest mismatch")
    return data


def stage(operation, draft_id, expected):
    packages = list(APPS.values()) if operation == "verify" else [APPS[operation]]
    names = {p + ".aab" for p in packages}
    if not re.fullmatch("[1-9][0-9]{0,18}", draft_id):
        raise ValueError("Expected a numeric staging draft ID")
    draft = json.loads(subprocess.check_output(["gh", "api", f"{REPO}/{draft_id}"]))
    if draft["draft"] is not True or draft["id"] != int(draft_id):
        raise ValueError("Only an unpublished draft can supply the signed bundle")
    assets = [asset for asset in draft["assets"] if asset["name"] in names]
    if len(assets) != 1 or not 0 < assets[0]["size"] <= 100 * 1024 * 1024:
        raise ValueError("Expected one matching bundle in the staging draft")
    asset_id = int(assets[0]["id"])
    data = subprocess.check_output(
        ["gh", "api", "-H", "Accept: application/octet-stream", f"{REPO}/assets/{asset_id}"]
    )
    if len(data) != assets[0]["size"]:
        raise ValueError("Staged bundle size mismatch")
    bundle_path().write_bytes(checked(data, expected))
    print("Checked staging draft and bundle SHA-256", flush=True)


def internal(tracks):
    for row in tracks:
        if row.get("track") == "internal":
            return row
    raise RuntimeError("The internal track was not found. No release was changed. "
                       f"Track names: {[r.get('track') for r in tracks]}")


def versions(track):
    if any(item.get("status") != "completed" for item in track.get("releases", [])):
        raise ValueError("Review the existing internal test release in Play Console first")
    return sorted({int(code) for item in track.get("releases", [])
                   for code in item.get("versionCodes", [])})


def edit(package, bundle=None, notes=""):
    if package not in APPS.values():
        raise ValueError("Unknown app")
    root = f"/androidpublisher/v3/applications/{package}/edits"
    identity = quote(play("POST", API + root, {})["id"], safe="")
    path = f"{root}/{identity}"
    url = API + path
    committed = False
    try:
        current = internal(play("GET", url + "/tracks")["tracks"])
        codes = versions(current)
        if not codes:
            raise ValueError("Internal testing has no active version")
        print(f"{package} internal versions {codes}", flush=True)
        if bundle is None:
            return codes
        uploaded = play("POST", API + "/upload" + path + "/bundles?uploadType=media", bundle)
        code = int(uploaded["versionCode"])
        if code <= max(codes) or uploaded["sha256"].lower() != hashlib.sha256(bundle).hexdigest():
            raise ValueError("Google Play returned an unexpected version or digest")
        release = {"status": "completed", "versionCodes": [str(code)]}
        if notes:
            release["releaseNotes"] = [{"language": "en-US", "text": notes}]
        result = play("PUT", url + "/tracks/internal", {"track": "internal", "releases": [release]})
        if result.get("track") != "internal" or versions(result) != [code]:
            raise ValueError("Google Play did not confirm the requested internal version")
        play("POST", url + ":validate")
        play("POST", url + ":commit")
        committed = True
        print(f"Submitted {package} version {code} for internal testing", flush=True)
        return [code]
    finally:
        if not committed:
            play("DELETE", url)


def main(action):
    operation = os.environ["OPERATION"]
    if action == "stage":
        stage(operation, os.environ["DRAFT_ID"], os.environ["EXPECTED_SHA256"].lower())
        return
    if action != "run":
        raise ValueError("Unknown command")
    if operation == "verify":
        for package in APPS.values():
            edit(package)
        return
    package = APPS[operation]
    notes = os.environ.get("RELEASE_NOTES", "").strip()
    if len(notes) > 500:
        raise ValueError("Use release notes of at most 500 characters")
    bundle = checked(bundle_path().read_bytes(), os.environ["EXPECTED_SHA256"].lower())
    submitted = edit(package, bundle, notes)
    if edit(package) != submitted:
        raise RuntimeError("Release submitted. Check propagation in Play Console before retrying.")


if __name__ == "__main__":
    main(sys.argv[1])
