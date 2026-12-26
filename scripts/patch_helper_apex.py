"""NestBox patch for Wayondroid's helper (a45f80b, GPL-3.0). Changes for system images with packed modules.

Usage: python3 scripts/patch_helper_apex.py <wayondroid-source>/app/src/main/cpp/rootless
"""
import os
import sys

folder = sys.argv[1]


def patch(name, edits, append=""):
    path = os.path.join(folder, name)
    s = open(path, encoding="utf-8").read()
    if "nb_packed_apex" in s or "vine_ext4_extract_at" in s:
        raise SystemExit("already patched: " + path)
    for old, new in edits:
        if s.count(old) != 1:
            raise SystemExit("%s: expected one match for:\n%s" % (path, old))
        s = s.replace(old, new, 1)
    s += append
    open(path, "w", encoding="utf-8", newline="\n").write(s)
    print("patched", path)


patch("ext4_extract.h", [(
    "int vine_ext4_extract(const char *image, const char *dest, const char *owners_path,\n"
    "                      char *err, unsigned long err_len);",
    "int vine_ext4_extract(const char *image, const char *dest, const char *owners_path,\n"
    "                      char *err, unsigned long err_len);\n"
    "\n"
    "int vine_ext4_extract_at(const char *image, unsigned long long offset, unsigned long long size,\n"
    "                         const char *dest, const char *owners_path, char *err, unsigned long err_len);",
)])

patch("ext4_extract.c", [
    ("    uint64_t image_size;\n",
     "    uint64_t image_size;\n    uint64_t base;  // where the filesystem starts in the file\n"),
    ("        ssize_t n = pread(fs->fd, (uint8_t *)out + done, len - done, (off_t)(off + done));",
     "        ssize_t n = pread(fs->fd, (uint8_t *)out + done, len - done, (off_t)(fs->base + off + done));"),
    ("int vine_ext4_extract(const char *image, const char *dest, const char *owners_path, char *err, unsigned long err_len)\n{",
     "int vine_ext4_extract_at(const char *image, unsigned long long offset, unsigned long long size,\n"
     "                         const char *dest, const char *owners_path, char *err, unsigned long err_len)\n{"),
    ("    fs.image_size = (uint64_t)ist.st_size;\n",
     "    if (offset > (uint64_t)ist.st_size || size > (uint64_t)ist.st_size - offset) {\n"
     "        fail(&fs, \"%s: the filesystem lies outside the file\", image);\n"
     "        goto out;\n"
     "    }\n"
     "    fs.base = offset;\n"
     "    fs.image_size = size ? size : (uint64_t)ist.st_size - offset;\n"),
    ("#ifdef VINE_EXT4_EXTRACT_MAIN\n",
     "int vine_ext4_extract(const char *image, const char *dest, const char *owners_path, char *err, unsigned long err_len)\n"
     "{\n"
     "    return vine_ext4_extract_at(image, 0, 0, dest, owners_path, err, err_len);\n"
     "}\n"
     "\n"
     "#ifdef VINE_EXT4_EXTRACT_MAIN\n"),
])

