"""Select the Android products affected by a complete push or PR diff."""
import json
import os
from pathlib import Path
import re
import subprocess

import yaml

ROOT = Path(__file__).resolve().parents[1]
ALL = ("Personal", "Kiosk", "Managed")
GROUPS = yaml.safe_load((ROOT / "app/editions.yaml").read_text(encoding="utf-8"))
FEATURES = {name: flags for group in GROUPS.values() for name, flags in group.items()}


def source_sets(product):
    """Follow the resource overlay and shared Kotlin sources selected by Gradle."""
    display = FEATURES["kiosk"][product.lower()]
    owner = FEATURES["device_owner"][product.lower()]
    yield "managed" if owner else "kiosk" if display else "personal"
    if display:
        yield "display"
    if not owner:
        yield "store"


SOURCES = {}
for product in ALL:
    for source in source_sets(product):
        SOURCES.setdefault(source, []).append(product)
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
