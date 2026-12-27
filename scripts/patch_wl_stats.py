"""NestBox patch for Wayondroid's Wayland server (a45f80b, GPL-3.0): how smoothly frames move.

While a machine draws, vine_wl.log gets a line about every 10 seconds: frames per second, how long a
screen buffer is away before the guest may draw into it again, and how many are away at once. When
all of them are, the guest waits: that is what "slow drawing" on a phone looks like from here.

Usage: python3 scripts/patch_wl_stats.py <wayondroid-source>/app/src/main/cpp   (after patch_wl_sync.py)
"""
import os
import sys

path = os.path.join(sys.argv[1], "display/wayland/wl_server.cpp")
s = open(path, encoding="utf-8").read()
if "nb_stats" in s:
    raise SystemExit("already patched: " + path)


def edit(old, new):
    global s
    if s.count(old) != 1:
        raise SystemExit("%s: expected one match for:\n%s" % (path, old))
    s = s.replace(old, new, 1)


edit("class Client;\n\n// One request being decoded\n", """// NestBox: see scripts/patch_wl_stats.py
struct NbStats {
    uint32_t from = 0, last = 0, frames = 0, back = 0, away_ms = 0, away_max = 0, out = 0, out_max = 0, lines = 0;
} nb_stats;

class Client;

// One request being decoded
""")
edit("    held_.push_back({surface, buffer, seq, true, 0});\n", """    held_.push_back({surface, buffer, seq, true, 0, now_ms()});
    NbStats& t = nb_stats;
    const uint32_t now = now_ms();
    if (!t.from || now - t.last > 1000) { // drawing starts again: pauses are not slowness
        const uint32_t lines = t.lines;
        t = NbStats{};
        t.lines = lines;
        t.from = now;
    }
    t.last = now;
    ++t.frames;
    t.out += (uint32_t)held_.size();
    t.out_max = std::max(t.out_max, (uint32_t)held_.size());
    if (now - t.from >= 10000) {
        if (t.lines++ < 2000) {
            char line[160];
            snprintf(line, sizeof line, "drawing: %.1f fps, buffers away %.1f ms (longest %u), %.1f at once (most %u)",
                     t.frames * 1000.0 / (now - t.from), t.back ? (double)t.away_ms / t.back : 0.0, t.away_max,
                     (double)t.out / t.frames, t.out_max);
            server_->log(line);
        }
        t.from = 0;
    }
""")
edit("            event(h.buffer, 0);\n            held_.erase(", """            event(h.buffer, 0);
            ++nb_stats.back;
            nb_stats.away_ms += now - h.at_ms;
            nb_stats.away_max = std::max(nb_stats.away_max, now - h.at_ms);
            held_.erase(""")
i = s.index("struct Held {")
j = s.index("};", i)
s = s[:j] + "    uint32_t at_ms; // when it was shown\n    " + s[j:]
if "#include <algorithm>" not in s:
    s = s.replace("#include <", "#include <algorithm>\n#include <", 1)
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched", path)