helpers = r'''
namespace {

const char* const kNbApexShim = "/system/lib64/libnb_apexd_shim.so";

uint32_t nb_le(const unsigned char* p, int n) {
    uint32_t v = 0;
    for (int i = n - 1; i >= 0; --i) v = v << 8 | p[i];
    return v;
}

bool nb_apex_payload(const std::string& apex, uint64_t* off, uint64_t* size, std::string* why) {
    const int fd = open(apex.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return fail_errno(why, "open " + apex);
    struct stat st{};
    std::vector<unsigned char> buf;
    bool ok = false;
    *why = apex + ": no apex_payload.img";
    if (fstat(fd, &st) == 0 && st.st_size > 22) {
        const off_t tail = st.st_size < 65557 ? st.st_size : 65557;
        buf.resize((size_t)tail);
        if (pread(fd, buf.data(), buf.size(), st.st_size - tail) == (ssize_t)buf.size()) {
            for (size_t i = buf.size() - 22 + 1; i-- > 0;) {
                if (nb_le(&buf[i], 4) != 0x06054b50) continue;
                const uint32_t cd_size = nb_le(&buf[i + 12], 4), cd_off = nb_le(&buf[i + 16], 4);
                if ((uint64_t)cd_off + cd_size > (uint64_t)st.st_size) break;
                std::vector<unsigned char> cd(cd_size);
                if (pread(fd, cd.data(), cd.size(), cd_off) != (ssize_t)cd.size()) break;
                for (size_t p = 0; p + 46 <= cd.size();) {
                    if (nb_le(&cd[p], 4) != 0x02014b50) break;
                    const uint32_t method = nb_le(&cd[p + 10], 2), usize = nb_le(&cd[p + 24], 4);
                    const uint32_t nl = nb_le(&cd[p + 28], 2), xl = nb_le(&cd[p + 30], 2), cl = nb_le(&cd[p + 32], 2);
                    const uint32_t loc = nb_le(&cd[p + 42], 4);
                    if (p + 46 + nl > cd.size()) break;
                    const std::string name((const char*)&cd[p + 46], nl);
                    if (name == "original_apex") *why = apex + " is a compressed APEX (not supported yet)";
                    if (name == "apex_payload.img") {
                        unsigned char lh[30];
                        if (method != 0) {
                            *why = apex + ": apex_payload.img is compressed";
                        } else if (pread(fd, lh, sizeof lh, loc) == (ssize_t)sizeof lh && nb_le(lh, 4) == 0x04034b50) {
                            *off = (uint64_t)loc + 30 + nb_le(lh + 26, 2) + nb_le(lh + 28, 2);
                            *size = usize;
                            ok = *off + *size <= (uint64_t)st.st_size;
                        }
                        break;
                    }
                    p += 46 + nl + xl + cl;
                }
                break;
            }
        }
    }
    close(fd);
    return ok;
}

bool nb_packed_apex(const std::string& R) {
    DIR* d = opendir((R + "/system/apex").c_str());
    if (!d) return false;
    bool packed = false;
    while (dirent* e = readdir(d)) {
        const std::string n = e->d_name;
        struct stat st{};
        if (n.size() > 5 && n.compare(n.size() - 5, 5, ".apex") == 0 &&
            stat((R + "/system/apex/" + n).c_str(), &st) == 0 && S_ISREG(st.st_mode))
            packed = true;
    }
    closedir(d);
    return packed;
}

bool nb_unpack_apexes(const Layout& l, std::string* error) {
    const std::string& R = l.rootfs;
    const std::string out = R + "/nestbox-apex";
    if (!mkdirs_or_fail(out, error)) return false;
    DIR* d = opendir((R + "/system/apex").c_str());
    if (!d) return true;
    std::vector<std::string> names;
    while (dirent* e = readdir(d)) {
        const std::string n = e->d_name;
        if (n.size() > 5 && n.compare(n.size() - 5, 5, ".apex") == 0) names.push_back(n);
    }
    closedir(d);
    for (const auto& n : names) {
        const std::string apex = R + "/system/apex/" + n, dest = out + "/" + n, done = dest + ".done";
        struct stat st{};
        if (stat(apex.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) continue;
        const std::string mark = std::to_string((long long)st.st_size) + " " + std::to_string((long long)st.st_mtime) + "\n";
        if (read_file(done).value_or("") == mark && is_directory(dest)) continue;
        uint64_t off = 0, size = 0;
        std::string why;
        if (!nb_apex_payload(apex, &off, &size, &why)) {
            fprintf(stderr, "nestbox: skipping %s\n", why.c_str());
            continue;
        }
        unlink(done.c_str());
        if (!remove_if_exists(dest, error)) return false;
        char err[512];
        if (vine_ext4_extract_at(apex.c_str(), off, size, dest.c_str(), (l.store + "/owners").c_str(), err, sizeof err) != 0)
            return fail(error, n + ": " + err);
        if (!write_file_atomic(done, mark)) return fail(error, "could not write " + done);
    }
    return true;
}

template <typename Edit>
bool nb_edit_rcs(const std::string& dir, const std::string& suffix, const Edit& edit, std::string* error) {
    std::vector<std::string> names;
    if (DIR* d = opendir(dir.c_str())) {
        while (dirent* e = readdir(d)) {
            const std::string n = e->d_name;
            if (n.size() > suffix.size() && n.compare(n.size() - suffix.size(), suffix.size(), suffix) == 0) names.push_back(n);
        }
        closedir(d);
    }
    for (const auto& n : names) {
        const auto rc = read_file(dir + "/" + n);
        if (!rc) continue;
        const std::string edited = edit(*rc);
        if (edited != *rc && !write_mode(dir + "/" + n, edited, 0644, error)) return false;
    }
    return true;
}

std::string nb_audio_hals(const std::string& R, std::string rc) {
    for (const char* hal : {"android.hardware.audio", "android.hardware.audio.effect"}) {
        const std::string head = std::string(hal) + "@";
        std::string version;
        if (DIR* d = opendir((R + "/vendor/lib64/hw").c_str())) {
            while (dirent* e = readdir(d)) {
                const std::string n = e->d_name;
                const size_t end = n.find("-impl.so");
                if (n.compare(0, head.size(), head) != 0 || end == std::string::npos) continue;
                const std::string v = n.substr(head.size(), end - head.size());
                if (v == "4.0") { version = v; break; }
                if (v > version) version = v;
            }
            closedir(d);
        }
        const size_t at = rc.find(head + "4.0::");
        if (!version.empty() && at != std::string::npos) rc.replace(at + head.size(), 3, version);
    }
    return rc;
}

bool nb_hwc_preload(const std::string& R, const PrepOptions& o, std::string* error) {
    const std::string shim = o.lib_dir + "/libnb_hwc_shim.so";
    if (is_regular_file(R + "/vendor/lib64/hw/hwcomposer.waydroid.so") && is_regular_file(shim)) {
        if (!copy_mode(shim, R + "/vendor/lib64/libnb_hwc_shim.so", 0644, error)) return false;
        const auto preload = [](const std::string& rc) {
            if (rc.find("libnb_hwc_shim") != std::string::npos) return rc;
            return with_service_option(rc, "vendor.hwcomposer-2-1", "setenv LD_PRELOAD /vendor/lib64/libnb_hwc_shim.so");
        };
        for (const char* dir : {"/vendor/etc/init", "/system/etc/init"})
            if (!nb_edit_rcs(R + dir, ".rc", preload, error)) return false;
    }
    return true;
}

bool nb_adapt_services(const std::string& R, const PrepOptions& o, std::string* error) {
    const auto no_keychords = [](const std::string& rc) {
        std::string out;
        size_t at = 0;
        while (at < rc.size()) {
            size_t end = rc.find('\n', at);
            end = end == std::string::npos ? rc.size() : end + 1;
            const size_t word = rc.find_first_not_of(" \t", at);
            if (word == std::string::npos || rc.compare(word, 9, "keycodes ") != 0) out += rc.substr(at, end - at);
            at = end;
        }
        return out;
    };
    for (const char* dir : {"/system/etc/init", "/system/system_ext/etc/init", "/system/product/etc/init", "/vendor/etc/init"})
        if (!nb_edit_rcs(R + dir, ".rc", no_keychords, error)) return false;
    const auto no_reboot = [](const std::string& rc) {
        std::string out;
        size_t at = 0;
        while (at < rc.size()) {
            size_t end = rc.find('\n', at);
            end = end == std::string::npos ? rc.size() : end + 1;
            const std::string line = rc.substr(at, end - at);
            at = end;
            if (line.find("reboot_on_failure") == std::string::npos) out += line;
        }
        return out;
    };
    if (!nb_edit_rcs(R + "/nestbox-apex/com.android.tethering.apex/etc", "rc", no_reboot, error)) return false;
    const auto no_bluetooth = [](const std::string& xml) {
        std::string out;
        size_t at = 0;
        while (at < xml.size()) {
            size_t end = xml.find('\n', at);
            end = end == std::string::npos ? xml.size() : end + 1;
            const std::string line = xml.substr(at, end - at);
            at = end;
            if (line.find("<feature name=\"android.hardware.bluetooth") == std::string::npos) out += line;
        }
        return out;
    };
    for (const char* dir : {"/vendor/etc/permissions", "/system/etc/permissions"})
        if (!nb_edit_rcs(R + dir, ".xml", no_bluetooth, error)) return false;
    return true;
}

bool nb_prepare_packed_apex(const Layout& l, const PrepOptions& o, std::string* error) {
    const std::string& R = l.rootfs;
    if (!nb_packed_apex(R)) return true;
    if (!nb_unpack_apexes(l, error)) return false;
    for (const char* dir : {"/apex", "/bootstrap-apex"}) {
        if (!remove_if_exists(R + dir, error) || !mkdirs_or_fail(R + dir, error)) return false;
        chmod((R + dir).c_str(), 0755);
    }
    if (!mkdirs_or_fail(R + "/dev/block", error)) return false;
    std::vector<std::string> nodes = {"/dev/loop-control"};
    for (int i = 0; i < 256; ++i) nodes.push_back("/dev/block/loop" + std::to_string(i));
    for (const auto& n : nodes) {
        if (!is_regular_file(R + n) && !write_file(R + n, "")) return fail(error, "could not create " + n);
        chmod((R + n).c_str(), 0660);
    }
    const std::string shim = o.lib_dir + "/libnb_apexd_shim.so";
    if (!is_regular_file(shim)) return fail(error, "this NestBox build has no apexd shim (libnb_apexd_shim.so)");
    if (!mkdirs_or_fail(R + "/system/lib64", error) || !copy_mode(shim, R + kNbApexShim, 0644, error)) return false;
    const std::string rc_path = R + "/system/etc/init/apexd.rc";
    const auto rc = read_file(rc_path);
    if (!rc) return fail(error, "the image has no /system/etc/init/apexd.rc");
    if (rc->find("libnb_apexd_shim") == std::string::npos) {
        std::string edited = *rc;
        for (const char* svc : {"apexd", "apexd-bootstrap", "apexd-snapshotde"})
            edited = with_service_option(edited, svc, std::string("setenv LD_PRELOAD ") + kNbApexShim);
        if (!write_mode(rc_path, edited, 0644, error)) return false;
    }
    return nb_adapt_services(R, o, error);
}

} // namespace
'''

