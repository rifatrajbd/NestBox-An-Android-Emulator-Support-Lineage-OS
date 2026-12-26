"""NestBox patch for Wayondroid's guest Vulkan driver (libvine_vk_gfxstream.so, Mesa 25.3.6, MIT).

Mesa's Kumquat backend waits for a fence by reading it, as if it were an eventfd. The GPU's own
fences are sync files, and reading one always fails. So a frame's present fence never looked
finished: ANGLE kept a fence and a semaphore for every frame it drew, in the app and in the GPU
server, until one of them ran out of files; and a check of an eventfd (timeout 0) waited for the GPU.

- VirtGpuKumquatSyncHelper::wait is now sync_wait(), as in Mesa's DRM backend (its vtable entry
  points at DrmSyncHelper::wait): it takes both kinds and keeps to the timeout.
- vkImportFenceFdKHR and vkResetFences close the fence imported before (Mesa does so only in
  goldfish builds).
- vkWaitForFences gives the helper milliseconds; it gave microseconds, and 0 for "no timeout".

The same in Mesa's source: scripts/mesa_vk_sync.patch.
Usage: python3 scripts/patch_vk_sync.py [libvine_vk_gfxstream.so]
"""
import hashlib
import pathlib
import struct
import sys

STOCK = "d2076f2d1d2e799ba1129d8e9e8c7d7a757e15023679a4ae43010f67fd56e59c"
LIB = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/jniLibs/arm64-v8a/libvine_vk_gfxstream.so"
TEXT = 0x4000  # .text's address minus its offset in the file
OLD_WAIT, DRM_WAIT, WAIT_SLOT = 0x1C497C, 0x1D78BC, 0x250080

# address: (instructions before, instructions after)
CODE = {
    0x1c497c: ("fd7bbea9f30b00f9fd030091f303012a28008052a1630091e003132a02018052",
               "e00000b408104139a80000341f100139004040b94000f83717dd0114c0035fd6"),
    0x15e0d4: ("880240f9e80700f960a21491e123009144930094b50600f19422009121ffff54",
               "e10314aa60a2149146930094279a0194b50600f19422009141ffff541f2003d5"),
    0x15e1ac: ("00f7fff0000c009181f6fff021140c9173f2ff97",
               "e00315aaf39901941f2003d51f2003d51f2003d5"),
    0x15e224: ("40f6fff000141d9181f6fff021140c9155f2ff97",
               "e00315aad59901941f2003d51f2003d51f2003d5"),
    0x15e84c: ("689e0f91fc0300aa08fd43d3097dd59b",
               "68fe54d3fc0300aa0861538b02050091"),
    0x15e864: ("22fd44d3",
               "1f2003d5"),
}


def main():
    path = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else LIB
    b = bytearray(path.read_bytes())
    if hashlib.sha256(b).hexdigest() != STOCK:
        for at, (_, new) in CODE.items():
            if b[at - TEXT:at - TEXT + len(new) // 2] != bytes.fromhex(new):
                raise SystemExit(f"{path}: not the library this patch is for")
        print("already patched:", path)
        return
    for at, (old, new) in CODE.items():
        old, new = bytes.fromhex(old), bytes.fromhex(new)
        if len(old) != len(new) or b[at - TEXT:at - TEXT + len(old)] != old:
            raise SystemExit(f"{path}: unexpected code at {at:#x}")
        b[at - TEXT:at - TEXT + len(new)] = new
    old = struct.pack("<QQq", WAIT_SLOT, 1027, OLD_WAIT)  # R_AARCH64_RELATIVE
    if b.count(old) != 1:
        raise SystemExit(f"{path}: the wait function's vtable entry is not there")
    i = b.index(old)
    b[i:i + 24] = struct.pack("<QQq", WAIT_SLOT, 1027, DRM_WAIT)
    path.write_bytes(b)
    print("patched", path)


if __name__ == "__main__":
    main()
