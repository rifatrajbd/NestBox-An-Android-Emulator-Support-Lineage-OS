"""NestBox patch for Wayondroid's helper (a45f80b, GPL-3.0). Changes for older system images.

Usage: python3 scripts/patch_helper_q.py <wayondroid-source>/app/src/main/cpp
"""
import os
import sys

root = sys.argv[1]


def patch(rel, edits):
    path = os.path.join(root, rel)
    s = open(path, encoding="utf-8").read()
    if "nb_q_" in s:
        raise SystemExit("already patched: " + path)
    for old, new in edits:
        if s.count(old) != 1:
            raise SystemExit("%s: expected one match for:\n%s" % (path, old))
        s = s.replace(old, new, 1)
    open(path, "w", encoding="utf-8", newline="\n").write(s)
    print("patched", path)


HELPERS = r'''// ---- NestBox: Android 10 images (see scripts/patch_helper_q.py) ----
namespace {

bool nb_q_image(const std::string& R) {
    return is_regular_file(R + "/init.rc") && !is_regular_file(R + "/system/etc/init/hw/init.rc");
}

uint32_t nb_q_num(const std::string& s, size_t at, int bytes) {
    uint32_t v = 0;
    for (int i = 0; i < bytes; ++i) v |= static_cast<uint32_t>(static_cast<unsigned char>(s[at + static_cast<size_t>(i)])) << (8 * i);
    return v;
}

void nb_q_put(std::string& s, uint32_t v, int bytes) {
    for (int i = 0; i < bytes; ++i) s += static_cast<char>((v >> (8 * i)) & 0xff);
}

bool nb_q_add_lib64(const std::string& apk, std::string* error) {
    std::string z = read_file(apk).value_or("");
    const std::string name = "lib/arm64-v8a/libempty_arm64.so";
    const size_t end = z.rfind(std::string("PK\x05\x06", 4));
    if (end == std::string::npos || z.size() - end < 22 || z.find("lib/arm64-v8a/") != std::string::npos) return true;
    const uint32_t count = nb_q_num(z, end + 10, 2), size = nb_q_num(z, end + 12, 4), dir = nb_q_num(z, end + 16, 4);
    if (dir < 16 || static_cast<size_t>(dir) + size != end || count >= 0xffff || z.compare(dir - 16, 16, "APK Sig Block 42") == 0) return true;
    std::string same;
    nb_q_put(same, 10, 2); nb_q_put(same, 0, 2); nb_q_put(same, 0, 2); nb_q_put(same, 0, 2); nb_q_put(same, 0x3a21, 2);
    nb_q_put(same, 0, 4); nb_q_put(same, 0, 4); nb_q_put(same, 0, 4);
    nb_q_put(same, static_cast<uint32_t>(name.size()), 2); nb_q_put(same, 0, 2);
    const std::string local = std::string("PK\x03\x04", 4) + same + name;
    std::string entry("PK\x01\x02\x0a\x00", 6);
    entry += same;
    nb_q_put(entry, 0, 2); nb_q_put(entry, 0, 2); nb_q_put(entry, 0, 2); nb_q_put(entry, 0, 4); nb_q_put(entry, dir, 4);
    entry += name;
    std::string tail("PK\x05\x06\x00\x00\x00\x00", 8);
    nb_q_put(tail, count + 1, 2); nb_q_put(tail, count + 1, 2);
    nb_q_put(tail, size + static_cast<uint32_t>(entry.size()), 4); nb_q_put(tail, dir + static_cast<uint32_t>(local.size()), 4);
    nb_q_put(tail, 0, 2);
    const std::string list = z.substr(dir, size);
    z.resize(dir);
    return write_mode(apk, z + local + list + entry + tail, 0644, error);
}

bool nb_q_prepare(const Layout& l, const PrepOptions& o, std::string* error) {
    const std::string& R = l.rootfs;
    const std::string marker = R + "/.nestbox-selinux-compat";
    if (!nb_q_image(R)) return remove_if_exists(marker, error);
    if (!write_mode(marker, "1\n", 0644, error)) return false;
    if (!remove_if_exists(R + "/apex", error) || !mkdirs_or_fail(R + "/apex", error)) return false;
    chmod((R + "/apex").c_str(), 0755);
    for (const char* kind : {"conf", "ctl", "pcm"}) {
        const std::string file = std::string("/hw/libasound_module_") + kind + "_pulse.so";
        const std::string from = R + "/vendor/lib64" + file, to = R + "/vendor/lib" + file;
        if (is_regular_file(from) && is_regular_file(to) && !copy_mode(from, to, 0644, error)) return false;
    }
    if (o.host_has_32bit) return true;
    if (!is_regular_file(R + "/init.zygote64.rc")) {
        const auto z = read_file(R + "/init.zygote64_32.rc");
        if (!z) return fail(error, "the image has neither init.zygote64.rc nor init.zygote64_32.rc");
        if (!write_mode(R + "/init.zygote64.rc", zygote64_rc(*z), 0644, error)) return false;
    }
    const std::string hw = R + "/system/etc/init/hw";
    if (!mkdirs_or_fail(hw, error) || !copy_mode(R + "/init.zygote64.rc", hw + "/init.zygote64.rc", 0644, error)) return false;
    const std::string defaults = R + "/system/etc/prop.default";
    for (const std::string& f : {defaults, R + "/vendor/default.prop"}) {
        const auto text = read_file(f);
        if (!text) continue;
        const std::string edited = props_64bit_only(*text);
        if (edited != *text && !write_mode(f, edited, 0644, error)) return false;
    }
    const std::string build = R + "/system/build.prop";
    const std::string before = read_file(build).value_or("");
    std::string after;
    for (const std::string& line : split_lines(before)) {
        if (line.compare(0, 23, "ro.product.cpu.abilist=") == 0) after += "ro.product.cpu.abilist=arm64-v8a\n";
        else if (line.compare(0, 25, "ro.product.cpu.abilist32=") == 0) after += "ro.product.cpu.abilist32=\n";
        else after += line + "\n";
    }
    if (!nb_q_add_lib64(R + "/system/product/priv-app/Phonesky/Phonesky.apk", error)) return false;
    return before.empty() || after == before || write_mode(build, after, 0644, error);
}

bool nb_q_finish(const Layout& l, const PrepOptions& o, bool audio, std::string* error) {
    const std::string& R = l.rootfs;
    if (!nb_q_image(R)) return true;
    const std::string init_dir = R + "/system/product/etc/init";
    std::string rc;
    for (std::string line : split_lines(read_file(init_dir + "/vine-rootless.rc").value_or(""))) {
        if (line.find("task_profiles") != std::string::npos) continue;
        const std::string bind = "mount none /mnt/user/0 /storage ";
        const size_t user = line.find(bind);
        if (user != std::string::npos) line.replace(user, bind.size(), "mount none /mnt/runtime/default /storage ");
        const size_t hub = line.find(" context_hub");
        if (hub != std::string::npos) line.erase(hub, 12);
        const std::string own = "service vendor.audio-hal ";
        if (line.compare(0, own.size(), own) == 0) line = "service vendor.audio-hal-2-0 " + line.substr(own.size());
        rc += line + "\n";
    }
    rc += "\nservice vendor.camera-provider-2-4 /system/bin/true\n"
              "    class hal\n    disabled\n    oneshot\n    override\n";
    if (!write_mode(init_dir + "/vine-rootless.rc", rc, 0644, error)) return false;
    if (audio && !remove_if_exists(R + "/vendor/etc/init/android.hardware.audio@2.0-service.rc", error)) return false;

    const std::string vk = R + "/vendor/lib64/hw/vulkan.gfxstream.so";
    if (o.gpu) {
        std::string so = read_file(vk).value_or("");
        const std::string sync("\0libsync.so", 12), q("\0libnbq.so\0", 12);
        const size_t at = so.find(sync);
        if (at == std::string::npos) return fail(error, "Android 10's GPU driver could not be set up");
        so.replace(at, sync.size(), q);
        if (!write_mode(vk, so, 0644, error) ||
            !copy_mode(o.lib_dir + "/libnb_q_gpu.so", R + "/vendor/lib64/libnbq.so", 0644, error) ||
            !symlink_over("egl/libGLESv2_angle.so", R + "/vendor/lib64/libGLESv2_angle.so", error)) return false;
        const std::string prop = R + "/vendor/waydroid.prop";
        if (!write_mode(prop, read_file(prop).value_or("") + "service.sf.present_timestamp=0\n"
                "debug.angle.feature_overrides_enabled=disableProgramBinary\n", 0644, error)) return false;
    }

    const std::string stagefright = R + "/system/lib64/libstagefright.so";
    std::string code = read_file(stagefright).value_or("");
    const std::string no_init("\x53\x02\x80\x12\xe8\x43\x40\xf9\x88\x04\x00\xb5\x35\x00\x00\x14", 16);
    const size_t place = code.find(no_init);
    if (place != std::string::npos && code.find(no_init, place + 4) == std::string::npos) {
        code.replace(place, 4, std::string("\x13\x00\x80\x52", 4));
        if (!write_mode(stagefright, code, 0644, error)) return false;
    }

    const std::string prop = R + "/system/product/build.prop";
    const std::string props = read_file(l.instance + "/nestbox.prop").value_or("");
    std::string text = read_file(prop).value_or("");
    const size_t b = text.find("\n# nestbox-begin");
    if (b != std::string::npos) text.erase(b);
    while (!text.empty() && text.back() == '\n') text.pop_back();
    text += std::string("\n# nestbox-begin\nro.apex.updatable=false\n") + "config.disable_cameraservice=true\n"
            "waydroid.active_apps=Waydroid\n" + props + "\n# nestbox-end\n";
    if (!write_mode(prop, text, 0644, error)) return false;

    std::string q = "# NestBox: emulated storage without sdcardfs or FUSE\n"
                    "on post-fs-data\n"
                    "    mkdir /data/media/0 0770 media_rw media_rw\n"
                    "    mkdir /mnt/user/0 0755 root root\n"
                    "    symlink /storage/emulated/0 /mnt/user/0/primary\n";
    for (const char* view : {"default", "read", "write", "full"}) {
        const std::string dir = std::string("/mnt/runtime/") + view;
        q += "    mkdir " + dir + "/emulated 0755 root root\n"
             "    mount none /data/media " + dir + "/emulated bind rec\n";
    }
    if (!write_mode(init_dir + "/nestbox-storage-q.rc", q, 0644, error)) return false;
    const std::string shim = o.lib_dir + "/libnb_vold_q_shim.so", vold = R + "/system/etc/init/vold.rc";
    const std::string first = "LD_PRELOAD /system/lib64/libvine_vold_shim.so";
    std::string v = read_file(vold).value_or("");
    const size_t at = v.find(first);
    if (at == std::string::npos || !is_regular_file(shim)) return fail(error, "Android 10's vold could not be set up");
    if (!copy_mode(shim, R + "/system/lib64/libnb_vold_q_shim.so", 0644, error)) return false;
    if (v.find("libnb_vold_q_shim") == std::string::npos) {
        v.insert(at + first.size(), ":/system/lib64/libnb_vold_q_shim.so");
        if (!write_mode(vold, v, 0644, error)) return false;
    }
    return true;
}

} // namespace

'''

