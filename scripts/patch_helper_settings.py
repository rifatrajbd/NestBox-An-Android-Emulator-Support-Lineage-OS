"""NestBox patch for Wayondroid's helper (a45f80b): About phone without the ROM's own rows
and with the machine's own Wi-Fi MAC address (nestbox.net) in place of "Unavailable".

Copies scripts/nb_settings.h (what it does and why it is safe is explained there) into the helper
and runs it on the machine's Settings app before every start; once changed there is nothing to do.

Usage: python3 scripts/patch_helper_settings.py <wayondroid-source>/app/src/main/cpp
"""
import os
import shutil
import sys

cpp = sys.argv[1]
path = os.path.join(cpp, "rootless/rootless_prep.cpp")
s = open(path, encoding="utf-8").read()
if "nb_settings.h" in s:
    raise SystemExit("already patched: " + path)


def edit(old, new):
    global s
    if s.count(old) != 1:
        raise SystemExit("%s: expected one match for:\n%s" % (path, old))
    s = s.replace(old, new, 1)


edit('#include "ext4_extract.h"\n', '#include "ext4_extract.h"\n#include "nb_settings.h"\n')
edit("""bool nb_apply_overlay(const Layout& l, std::string* error) {
    const std::string R = l.rootfs;
""", """bool nb_apply_overlay(const Layout& l, std::string* error) {
    const std::string R = l.rootfs;
    const std::string net = "\\n" + read_file(l.instance + "/nestbox.net").value_or("");
    const size_t mac_at = net.find("\\nmac=");
    const std::string mac = mac_at == std::string::npos ? "" : net.substr(mac_at + 5, 17);
    nb::hide_rom_rows(R + "/system/system_ext/priv-app/Settings/Settings.apk", mac);
    nb::hide_rom_rows(R + "/system/product/priv-app/Settings/Settings.apk", ""); // Android 10: its code needs the MAC row as it is
""")
open(path, "w", encoding="utf-8", newline="\n").write(s)
shutil.copyfile(os.path.join(os.path.dirname(os.path.abspath(__file__)), "nb_settings.h"), os.path.join(cpp, "rootless/nb_settings.h"))

path = os.path.join(cpp, "CMakeLists.txt")
s = open(path, encoding="utf-8").read()
edit("target_link_libraries(vine_helper PRIVATE vine_core)", "target_link_libraries(vine_helper PRIVATE vine_core z)")
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched", path)
