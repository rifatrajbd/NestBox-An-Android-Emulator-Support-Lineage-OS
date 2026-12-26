"""NestBox patch for tawcroot: every program's lines stay in the guest's /dev/kmsg.

It is a plain file, and each program that opened it wrote at its own offset, over the others' lines.
Usage: python3 scripts/patch_tawcroot_kmsg.py <wayondroid-source>/tawcroot
"""
import sys
p = sys.argv[1] + "/src/syscalls_fs.c"
s = open(p, encoding="utf8", newline="").read()
if "nb_kmsg" in s: sys.exit(0)
a = "	long gamepad = tawcroot_gamepad_open(dirfd, path, flags);\n"
assert s.count(a) == 1
s = s.replace(a, "	/* nb_kmsg: a plain file here, that every program logs to */\n"
                 "	if ((flags & 3) && tawc_streq(path, \"/dev/kmsg\")) flags |= 02000 /* O_APPEND */;\n" + a)
open(p, "w", encoding="utf8", newline="").write(s)
