"""NestBox patch for Wayondroid's helper (a45f80b): copy files by reading them, not by asking for their holes.

Every start copies NestBox's libraries into the machine. The copy skipped what the phone's filesystem
called a hole (SEEK_DATA). On a phone where that answer is wrong the machine got a library of zeros:
"gralloc.default.so has bad ELF magic: 00000000", and Android never came up, with or without the GPU
(issue 11, TECNO BG6). Now the whole file is read; blocks that really are zero are still not written.

Usage: python3 scripts/patch_helper_copy.py <wayondroid-source>/app/src/main/cpp
"""
import os
import sys

path = os.path.join(sys.argv[1], "utils/vine_utils.cpp")
s = open(path, encoding="utf-8").read()
if "nb_copy" in s:
    raise SystemExit("already patched: " + path)
a = s.index("    const off_t total = st.st_size;\n    std::vector<char> buf(1 << 20);")
b = s.index("    if (ok && ftruncate(out, total) != 0) ok = false;", a)
s = s[:a] + '''    // nb_copy: reads everything; SEEK_DATA reports holes that are none on some phones
    const off_t total = st.st_size;
    std::vector<char> buf(1 << 20);
    constexpr size_t kBlock = 4096;
    const std::vector<char> zeros(kBlock);
    off_t pos = 0;
    uint64_t copied = 0;
    bool ok = true;

    while (ok && pos < total) {
        // Whole blocks, except at the end of the file
        size_t have = 0;
        while (have < buf.size()) {
            const ssize_t n = pread(in, buf.data() + have, buf.size() - have, pos + (off_t)have);
            if (n < 0 && errno == EINTR) continue;
            if (n < 0) ok = false;
            if (n <= 0) break;
            have += (size_t)n;
        }
        if (!ok) break;
        if (have == 0) { ok = false; break; } // shorter than its size: not a copy
        for (size_t at = 0; ok && at < have;) {
            const size_t len = std::min(kBlock, have - at);
            if (memcmp(buf.data() + at, zeros.data(), len) != 0) {
                size_t done = 0;
                while (done < len) {
                    const ssize_t n = pwrite(out, buf.data() + at + done, len - done, pos + (off_t)(at + done));
                    if (n < 0 && errno == EINTR) continue;
                    if (n <= 0) { ok = false; break; }
                    done += (size_t)n;
                }
                copied += len;
            }
            at += len;
        }
        pos += (off_t)have;
        if (progress) progress(copied);
    }

''' + s[b:]
if "#include <cstring>" not in s and "#include <string.h>" not in s:
    s = "#include <cstring>\n" + s
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched", path)
