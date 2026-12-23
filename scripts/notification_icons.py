"""Refresh the offline Android notification font from the pinned upstream package."""

import base64
import gzip
import hashlib
import io
from pathlib import Path
import re
import tarfile
from urllib.request import urlopen

SOURCE = "https://registry.npmjs.org/@mdi/font/-/font-7.4.47.tgz"
INTEGRITY = "43MtGpd585SNzHZPcYowu/84Vz2a2g31TvPMTm9uTiCSWzaheQySUcSyUH/46fPnuPQWof2yd0pGBtzee/IQWw=="
OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/mdi"


def main():
    with urlopen(SOURCE, timeout=30) as response:
        bundle = response.read()
    if hashlib.sha512(bundle).digest() != base64.b64decode(INTEGRITY):
        raise ValueError("Unexpected @mdi/font archive")
    with tarfile.open(fileobj=io.BytesIO(bundle)) as package:
        css = package.extractfile("package/css/materialdesignicons.css").read().decode()
        font = package.extractfile("package/fonts/materialdesignicons-webfont.ttf").read()
        license_text = package.extractfile("package/LICENSE").read().decode().replace("\r\n", "\n")
    names = dict(re.findall(r'\.mdi-([a-z0-9-]+)::before\s*\{\s*content:\s*"\\([0-9A-F]+)"', css))
    if len(names) < 7000 or "cellphone" not in names:
        raise ValueError("Incomplete icon mapping")
    index = "".join(f"{name}={value}\n" for name, value in sorted(names.items()))
    OUTPUT.mkdir(exist_ok=True, parents=True)
    (OUTPUT / "icons.ttf").write_bytes(font)
    # Android builds transparently decompress files whose names end in .gz.
    with (OUTPUT / "names.bin").open("wb") as target:
        with gzip.GzipFile(fileobj=target, filename="", mode="wb", mtime=0) as compressed:
            compressed.write(index.encode("ascii"))
    (OUTPUT / "NOTICE.txt").write_text(
        f"Material Design Icons, @mdi/font 7.4.47\n{SOURCE}\n"
        "Font unchanged. Name lookup generated from the distributed CSS.\n\n" + license_text,
        encoding="utf-8", newline="\n",
    )
    print(f"Indexed {len(names)} Material Design Icons")


if __name__ == "__main__":
    main()
