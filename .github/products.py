"""Select the Android products affected by a complete push or PR diff."""
import json
import os
import re
import subprocess

ALL = ("Personal", "Kiosk", "Managed")
SOURCES = {
    "personal": ("Personal",),
    "kiosk": ("Kiosk",),
    "managed": ("Managed",),
    "store": ("Personal", "Kiosk"),
    "display": ("Kiosk", "Managed"),
}
for product in ALL:
    SOURCES["test" + product] = SOURCES["androidTest" + product] = (product,)


def affected(files):
    products = set()
    for path in files:
        if (path in {"README.md", "updates/channels.json", ".github/workflows/play-internal.yml"}
                or path.startswith(("docs/", "home-assistant/", "publishing/"))):
            continue
        if path.startswith("provisioning/"):
            products.add("Managed")
        elif path.startswith("app/src/"):
            products.update(SOURCES.get(path.split("/")[2], ALL))
        else:
            # Shared code, Gradle, workflow changes and unknown paths get full coverage.
            return list(ALL)
    return [product for product in ALL if product in products]


def select(base):
    # Manual runs, missing history and an initial push always exercise all products.
    if not re.fullmatch("[0-9a-f]{40}", base) or base == "0" * 40:
        return list(ALL)
    try:
        diff = subprocess.check_output(
            ["git", "diff", "--no-renames", "--name-only", "-z", base, "HEAD", "--"]
        )
    except subprocess.CalledProcessError:
        return list(ALL)
    # A rename out of one product and into another must test both.
    return affected(os.fsdecode(diff).split("\0")[:-1]) if diff else list(ALL)


if __name__ == "__main__":
    print(json.dumps(select(os.environ.get("BASE_SHA", ""))))