patch("rootless/rootless_prep.cpp", [
    ("std::string waydroid_prop(int dpi, bool gpu) {\n", "std::string waydroid_prop(int dpi, bool gpu, bool nb_q_angle) {\n"),
    ('           "ro.hardware.egl=angle\\n" +\n',
     '           (nb_q_angle ? "ro.hardware.egl=angle\\n" : "ro.hardware.egl=swiftshader\\ndebug.hwui.renderer=skiagl\\n") +\n'),
    ('           "ro.opengles.version=196610\\n"\n',
     '           + (nb_q_angle ? "ro.opengles.version=196610\\n" : "ro.opengles.version=196608\\n") +\n'),
    ("waydroid_prop(o.dpi, o.gpu), 0644", 'waydroid_prop(o.dpi, o.gpu, o.gpu || !is_regular_file(R + "/vendor/lib64/egl/libEGL_swiftshader.so")), 0644'),
    ("bool prepare_rootfs(const Layout& l, const PrepOptions& o, std::string* error) {\n",
     HELPERS + "bool prepare_rootfs(const Layout& l, const PrepOptions& o, std::string* error) {\n"),
    (" || !nb_prepare_packed_apex(l, o, error)) return false;\n",
     " || !nb_prepare_packed_apex(l, o, error) || !nb_q_prepare(l, o, error)) return false;\n"),
    ("""                               is_elf32(R + "/vendor/bin/hw/android.hardware.audio.service");
""", """                               (is_elf32(R + "/vendor/bin/hw/android.hardware.audio.service") ||
                                is_elf32(R + "/vendor/bin/hw/android.hardware.audio@2.0-service"));
"""),
    ("""own_audio_hal ? "android.hardware.audio.service" : "", error)""",
     """!own_audio_hal ? "" : nb_q_image(R) ? "android.hardware.audio" : "android.hardware.audio.service", error)"""),
    ("    return nb_apply_overlay(l, error);\n", "    return nb_apply_overlay(l, error) && nb_q_finish(l, o, own_audio_hal, error);\n"),
    ("""    // left by NestBox 0.6-0.7 (Android 10 port)
    if (!remove_if_exists(init_dir + "/nestbox-storage-q.rc", error)) return false;
""", ""),
])

