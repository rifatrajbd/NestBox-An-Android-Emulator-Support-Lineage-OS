"""NestBox patch for Wayondroid's helper (a45f80b): installs the layer in front of the GPU driver.

The machine's driver goes in as vulkan.gfxstream_real.so and scripts/nb_vk_guest.cpp, which saves
round trips to the GPU server, in its place.

Usage: python3 scripts/patch_helper_vk.py <wayondroid-source>/app/src/main/cpp   (after patch_helper_q.py)
"""
import os
import sys


def edit(name, *changes):
    path = os.path.join(sys.argv[1], name)
    s = open(path, encoding="utf-8").read()
    for old, new in changes:
        if s.count(old) != 1:
            raise SystemExit("%s: expected one match, found %d: %s" % (path, s.count(old), old))
        s = s.replace(old, new)
    open(path, "w", encoding="utf-8", newline="\n").write(s)
    print("patched", path)


edit("rootless/rootless_instance.cpp",
     ('"libgfxstream_backend.so", "libvine_vk_gfxstream.so"}', '"libgfxstream_backend.so", "libvine_vk_gfxstream.so", "libnb_vk_guest.so"}'))
edit("rootless/rootless_prep.cpp",
     ('const std::string vk = R + "/vendor/lib64/hw/vulkan.gfxstream.so";',
      'const std::string vk = R + "/vendor/lib64/hw/vulkan.gfxstream_real.so";'),
     ('copy_mode(o.lib_dir + "/libvine_vk_gfxstream.so", hw + "/vulkan.gfxstream.so", 0644, error) ||\n',
      'copy_mode(o.lib_dir + "/libvine_vk_gfxstream.so", hw + "/vulkan.gfxstream_real.so", 0644, error) ||\n'
      '                  // nb_vk_guest: see scripts/patch_helper_vk.py\n'
      '                  !copy_mode(o.lib_dir + "/libnb_vk_guest.so", hw + "/vulkan.gfxstream.so", 0644, error) ||\n'))
