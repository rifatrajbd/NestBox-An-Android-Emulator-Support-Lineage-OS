"""NestBox patch for Wayondroid's helper (a45f80b): binderd runs ahead of the machine's apps.

Every call between a machine's programs goes through binderd, which ran at an ordinary priority.
Android lets an app raise its own threads this far (THREAD_PRIORITY_URGENT_DISPLAY and above).
Only binderd: with the GPU server raised as well, Chrome drew a third fewer smooth frames.

Usage: python3 scripts/patch_helper_priority.py <wayondroid-source>/app/src/main/cpp
"""
import os
import re
import sys

path = os.path.join(sys.argv[1], "rootless/rootless_instance.cpp")
s = open(path, encoding="utf-8").read()
if "nb_priority" in s:
    raise SystemExit("already patched: " + path)
i = s.index("pid_t spawn(const std::vector<std::string>& argv")
j = s.index("prctl(PR_SET_PDEATHSIG", i)
j = s.rindex("\n", i, j) + 1
s = s[:j] + "    // nb_priority: see scripts/patch_helper_priority.py\n"
         "    if (argv[0].find(\"libbinderd.so\") != std::string::npos) (void)setpriority(PRIO_PROCESS, 0, -10);\n" + s[j:]
if "#include <sys/resource.h>" not in s:
    s = s.replace("#include <sys/prctl.h>\n", "#include <sys/prctl.h>\n#include <sys/resource.h>\n", 1)
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched", path)