patch("rootless/rootless_instance.cpp", [("""    const auto env = guest_env();

    int report[2];
""", """    auto env = guest_env();
    timespec ts{};
    clock_gettime(CLOCK_BOOTTIME, &ts);
    env.push_back("INIT_STARTED_AT=" + std::to_string((int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec));
    env.push_back("INIT_SELINUX_TOOK=0");

    int report[2];
"""), ("""    if (stat((layout_.rootfs + "/nestbox-apex").c_str(), &apex) == 0) out.push_back("--join");
""", """    if (stat((layout_.rootfs + "/nestbox-apex").c_str(), &apex) == 0 ||
        stat((layout_.rootfs + "/.nestbox-selinux-compat").c_str(), &apex) == 0) out.push_back("--join");
"""), ("#include <csignal>\n", "#include <csignal>\n#include <ctime>\n")])

patch("CMakeLists.txt", [("target_link_options(vine_hal_service PRIVATE -pie", "# nb_q_: snd_pcm_htimestamp\ntarget_link_options(vine_hal_service PRIVATE -pie -Wl,--export-dynamic-symbol=snd_pcm_htimestamp")])

patch("rootless/hal_service.cpp", [("} // namespace\n\nint main(", r"""// nb_q_register: "android.hardware.audio@4.0::IDevicesFactory" from its -impl library
int nb_q_register(const std::string& iface) {
    const size_t at = iface.find('@'), sep = iface.find("::"), dot = iface.find('.', at);
    if (at == std::string::npos || sep == std::string::npos || dot == std::string::npos || dot > sep) return -1;
    const std::string package = iface.substr(0, sep), name = iface.substr(sep + 2);
    void* impl = dlopen(("/vendor/lib64/hw/" + package + "-impl.so").c_str(), RTLD_NOW);
    void* lib = impl ? dlopen((package + ".so").c_str(), RTLD_NOW) : nullptr;
    if (!lib) return -1;
    std::string sym = "_ZN7android";
    for (size_t from = 8; from < at;) {
        size_t end = iface.find('.', from);
        if (end == std::string::npos || end > at) end = at;
        sym += std::to_string(end - from) + iface.substr(from, end - from);
        from = end + 1;
    }
    const std::string version = "V" + iface.substr(at + 1, dot - at - 1) + "_" + iface.substr(dot + 1, sep - dot - 1);
    sym += std::to_string(version.size()) + version + std::to_string(name.size()) + name + "17registerAsServiceERKNSt3__1";
    const char base = sym.find("6effect") == std::string::npos ? '4' : '5';
    sym += "12basic_stringIcNS";
    sym += base;
    sym += "_11char_traitsIcEENS";
    sym += base;
    sym += "_9allocatorIcEEEE";
    using Fetch = void* (*)(const char*);
    using Register = int (*)(void*, const std::string&);
    const auto fetch = reinterpret_cast<Fetch>(dlsym(impl, ("HIDL_FETCH_" + name).c_str()));
    const auto add = reinterpret_cast<Register>(dlsym(lib, sym.c_str()));
    void* service = fetch && add ? fetch("default") : nullptr;
    return service ? add(service, "default") : -1;
}

} // namespace

extern "C" __attribute__((visibility("default"), used)) int snd_pcm_htimestamp(void* pcm, unsigned long* avail, timespec* at) {
    using Fn = int (*)(void*, unsigned long*, timespec*);
    static const Fn real = [] {
        void* lib = dlopen("libasound.so", RTLD_NOW);
        return lib ? reinterpret_cast<Fn>(dlsym(lib, "snd_pcm_htimestamp")) : nullptr;
    }();
    if (!real) return -ENOSYS;
    const int result = real(pcm, avail, at);
    timespec boot{}, date{};
    clock_gettime(CLOCK_MONOTONIC, &boot);
    clock_gettime(CLOCK_REALTIME, &date);
    const auto ns = [](const timespec& t) { return static_cast<int64_t>(t.tv_sec) * 1000000000LL + t.tv_nsec; };
    if (result == 0 && at && llabs(ns(*at) - ns(date)) < llabs(ns(*at) - ns(boot))) {
        const int64_t t = ns(boot) - (ns(date) - ns(*at));
        at->tv_sec = static_cast<time_t>(t / 1000000000LL);
        at->tv_nsec = static_cast<long>(t % 1000000000LL);
    }
    return result;
}

int main("""), ("#include <cstdio>\n", "#include <cerrno>\n#include <cstdint>\n#include <cstdio>\n#include <cstdlib>\n#include <ctime>\n"), (
    "    if (!reg || !configure || !join) {\n", "    if (!configure || !join) {\n"), (
    '        if (reg(iface, iface, "default") == 0) {\n', '        if ((reg ? reg(iface, iface, "default") : nb_q_register(iface)) == 0) {\n'), (
    r"""cannot register %s\n", argv[i]);""", r"""cannot register %s: %s\n", argv[i], dlerror());""")])
