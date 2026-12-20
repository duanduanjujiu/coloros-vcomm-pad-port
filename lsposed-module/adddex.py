"""Add classes.dex to unsigned.apk -> unsigned2.apk (all paths relative to this script)."""
from pathlib import Path
import zipfile

mod = Path(__file__).resolve().parent
src = mod / "unsigned.apk"
out = mod / "unsigned2.apk"
with zipfile.ZipFile(src) as zi, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zo:
    for info in zi.infolist():
        zo.writestr(info, zi.read(info.filename))
    zo.write(mod / "dex_out" / "classes.dex", "classes.dex")
print("ok")