patch("rootless_prep.cpp", [
    ("            if (n == \".\" || n == \"..\") continue;\n"
     "            struct stat st{};\n"
     "            const std::string link = R + \"/apex/\" + n;",
     "            if (n == \".\" || n == \"..\") continue;\n"
     "            struct stat ps{};\n"
     "            if (stat((R + \"/system/apex/\" + n).c_str(), &ps) == 0 && !S_ISDIR(ps.st_mode)) continue;\n"
     "            struct stat st{};\n"
     "            const std::string link = R + \"/apex/\" + n;"),
    ("    if (!remove_if_exists(l.binderfs, error)) return false;\n"
     "    for (const auto& dir : {l.binderfs, l.data, l.run, l.logs, l.instance + \"/shared\"}) {",
     "    if (!nb_hwc_preload(l.rootfs, o, error) || !nb_prepare_packed_apex(l, o, error)) return false;\n"
     "\n"
     "    if (!remove_if_exists(l.binderfs, error)) return false;\n"
     "    for (const auto& dir : {l.binderfs, l.data, l.run, l.logs, l.instance + \"/shared\"}) {"),
    ("rootless_rc(own_audio_hal, o.gpu, o.ram_mb), 0644, error)", "nb_audio_hals(R, rootless_rc(own_audio_hal, o.gpu, o.ram_mb)), 0644, error)"),
    ("bool prepare_rootfs(const Layout& l, const PrepOptions& o, std::string* error) {\n",
     helpers + "\nbool prepare_rootfs(const Layout& l, const PrepOptions& o, std::string* error) {\n"),
])

