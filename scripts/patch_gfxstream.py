"""NestBox patches for Wayondroid's GPU renderer (libgfxstream_backend.so, gfxstream 7f77a8f, Apache-2.0).

A guest thread's Vulkan commands wait for the ones other threads of the app sent before them. The
renderer waited by reading the counter in a loop, which kept a CPU core at 100% for as long as it
took (forever, for an app that died in between). It now waits for the counter to change with WFE,
and after a few tries sleeps for 50 us at a time. The code is in the place of the "duplicate
command" warning above the loop. In the source: the while loop on seqnoPtr in VkDecoder::Impl::decode.

A driver may give a new image the address of one that was just destroyed. Deleting the old one then
removed the new one's entry from the address-to-handle map, and the server crashed when that image was
bound (an app that starts while another one ends). An entry is now removed only if it is of the handle
being deleted. In the source: mReverseMap.erase() in BoxedHandleManager::remove and ::update.

Usage: python3 scripts/patch_gfxstream.py [libgfxstream_backend.so]
"""
import hashlib
import pathlib
import sys

STOCK = "88d0e759c70ba0fb1cf74813feea93dd214555001dd6d471e20814f377006139"
LIB = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/jniLibs/arm64-v8a/libgfxstream_backend.so"
TEXT = 0x4000  # .text's address minus its offset in the file

# address: (instructions before, instructions after)
CODE = {
    0x4e683c: ("09020034",
               "10000014"),
    0x4e684c: ("399c0594e60300aa60008052e1e3ff90218801914214805203e5ffd0",
               "5f2003d54a0500115f050072a1010054400680528c9b059409000014"),
    0x4e688c: ("28ffdf88",
               "28ff5f88"),
    0x4e68a0: ("68ff0736",
               "68fd0736"),
    # the map's erase(), once it found the entry; all its callers keep the handle in x19 or x20
    0x586284: ("e823009109000094e00740f9ff0700f9400000b4460d039420008052fd7b42a9ffc30091c0035fd6",
               "2b0c40f97f0113eb641154fa21ffff54e823009105000094e00740f9440d0394f4ffff171f2003d5"),
}


def main():
    path = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else LIB
    b = bytearray(path.read_bytes())
    stock, done = hashlib.sha256(b).hexdigest() == STOCK, 0
    for at, (old, new) in CODE.items():
        old, new = bytes.fromhex(old), bytes.fromhex(new)
        code = bytes(b[at - TEXT:at - TEXT + len(old)])
        if code == new:
            done += 1
        elif len(old) != len(new) or code != old:
            raise SystemExit(f"{path}: unexpected code at {at:#x}")
        b[at - TEXT:at - TEXT + len(new)] = new
    if done == len(CODE):
        print("already patched:", path)
        return
    if not stock and not done:
        raise SystemExit(f"{path}: not the library this patch is for")
    path.write_bytes(b)
    print("patched", path)


if __name__ == "__main__":
    main()
