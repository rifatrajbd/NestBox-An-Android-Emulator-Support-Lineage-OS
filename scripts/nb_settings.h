// NestBox: About phone without the ROM's own rows (LineageOS version, LineageOS legal, build date,
// vendor patch level), as on the Pixel a machine presents itself as, and with the machine's own MAC.
//
// Each row's controller class in the Settings app's compiled screens is replaced by one of
// Settings' own that is unavailable here, so the row is left out. A system app's signature block is
// read but its files are not checked against it, and no code changes, so the app stays valid. The
// shorter XML is packed again into its old place; where it would not fit the row stays.
// scripts/patch_helper_settings.py copies this file into the helper.
#pragma once

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>
#include <zlib.h>

namespace nb {

inline uint32_t u16(const uint8_t* p) { return p[0] | p[1] << 8; }
inline uint32_t u32(const uint8_t* p) { return u16(p) | u16(p + 2) << 16; }
inline void put32(uint8_t* p, uint32_t v) { for (int i = 0; i < 4; ++i) p[i] = (uint8_t)(v >> 8 * i); }

inline bool read_at(int fd, uint64_t off, std::vector<uint8_t>& b, size_t n) {
    b.resize(n);
    return pread(fd, b.data(), n, (off_t)off) == (ssize_t)n;
}

// A UTF-8 string pool entry: its length in characters and in bytes, the text, a zero
inline bool swap_string(std::vector<uint8_t>& xml, const std::string& from, const std::string& to) {
    if (from.size() > 127 || to.size() > from.size()) return false;
    std::string old = std::string(2, (char)from.size()) + from + '\0';
    std::string now = std::string(2, (char)to.size()) + to;
    now.resize(old.size(), '\0');
    for (size_t i = 0; i + old.size() <= xml.size(); ++i) {
        if (memcmp(&xml[i], old.data(), old.size()) != 0) continue;
        memcpy(&xml[i], now.data(), now.size());
        return true;
    }
    return false;
}

inline bool inflate_raw(const std::vector<uint8_t>& in, std::vector<uint8_t>& out) {
    z_stream z{};
    if (inflateInit2(&z, -15) != Z_OK) return false;
    z.next_in = const_cast<Bytef*>(in.data()); z.avail_in = (uInt)in.size();
    z.next_out = out.data(); z.avail_out = (uInt)out.size();
    const int r = inflate(&z, Z_FINISH);
    inflateEnd(&z);
    return r == Z_STREAM_END && z.avail_out == 0;
}

inline std::vector<uint8_t> deflate_raw(const std::vector<uint8_t>& in) {
    z_stream z{};
    if (deflateInit2(&z, 9, Z_DEFLATED, -15, 9, Z_DEFAULT_STRATEGY) != Z_OK) return {};
    std::vector<uint8_t> out(deflateBound(&z, (uLong)in.size()));
    z.next_in = const_cast<Bytef*>(in.data()); z.avail_in = (uInt)in.size();
    z.next_out = out.data(); z.avail_out = (uInt)out.size();
    const int r = deflate(&z, Z_FINISH);
    out.resize(r == Z_STREAM_END ? out.size() - z.avail_out : 0);
    deflateEnd(&z);
    return out;
}

// Removes the element that has the attribute value [key], with its children (Android 10's "LineageOS
// legal" is a plain link without a controller). The parts of a compiled XML file follow each other,
// so the rest moves up.
inline bool drop_element(std::vector<uint8_t>& xml, const std::string& key) {
    const std::string entry = std::string(2, (char)key.size()) + key + '\0';
    if (xml.size() < 36 || u16(&xml[0]) != 3 || u32(&xml[4]) != xml.size() || u16(&xml[8]) != 1 || !(u32(&xml[24]) & 0x100)) return false;
    const uint32_t count = u32(&xml[16]), text = 8 + u32(&xml[28]);
    uint32_t index = count;
    for (uint32_t i = 0; i < count && 36 + 4 * i + 4 <= xml.size(); ++i) {
        const uint64_t at = (uint64_t)text + u32(&xml[36 + 4 * i]);
        if (at + entry.size() <= xml.size() && memcmp(&xml[at], entry.data(), entry.size()) == 0) { index = i; break; }
    }
    if (index == count) return false;
    size_t from = 0;
    int depth = 0;
    for (size_t p = 8; p + 16 <= xml.size();) {
        const uint32_t type = u16(&xml[p]), size = u32(&xml[p + 4]);
        if (size < 8 || p + size > xml.size()) return false;
        if (type == 0x102) {
            if (depth) ++depth;
            else if (size >= 36) {
                const uint32_t n = u16(&xml[p + 28]);
                for (uint32_t i = 0; i < n && 36 + 20 * i + 20 <= size; ++i)
                    if (u32(&xml[p + 36 + 20 * i + 8]) == index) { from = p; depth = 1; }
            }
        } else if (type == 0x103 && depth && --depth == 0) {
            xml.erase(xml.begin() + (long)from, xml.begin() + (long)(p + size));
            put32(&xml[4], (uint32_t)xml.size());
            return true;
        }
        p += size;
    }
    return false;
}

// The text of string [i] in a compiled XML file's UTF-8 pool; its place in the file goes to [at]
inline std::string pool_string(const std::vector<uint8_t>& xml, uint32_t i, size_t* at = nullptr) {
    if (i >= u32(&xml[16]) || 36 + 4 * (uint64_t)i + 4 > xml.size()) return {};
    const uint64_t p = (uint64_t)8 + u32(&xml[28]) + u32(&xml[36 + 4 * i]);
    if (p + 2 > xml.size() || (xml[p] | xml[p + 1]) & 0x80 || p + 2 + xml[p + 1] > xml.size()) return {};
    if (at) *at = p + 2;
    return std::string((const char*)&xml[p + 2], xml[p + 1]);
}

// Appends a short ASCII string to the pool; returns its index
inline uint32_t add_string(std::vector<uint8_t>& xml, const std::string& text) {
    const uint32_t count = u32(&xml[16]), size = u32(&xml[12]), start = u32(&xml[28]);
    std::vector<uint8_t> tail{(uint8_t)text.size(), (uint8_t)text.size()};
    tail.insert(tail.end(), text.begin(), text.end());
    do tail.push_back(0); while (tail.size() % 4);
    xml.insert(xml.begin() + 8 + size, tail.begin(), tail.end());
    uint8_t off[4];
    put32(off, size - start);
    xml.insert(xml.begin() + 36 + 4 * count, off, off + 4);
    put32(&xml[4], (uint32_t)xml.size());
    put32(&xml[12], size + 4 + (uint32_t)tail.size());
    put32(&xml[16], count + 1);
    put32(&xml[28], start + 4);
    return count;
}

// "Device Wi-Fi MAC address" shows the machine's own address. Settings asks the Wi-Fi driver, which
// a machine does not have, and writes "Unavailable". Under another key it leaves the row alone, and
// the row's summary, a placeholder until then, becomes the address as plain text.
inline bool show_mac(std::vector<uint8_t>& xml, const std::string& mac) {
    const std::string theirs = "wifi_mac_address", ours = "nestbox_wifi_mac";
    if (mac.size() != 17 || xml.size() < 36 || u16(&xml[0]) != 3 || u32(&xml[4]) != xml.size() || u16(&xml[8]) != 1 || u16(&xml[10]) != 28 ||
        !(u32(&xml[24]) & 0x100) || u32(&xml[20]) != 0 || 8 + (uint64_t)u32(&xml[12]) + 8 > xml.size() || u32(&xml[12]) % 4) return false;
    const size_t map = 8 + u32(&xml[12]); // attribute names by index: their resource ids
    if (u16(&xml[map]) != 0x180 || map + u32(&xml[map + 4]) > xml.size()) return false;
    const uint32_t ids = (u32(&xml[map + 4]) - 8) / 4;
    for (size_t p = map; p + 16 <= xml.size();) {
        const uint32_t type = u16(&xml[p]), size = u32(&xml[p + 4]);
        if (size < 8 || p + size > xml.size()) return false;
        if (type == 0x102 && size >= 36) {
            size_t key = 0, summary = 0;
            const uint32_t n = u16(&xml[p + 28]);
            for (uint32_t i = 0; i < n && 36 + 20 * i + 20 <= size; ++i) {
                const size_t a = p + 36 + 20 * i;
                const uint32_t name = u32(&xml[a + 4]), id = name < ids ? u32(&xml[map + 8 + 4 * name]) : 0;
                if (id == 0x010101e8 && xml[a + 15] == 3) key = a;
                if (id == 0x010101e9) summary = a;
            }
            size_t at = 0;
            const std::string k = key ? pool_string(xml, u32(&xml[key + 16]), &at) : "";
            if (summary && k == ours && xml[summary + 15] == 3) { // done before: another address?
                const std::string old = pool_string(xml, u32(&xml[summary + 16]), &at);
                if (old.size() != mac.size() || old == mac) return false;
                memcpy(&xml[at], mac.data(), mac.size());
                return true;
            }
            if (summary && k == theirs) {
                memcpy(&xml[at], ours.data(), ours.size());
                const size_t before = xml.size();
                const uint32_t text = add_string(xml, mac);
                summary += xml.size() - before;
                put32(&xml[summary + 8], text);
                xml[summary + 15] = 3;
                put32(&xml[summary + 16], text);
                // The source's line numbers go: they make room for the address in the packed file
                for (size_t q = 8; q + 16 <= xml.size() && u32(&xml[q + 4]) >= 8; q += u32(&xml[q + 4]))
                    if (u16(&xml[q]) >= 0x100 && u16(&xml[q]) <= 0x104) put32(&xml[q + 8], 0);
                return true;
            }
        }
        p += size;
    }
    return false;
}

// Returns how many screens were changed (0 when there is nothing left to change)
inline int hide_rom_rows(const std::string& apk, const std::string& mac) {
    const int fd = open(apk.c_str(), O_RDWR | O_CLOEXEC);
    if (fd < 0) return 0;
    int changed = 0;
    struct stat st{};
    std::vector<uint8_t> tail, dir;
    const size_t want = 22 + 65535;
    if (fstat(fd, &st) == 0 && st.st_size > 22 &&
        read_at(fd, (uint64_t)st.st_size - std::min<uint64_t>(want, (uint64_t)st.st_size), tail, std::min<uint64_t>(want, (uint64_t)st.st_size))) {
        size_t e = tail.size() - 22;
        while (e > 0 && u32(&tail[e]) != 0x06054b50) --e;
        const uint32_t dir_size = u32(&tail[e + 12]), dir_at = u32(&tail[e + 16]);
        if (u32(&tail[e]) == 0x06054b50 && (uint64_t)dir_at + dir_size <= (uint64_t)st.st_size && read_at(fd, dir_at, dir, dir_size)) {
            const std::string pkg = "com.android.settings.deviceinfo.";
            const char* rows[] = {"firmwareversion.LineageVersionDetailPreferenceController", "firmwareversion.LineageApiVersionPreferenceController",
                                  "firmwareversion.LineageBuildDatePreferenceController",
                                  "firmwareversion.LineageVendorSecurityPatchLevelPreferenceController", "legal.LineageLicensePreferenceController"};
            for (size_t p = 0; p + 46 <= dir.size() && u32(&dir[p]) == 0x02014b50;) {
                const uint32_t name_len = u16(&dir[p + 28]), size = u32(&dir[p + 20]), full = u32(&dir[p + 24]), at = u32(&dir[p + 42]);
                const size_t entry = p;
                p += 46 + name_len + u16(&dir[p + 30]) + u16(&dir[p + 32]);
                if (p > dir.size()) break;
                const std::string name((const char*)&dir[entry + 46], name_len);
                if (name != "res/xml/my_device_info.xml" && name != "res/xml/firmware_version.xml" && name != "res/xml/about_legal.xml") continue;
                std::vector<uint8_t> head, packed, xml(full);
                if (u16(&dir[entry + 10]) != 8 || full > (1u << 20) || size > (1u << 20) || !read_at(fd, at, head, 30) || u32(&head[0]) != 0x04034b50) continue;
                const uint64_t data = (uint64_t)at + 30 + u16(&head[26]) + u16(&head[28]);
                if (!read_at(fd, data, packed, size) || !inflate_raw(packed, xml)) continue;
                bool hit = false;
                for (const std::string r : rows) {
                    // On the legal page the copyright row's: nothing answers its intent
                    hit |= swap_string(xml, pkg + r, pkg + (r[0] == 'l' ? "legal.Copyright" : "BrandedAccount") + "PreferenceController");
                }
                if (name == "res/xml/about_legal.xml") hit |= drop_element(xml, "lineagelicense");
                if (name == "res/xml/my_device_info.xml") hit |= show_mac(xml, mac);
                if (!hit) continue;
                std::vector<uint8_t> now = deflate_raw(xml);
                if (now.empty() || now.size() > size) continue;
                const uint32_t crc = (uint32_t)crc32(crc32(0, nullptr, 0), xml.data(), (uInt)xml.size()), now_size = (uint32_t)now.size();
                if (u16(&head[6]) & 8) { // a data descriptor follows the data
                    uint8_t d[16];
                    put32(d, 0x08074b50); put32(d + 4, crc); put32(d + 8, now_size); put32(d + 12, (uint32_t)xml.size());
                    now.insert(now.end(), d, d + 16);
                }
                now.resize(std::max<size_t>(now.size(), size), 0);
                uint8_t sums[12];
                put32(sums, crc); put32(sums + 4, now_size); put32(sums + 8, (uint32_t)xml.size());
                if (pwrite(fd, now.data(), now.size(), (off_t)data) != (ssize_t)now.size()) continue;
                if (!(u16(&head[6]) & 8) && pwrite(fd, sums, 12, (off_t)at + 14) != 12) continue;
                if (pwrite(fd, sums, 12, (off_t)dir_at + (off_t)entry + 16) == 12) ++changed;
            }
        }
    }
    close(fd);
    return changed;
}

} // namespace nb
