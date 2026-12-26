"""Nestbox patch for tawcroot (Wayondroid a45f80b): Android 13 does not kill itself with an app.

When an app is stopped or updated in the moment it starts, Android 13's ActivityManager kills the
process group of a record whose pid is 0 again. On a phone the group's cgroup folder is looked up
first and does not exist; without cgroups libprocessgroup goes straight to kill(-0, SIGKILL), which
is the caller's own group: system_server and zygote, so the whole system restarted. That call, by
the system user, now finds no process.

Usage: patch_tawcroot_kill.py <tawcroot dir>
"""
import sys

path = sys.argv[1] + "/src/namespace.c"
s = open(path, encoding="utf-8", newline="").read()
for old, new in [
    ("    if (!init) return TAWC_RAW(a->nr, a->a, a->b, a->c, a->d, 0, 0);\n    switch (a->nr) {\n",
     "    /* nb_kill: see scripts/patch_tawcroot_kill.py */\n"
     "    if (a->nr == __NR_kill && (int)a->a == 0 && (int)a->b == 9 && tawcroot_identity_euid() == 1000) return TAWC_ESRCH;\n"
     "    if (!init) return TAWC_RAW(a->nr, a->a, a->b, a->c, a->d, 0, 0);\n    switch (a->nr) {\n"),
    ("    tawcroot_dispatch_install_lazy(__NR_kill, namespace_signal);\n",
     "    tawcroot_dispatch_install(__NR_kill, namespace_signal);\n"),
]:
    if s.count(old) != 1:
        raise SystemExit("namespace.c: not found: " + old[:60])
    s = s.replace(old, new)
if '#include "identity.h"' not in s:
    at = s.index('#include "')
    s = s[:at] + '#include "identity.h"\n' + s[at:]
open(path, "w", encoding="utf-8", newline="").write(s)