patch("rootless_instance.cpp", [(
    '    for (const char* a : {"--", "/system/bin/sh", "-c", "exec \\"$@\\"", "sh"}) out.push_back(a);\n',
    '    struct stat apex{};\n'
    '    if (stat((layout_.rootfs + "/nestbox-apex").c_str(), &apex) == 0) out.push_back("--join");\n'
    '    for (const char* a : {"--", "/system/bin/sh", "-c", "exec \\"$@\\"", "sh"}) out.push_back(a);\n',
), (
    '    // NestBox: the phone folder shared with the guest (see patch_helper.py)\n',
    '    struct stat apex{};\n'
    '    const int heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);\n'
    '    if (heap >= 0) {\n'
    '        close(heap);\n'
    '        if (stat((l.rootfs + "/nestbox-apex").c_str(), &apex) == 0) {\n'
    '            out.push_back("-b");\n'
    '            out.push_back("/dev/dma_heap/system:/dev/dma_heap/system");\n'
    '        }\n'
    '    }\n'
    '    // NestBox: the phone folder shared with the guest (see patch_helper.py)\n',
)])
patch("gralloc_gpu.c", [
    ("    case FMT_BGRA_8888: *out = (struct format_info){VIRGL_B8G8R8A8, FOURCC('A', 'R', '2', '4'), 4}; return 0;\n",
     "    case FMT_BGRA_8888: return -1; /* NestBox: no such AHardwareBuffer; gfxstream would abort */\n"),
])
