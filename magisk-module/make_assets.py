"""Helper to assemble the Magisk module assets from your own dumped ColorOS files.

Expects two local directories next to this script (not included in this repo):
  orig/   - the rooted phone's original files:
            network_manifest_dsds.xml, network_manifest_ssss.xml,
            oplus.feature.android.xml, device_manifest_communication_center_aidl.xml
  pad14/  - files pulled from a ColorOS 14 tablet firmware:
            odlibs/ (lib-virtual-modem-*.so)
            plibs/  (android.hardware.radio@1.*.so, libprotobuf-cpp-lite-21.7.so,
                     vendor.oplus.hardware.communicationcenter-V*-ndk.so)
Outputs under ./assets/.
"""
from pathlib import Path
import shutil

mod = Path(__file__).resolve().parent
orig = mod / "orig"
pad14 = mod / "pad14"

(mod / "assets" / "vintf").mkdir(parents=True, exist_ok=True)
(mod / "assets" / "feature").mkdir(parents=True, exist_ok=True)
(mod / "assets" / "odmlib").mkdir(parents=True, exist_ok=True)

# 1) VINTF manifests: add vircommslot1/2 fqnames
for fn in ["network_manifest_dsds.xml", "network_manifest_ssss.xml"]:
    s = (orig / fn).read_text(encoding="utf-8")
    if "vircommslot" not in s:
        s = s.replace("<fqname>@1.5::IRadio/slot2</fqname>",
            "<fqname>@1.5::IRadio/slot2</fqname>\n        <fqname>@1.5::IRadio/vircommslot1</fqname>\n        <fqname>@1.5::IRadio/vircommslot2</fqname>")
        if "vircommslot" not in s:
            s = s.replace("<fqname>@1.5::IRadio/slot1</fqname>",
                "<fqname>@1.5::IRadio/slot1</fqname>\n        <fqname>@1.5::IRadio/vircommslot1</fqname>")
    (mod / "assets" / "vintf" / fn).write_text(s, encoding="utf-8")

# 2) feature xml: add tablet feature (optional; can break launcher layout on phones)
fx = (orig / "oplus.feature.android.xml").read_text(encoding="utf-8")
if "oplus.hardware.type.tablet" not in fx:
    fx = fx.replace("</oplus-config>", '    <oplus-feature name="oplus.hardware.type.tablet" />\n\n</oplus-config>')
(mod / "assets" / "feature" / "oplus.feature.android.xml").write_text(fx, encoding="utf-8")

# 3) extra virtual-modem libs from tablet firmware
want = {
    pad14 / "odlibs": ["lib-virtual-modem-api.so", "lib-virtual-modem-protos.so", "lib-virtual-modem-qti-ims.so", "lib-virtual-modem-radio.so"],
    pad14 / "plibs": ["android.hardware.radio@1.0.so", "android.hardware.radio@1.1.so", "android.hardware.radio@1.2.so",
                      "android.hardware.radio@1.3.so", "android.hardware.radio@1.4.so", "android.hardware.radio@1.5.so",
                      "vendor.oplus.hardware.communicationcenter-V1-ndk.so", "vendor.oplus.hardware.communicationcenter-V2-ndk.so",
                      "libprotobuf-cpp-lite-21.7.so"],
}
for d, names in want.items():
    for f in names:
        shutil.copy2(d / f, mod / "assets" / "odmlib" / f)
print("done")
