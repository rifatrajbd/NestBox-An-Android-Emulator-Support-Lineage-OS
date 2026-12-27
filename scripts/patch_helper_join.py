"""NestBox patch for Wayondroid's helper (a45f80b): commands run inside the machine's session.

/apex and /linkerconfig are mounts of the running session. Commands NestBox starts in a machine saw
them only on Android 10 and 14+. On Android 13 the linker then found no configuration and every
command written in Java failed ("libnativeloader.so not found"), such as the media scan after an import.

Usage: python3 scripts/patch_helper_join.py <wayondroid-source>/app/src/main/cpp
       (after patch_helper_apex.py and patch_helper_q.py)
"""
import os
import re
import sys

path = os.path.join(sys.argv[1], "rootless/rootless_instance.cpp")
s = open(path, encoding="utf-8").read()
if "nb_join" in s:
    raise SystemExit("already patched: " + path)
s, n = re.subn(r"(?:    // nb_packed_apex: /apex exists[^\n]*\n)?    struct stat apex\{\};\n    if \(stat\(.*?out\.push_back\(\"--join\"\);\n",
               '    // nb_join: /apex and /linkerconfig exist only as mounts of the running session\n    out.push_back("--join");\n', s, flags=re.S)
if n != 1:
    raise SystemExit("%s: expected one match, found %d" % (path, n))
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched", path)
