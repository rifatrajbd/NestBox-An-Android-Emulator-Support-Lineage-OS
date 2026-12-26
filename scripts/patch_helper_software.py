"""NestBox patch for Wayondroid's helper (a45f80b): software rendering that starts and draws right.

1. Without the GPU the guest draws with Mesa's llvmpipe, whose shaders LLVM compiles on the phone. LLVM
22 takes the processor's name from /proc/cpuinfo and assumes everything that model can do. Phone
makers switch parts of it off: on a Cortex-A720 without SVE the first shader was an illegal
instruction, SurfaceFlinger crashed over and over, and Android 13 and 16 never started. (Mesa 26.2,
in Android 17, asks the kernel.) The guest's LLVM no longer finds the file and compiles for any
64-bit ARM processor. Apps still read the real one.

2. The renderer starts every row of a picture at a multiple of 64 bytes, the ROM's gralloc right after
the last one. In windows of any other width each row was shifted a bit further: permission prompts and
other dialogs were slanted stripes (Wayondroid issue #4). Buffers now have the renderer's rows.

Usage: python3 scripts/patch_helper_software.py <wayondroid-source>/app/src/main/cpp
"""
import os
import sys

shim = os.path.join(sys.argv[1], "rootless/gralloc_shim.c")
s = open(shim, encoding="utf-8", newline="").read()
if "nb_rows" not in s:
    old = "    return real_alloc(dev, w, (h + PAD_ROWS"
    if s.count(old) != 1:
        raise SystemExit("gralloc_shim.c: real_alloc not found")
    s = s.replace(old, """    /* nb_rows: 64 bytes, as lavapipe has them (scripts/patch_helper_software.py) */
    const int nb_rows = format == 4 /* RGB_565 */ ? 32 : 16;
    w = (w + nb_rows - 1) / nb_rows * nb_rows;
""" + old)
    open(shim, "w", encoding="utf-8", newline="").write(s)

path = os.path.join(sys.argv[1], "rootless/rootless_prep.cpp")
s = open(path, encoding="utf-8", newline="").read()
if "nb_llvm_cpu" in s:
    raise SystemExit("already patched: " + path)


def swap(old, new):
    global s
    if s.count(old) != 1:
        raise SystemExit("not found: " + old[:70])
    s = s.replace(old, new)


swap("std::string waydroid_prop(int dpi, bool gpu", r'''// The guest's LLVM must not guess the processor's abilities from its name (scripts/patch_helper_software.py)
bool nb_llvm_cpu(const std::string& R, std::string* error) {
    const std::string dir = R + "/vendor/lib64";
    DIR* d = opendir(dir.c_str());
    if (!d) return true;
    std::vector<std::string> names;
    while (const dirent* e = readdir(d)) names.emplace_back(e->d_name);
    closedir(d);
    for (const std::string& n : names) {
        if (n.rfind("libLLVM", 0) != 0) continue;
        const std::string lib = dir + "/" + n, done = dir + "/." + n + ".nb";
        // The mark holds the changed library's time: one unpacked anew has another
        struct stat a{};
        if (stat(lib.c_str(), &a) != 0 || !S_ISREG(a.st_mode)) continue;
        if (read_file(done).value_or("") == std::to_string(a.st_mtime)) continue;
        const int fd = open(lib.c_str(), O_RDWR | O_CLOEXEC | O_NOFOLLOW);
        if (fd < 0) return fail_errno(error, "open " + lib);
        void* p = mmap(nullptr, (size_t)a.st_size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        close(fd);
        if (p == MAP_FAILED) return fail_errno(error, "mmap " + lib);
        static const char kFile[] = "/proc/cpuinfo"; // with its end
        char* at = (char*)memmem(p, (size_t)a.st_size, kFile, sizeof kFile);
        if (at) at[sizeof kFile - 2] = '-';
        munmap(p, (size_t)a.st_size);
        if (stat(lib.c_str(), &a) != 0 || !write_file(done, std::to_string(a.st_mtime))) return fail_errno(error, "mark " + done);
    }
    return true;
}

std::string waydroid_prop(int dpi, bool gpu''')
swap("|| !nb_q_prepare(l, o, error)) return false;", "|| !nb_q_prepare(l, o, error)) return false;\n"
     "    if (!o.gpu && !nb_llvm_cpu(l.rootfs, error)) return false;")
if "#include <sys/mman.h>" not in s:
    swap("#include <sys/stat.h>\n", "#include <sys/mman.h>\n#include <sys/stat.h>\n")
open(path, "w", encoding="utf-8", newline="").write(s)
print("patched", path)
