// NestBox: a layer in front of the machine's Vulkan driver (vulkan.gfxstream.so, Mesa) that saves
// round trips to the GPU server. The machine loads it as the driver; it loads the real one next to it.
//
// Every create, reset and status call of the driver waits for an answer from another process.
// SurfaceFlinger made about 25 per picture through ANGLE and spent a third of its time waiting:
//  - image views of the same image, made and destroyed for each picture: kept and handed out again
//  - semaphores that only carry an imported sync file: the driver waits for the file itself and never
//    shows them to the server, so one can be imported into again
//  - fences: a reset one gets a clean fence from a pool, the used ones are reset many at a time;
//    the state of a fence that was reset or has signalled is known here, and ANGLE, which asks
//    about every submission it has not seen finished whenever it submits, gets one real answer per ms
//
// Fences and semaphores the app sees are this layer's, marked by the lowest bit of the handle
// (the driver's are pointers). Anything not handled here goes to the driver as it is.
// setprop debug.nestbox.vk 0 turns the layer off for programs started afterwards.
#include <dlfcn.h>
#include <stdint.h>
#include <string.h>
#include <sys/system_properties.h>
#include <time.h>

#include <mutex>
#include <unordered_map>
#include <vector>

#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>

namespace {

constexpr const char* kReal = "/vendor/lib64/hw/vulkan.gfxstream_real.so";
constexpr uint64_t kAskAgainNs = 1000000;  // a queue's fences are asked about once in this time, "not ready" until then
constexpr size_t kResetBatch = 8, kMaxPool = 64, kMaxViews = 256, kViewsPerImage = 8;

// hardware/hardware.h and hardware/hwvulkan.h, which the NDK does not have
struct hw_device_t;
struct hw_module_t;
struct hw_module_methods_t { int (*open)(const hw_module_t*, const char*, hw_device_t**); };
struct hw_module_t {
    uint32_t tag; uint16_t module_api_version, hal_api_version;
    const char *id, *name, *author; hw_module_methods_t* methods; void* dso; uint64_t reserved[32 - 7];
};
struct hw_device_t {
    uint32_t tag, version; hw_module_t* module; uint64_t reserved[12]; int (*close)(hw_device_t*);
};
struct hwvulkan_device_t {
    hw_device_t common;
    PFN_vkEnumerateInstanceExtensionProperties EnumerateInstanceExtensionProperties;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
};

struct Fence {
    VkFence real;
    int kind;        // 1: with sync file export
    bool foreign;    // the driver keeps its state: imported into, or used outside a queue
    bool submitted, signalled;
    VkQueue queue;
    uint64_t seq;    // its place among the queue's submissions
};
struct Semaphore {
    VkDevice device;
    VkSemaphore real;  // none until its first use, which tells the kind
    bool imported;     // only ever imported sync files into
};
struct View { VkImageView handle; VkImageViewCreateInfo info; VkImageUsageFlags usage; bool idle; };
struct Queue { uint64_t seq, done, asked_ns; };
struct Device {
    std::vector<VkFence> clean[2], used[2];
    std::vector<VkSemaphore> importable;
    std::unordered_map<VkImage, std::vector<View>> views;
    std::unordered_map<VkImageView, VkImage> view_image;
    size_t idle_views = 0;
};

std::mutex g_lock;  // never held while the driver is called
std::unordered_map<VkDevice, Device> g_devices;
std::unordered_map<VkQueue, Queue> g_queues;
PFN_vkGetInstanceProcAddr g_gipa;
PFN_vkGetDeviceProcAddr g_gdpa;
PFN_vkCreateDevice g_create_device;

typedef VkResult(VKAPI_PTR* PFN_vkAcquireImageANDROID)(VkDevice, VkImage, int, VkSemaphore, VkFence);
typedef VkResult(VKAPI_PTR* PFN_vkQueueSignalReleaseImageANDROID)(VkQueue, uint32_t, const VkSemaphore*, VkImage, int*);

// The driver has one entry point per function, whatever the device
#define FUNCTIONS(X) \
    X(CreateFence) X(DestroyFence) X(ResetFences) X(GetFenceStatus) X(WaitForFences) \
    X(ImportFenceFdKHR) X(GetFenceFdKHR) X(CreateSemaphore) X(DestroySemaphore) \
    X(ImportSemaphoreFdKHR) X(GetSemaphoreFdKHR) X(QueueSubmit) X(QueueSubmit2) X(QueueSubmit2KHR) \
    X(QueueBindSparse) X(QueueWaitIdle) X(DeviceWaitIdle) X(CreateImageView) X(DestroyImageView) \
    X(DestroyImage) X(DestroyDevice) X(AcquireImageANDROID) X(QueueSignalReleaseImageANDROID) \
    X(SetDebugUtilsObjectNameEXT) X(SetDebugUtilsObjectTagEXT) X(DebugMarkerSetObjectNameEXT) \
    X(DebugMarkerSetObjectTagEXT) X(SetPrivateData) X(SetPrivateDataEXT) X(GetPrivateData) X(GetPrivateDataEXT)
#define DRIVER(name) PFN_vk##name d_##name;
FUNCTIONS(DRIVER)

typedef std::lock_guard<std::mutex> Lock;

uint64_t now() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000000ull + t.tv_nsec; }

template <class T, class H> T* mine(H h) {
    const uintptr_t v = (uintptr_t)h;
    return v & 1 ? (T*)(v & ~(uintptr_t)1) : nullptr;
}
template <class H, class T> H handle(T* p) { return (H)((uintptr_t)p | 1); }

// ---- semaphores

VkResult new_semaphore(VkDevice d, VkSemaphore* out) {
    const VkSemaphoreCreateInfo ci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, nullptr, 0};
    return d_CreateSemaphore(d, &ci, nullptr, out);
}

void recycle(Semaphore* s) {  // an imported one: the server never saw it used
    VkSemaphore extra = s->real;
    {
        Lock l(g_lock);
        auto& pool = g_devices[s->device].importable;
        if (pool.size() < kMaxPool) { pool.push_back(extra); extra = VK_NULL_HANDLE; }
    }
    if (extra) d_DestroySemaphore(s->device, extra, nullptr);
    s->real = VK_NULL_HANDLE;
    s->imported = false;
}

// The driver's semaphore, for a wait or (signal) for something that signals it on the server
VkSemaphore real(VkSemaphore h, bool signal) {
    Semaphore* s = mine<Semaphore>(h);
    if (!s) return h;
    if (signal && s->imported) recycle(s);
    if (!s->real) new_semaphore(s->device, &s->real);
    return s->real;
}

VKAPI_ATTR VkResult VKAPI_CALL CreateSemaphore(VkDevice d, const VkSemaphoreCreateInfo* ci,
                                               const VkAllocationCallbacks* a, VkSemaphore* out) {
    if (ci->pNext || ci->flags) return d_CreateSemaphore(d, ci, a, out);
    *out = handle<VkSemaphore>(new Semaphore{d, VK_NULL_HANDLE, false});
    return VK_SUCCESS;
}

VKAPI_ATTR void VKAPI_CALL DestroySemaphore(VkDevice d, VkSemaphore h, const VkAllocationCallbacks* a) {
    Semaphore* s = mine<Semaphore>(h);
    if (!s) return d_DestroySemaphore(d, h, a);
    if (s->imported) recycle(s);
    if (s->real) d_DestroySemaphore(d, s->real, nullptr);
    delete s;
}

VKAPI_ATTR VkResult VKAPI_CALL ImportSemaphoreFdKHR(VkDevice d, const VkImportSemaphoreFdInfoKHR* info) {
    VkImportSemaphoreFdInfoKHR i = *info;
    Semaphore* s = mine<Semaphore>(info->semaphore);
    if (s && !s->real && info->handleType == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT) {
        {
            Lock l(g_lock);
            auto& pool = g_devices[d].importable;
            if (!pool.empty()) { s->real = pool.back(); pool.pop_back(); }
        }
        if (!s->real) {
            const VkResult r = new_semaphore(d, &s->real);
            if (r != VK_SUCCESS) return r;
        }
        s->imported = true;
    }
    i.semaphore = real(info->semaphore, false);
    return d_ImportSemaphoreFdKHR(d, &i);
}

VKAPI_ATTR VkResult VKAPI_CALL GetSemaphoreFdKHR(VkDevice d, const VkSemaphoreGetFdInfoKHR* info, int* fd) {
    VkSemaphoreGetFdInfoKHR i = *info;
    i.semaphore = real(info->semaphore, false);
    return d_GetSemaphoreFdKHR(d, &i, fd);
}

// ---- fences

VkResult new_fence(VkDevice d, int kind, VkFenceCreateFlags flags, VkFence* out) {
    const VkExportFenceCreateInfo e{VK_STRUCTURE_TYPE_EXPORT_FENCE_CREATE_INFO, nullptr,
                                    VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT};
    const VkFenceCreateInfo ci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, kind ? &e : nullptr, flags};
    return d_CreateFence(d, &ci, nullptr, out);
}

// A fence that is not signalled: a clean one, or the used ones reset together, or a new one
VkResult clean_fence(VkDevice d, int kind, VkFence* out) {
    std::vector<VkFence> batch;
    {
        Lock l(g_lock);
        Device& dev = g_devices[d];
        if (!dev.clean[kind].empty()) {
            *out = dev.clean[kind].back();
            dev.clean[kind].pop_back();
            return VK_SUCCESS;
        }
        if (dev.used[kind].size() >= kResetBatch) batch.swap(dev.used[kind]);
    }
    if (batch.empty()) return new_fence(d, kind, 0, out);
    const VkResult r = d_ResetFences(d, batch.size(), batch.data());
    Lock l(g_lock);
    Device& dev = g_devices[d];
    if (r != VK_SUCCESS) {
        dev.used[kind].insert(dev.used[kind].end(), batch.begin(), batch.end());
        return r;
    }
    *out = batch.back();
    batch.pop_back();
    dev.clean[kind].insert(dev.clean[kind].end(), batch.begin(), batch.end());
    return VK_SUCCESS;
}

VkFence real(VkFence h) { Fence* f = mine<Fence>(h); return f ? f->real : h; }

// With g_lock held. A fence signals only after everything submitted to its queue before it
bool signalled(Fence* f) {
    if (!f->signalled && f->submitted && f->seq <= g_queues[f->queue].done) f->signalled = true;
    return f->signalled;
}
void set_signalled(Fence* f) {
    f->signalled = true;
    if (!f->submitted) return;
    Queue& q = g_queues[f->queue];
    if (f->seq > q.done) q.done = f->seq;
}

VKAPI_ATTR VkResult VKAPI_CALL CreateFence(VkDevice d, const VkFenceCreateInfo* ci,
                                           const VkAllocationCallbacks* a, VkFence* out) {
    const auto* e = (const VkExportFenceCreateInfo*)ci->pNext;
    const bool exports = e && e->sType == VK_STRUCTURE_TYPE_EXPORT_FENCE_CREATE_INFO && !e->pNext &&
                         e->handleTypes == VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT;
    if (e && !exports) return d_CreateFence(d, ci, a, out);
    const bool on = ci->flags & VK_FENCE_CREATE_SIGNALED_BIT;
    Fence* f = new Fence{};
    f->kind = exports;
    f->signalled = on;
    const VkResult r = on ? new_fence(d, exports, ci->flags, &f->real) : clean_fence(d, exports, &f->real);
    if (r != VK_SUCCESS) { delete f; return r; }
    *out = handle<VkFence>(f);
    return VK_SUCCESS;
}

VKAPI_ATTR void VKAPI_CALL DestroyFence(VkDevice d, VkFence h, const VkAllocationCallbacks* a) {
    Fence* f = mine<Fence>(h);
    if (!f) return d_DestroyFence(d, h, a);
    bool keep = false;
    if (!f->foreign) {
        Lock l(g_lock);
        Device& dev = g_devices[d];
        auto& pool = f->submitted || f->signalled ? dev.used[f->kind] : dev.clean[f->kind];
        if (pool.size() < kMaxPool) { pool.push_back(f->real); keep = true; }
    }
    if (!keep) d_DestroyFence(d, f->real, nullptr);
    delete f;
}

VKAPI_ATTR VkResult VKAPI_CALL ResetFences(VkDevice d, uint32_t n, const VkFence* fences) {
    for (uint32_t i = 0; i < n; i++) {
        Fence* f = mine<Fence>(fences[i]);
        if (!f || f->foreign) {
            const VkFence h = real(fences[i]);
            const VkResult r = d_ResetFences(d, 1, &h);
            if (r != VK_SUCCESS) return r;
            continue;
        }
        if (!f->submitted && !f->signalled) continue;
        VkFence fresh = VK_NULL_HANDLE;
        const VkResult r = clean_fence(d, f->kind, &fresh);
        if (r != VK_SUCCESS) return r;
        Lock l(g_lock);
        g_devices[d].used[f->kind].push_back(f->real);
        f->real = fresh;
        f->submitted = f->signalled = false;
    }
    return VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL GetFenceStatus(VkDevice d, VkFence h) {
    Fence* f = mine<Fence>(h);
    if (!f || f->foreign) return d_GetFenceStatus(d, real(h));
    {
        Lock l(g_lock);
        if (signalled(f)) return VK_SUCCESS;
        if (!f->submitted) return VK_NOT_READY;
        Queue& q = g_queues[f->queue];
        const uint64_t t = now();
        if (q.asked_ns && t - q.asked_ns < kAskAgainNs) return VK_NOT_READY;
        q.asked_ns = t;
    }
    const VkResult r = d_GetFenceStatus(d, f->real);
    Lock l(g_lock);
    if (r == VK_SUCCESS) set_signalled(f);
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL WaitForFences(VkDevice d, uint32_t n, const VkFence* fences, VkBool32 all,
                                             uint64_t timeout) {
    std::vector<VkFence> left;
    {
        Lock l(g_lock);
        for (uint32_t i = 0; i < n; i++) {
            Fence* f = mine<Fence>(fences[i]);
            if (f && !f->foreign && signalled(f)) {
                if (!all) return VK_SUCCESS;
                continue;
            }
            left.push_back(real(fences[i]));
        }
    }
    if (left.empty()) return VK_SUCCESS;
    const VkResult r = d_WaitForFences(d, left.size(), left.data(), all, timeout);
    if (r != VK_SUCCESS || !(all || n == 1)) return r;
    Lock l(g_lock);
    for (uint32_t i = 0; i < n; i++) {
        Fence* f = mine<Fence>(fences[i]);
        if (f && !f->foreign) set_signalled(f);
    }
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL ImportFenceFdKHR(VkDevice d, const VkImportFenceFdInfoKHR* info) {
    VkImportFenceFdInfoKHR i = *info;
    i.fence = real(info->fence);
    if (Fence* f = mine<Fence>(info->fence)) f->foreign = true;
    return d_ImportFenceFdKHR(d, &i);
}

VKAPI_ATTR VkResult VKAPI_CALL GetFenceFdKHR(VkDevice d, const VkFenceGetFdInfoKHR* info, int* fd) {
    VkFenceGetFdInfoKHR i = *info;
    i.fence = real(info->fence);
    return d_GetFenceFdKHR(d, &i, fd);
}

// ---- queues

struct Submission {  // the fence's part of a submission
    Fence* f = nullptr;
    VkFence handle;
    Submission(VkQueue queue, VkFence h) : handle(real(h)) {
        Fence* m = mine<Fence>(h);
        if (!m || m->foreign) return;
        Lock l(g_lock);
        f = m;
        f->queue = queue;
        f->seq = ++g_queues[queue].seq;
        f->submitted = true;
        f->signalled = false;
    }
    VkResult done(VkResult r) {
        if (r != VK_SUCCESS && f) { Lock l(g_lock); f->submitted = false; }
        return r;
    }
};

struct Handles {  // copies of a submission's semaphores
    std::vector<std::vector<VkSemaphore>> plain;
    std::vector<std::vector<VkSemaphoreSubmitInfo>> infos;
    const VkSemaphore* map(const VkSemaphore* s, uint32_t n, bool signal) {
        if (!n) return s;
        std::vector<VkSemaphore> v(n);
        for (uint32_t i = 0; i < n; i++) v[i] = real(s[i], signal);
        plain.push_back(std::move(v));
        return plain.back().data();
    }
    const VkSemaphoreSubmitInfo* map(const VkSemaphoreSubmitInfo* s, uint32_t n, bool signal) {
        if (!n) return s;
        std::vector<VkSemaphoreSubmitInfo> v(s, s + n);
        for (auto& i : v) i.semaphore = real(i.semaphore, signal);
        infos.push_back(std::move(v));
        return infos.back().data();
    }
};

VKAPI_ATTR VkResult VKAPI_CALL QueueSubmit(VkQueue q, uint32_t n, const VkSubmitInfo* submits, VkFence fence) {
    Handles h;
    std::vector<VkSubmitInfo> v(submits, submits + n);
    for (auto& s : v) {
        s.pWaitSemaphores = h.map(s.pWaitSemaphores, s.waitSemaphoreCount, false);
        s.pSignalSemaphores = h.map(s.pSignalSemaphores, s.signalSemaphoreCount, true);
    }
    Submission s(q, fence);
    return s.done(d_QueueSubmit(q, n, v.data(), s.handle));
}

VkResult submit2(PFN_vkQueueSubmit2 driver, VkQueue q, uint32_t n, const VkSubmitInfo2* submits, VkFence fence) {
    Handles h;
    std::vector<VkSubmitInfo2> v(submits, submits + n);
    for (auto& s : v) {
        s.pWaitSemaphoreInfos = h.map(s.pWaitSemaphoreInfos, s.waitSemaphoreInfoCount, false);
        s.pSignalSemaphoreInfos = h.map(s.pSignalSemaphoreInfos, s.signalSemaphoreInfoCount, true);
    }
    Submission s(q, fence);
    return s.done(driver(q, n, v.data(), s.handle));
}
VKAPI_ATTR VkResult VKAPI_CALL QueueSubmit2(VkQueue q, uint32_t n, const VkSubmitInfo2* s, VkFence f) {
    return submit2(d_QueueSubmit2, q, n, s, f);
}
VKAPI_ATTR VkResult VKAPI_CALL QueueSubmit2KHR(VkQueue q, uint32_t n, const VkSubmitInfo2* s, VkFence f) {
    return submit2(d_QueueSubmit2KHR, q, n, s, f);
}

VKAPI_ATTR VkResult VKAPI_CALL QueueBindSparse(VkQueue q, uint32_t n, const VkBindSparseInfo* binds, VkFence fence) {
    Handles h;
    std::vector<VkBindSparseInfo> v(binds, binds + n);
    for (auto& s : v) {
        s.pWaitSemaphores = h.map(s.pWaitSemaphores, s.waitSemaphoreCount, false);
        s.pSignalSemaphores = h.map(s.pSignalSemaphores, s.signalSemaphoreCount, true);
    }
    // Its fence says nothing about earlier submissions: the driver keeps its state
    if (Fence* f = mine<Fence>(fence)) f->foreign = true;
    return d_QueueBindSparse(q, n, v.data(), real(fence));
}

VKAPI_ATTR VkResult VKAPI_CALL QueueWaitIdle(VkQueue q) {
    uint64_t seq;
    { Lock l(g_lock); seq = g_queues[q].seq; }
    const VkResult r = d_QueueWaitIdle(q);
    Lock l(g_lock);
    if (r == VK_SUCCESS && seq > g_queues[q].done) g_queues[q].done = seq;
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL DeviceWaitIdle(VkDevice d) {
    const VkResult r = d_DeviceWaitIdle(d);
    Lock l(g_lock);
    for (auto& q : g_queues) q.second.asked_ns = 0;
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL AcquireImageANDROID(VkDevice d, VkImage image, int fd, VkSemaphore s, VkFence fence) {
    if (Fence* f = mine<Fence>(fence)) f->foreign = true;
    return d_AcquireImageANDROID(d, image, fd, real(s, true), real(fence));
}

VKAPI_ATTR VkResult VKAPI_CALL QueueSignalReleaseImageANDROID(VkQueue q, uint32_t n, const VkSemaphore* waits,
                                                              VkImage image, int* fd) {
    Handles h;
    return d_QueueSignalReleaseImageANDROID(q, n, h.map(waits, n, false), image, fd);
}

// ---- image views

VKAPI_ATTR VkResult VKAPI_CALL CreateImageView(VkDevice d, const VkImageViewCreateInfo* ci,
                                               const VkAllocationCallbacks* a, VkImageView* out) {
    const auto* u = (const VkImageViewUsageCreateInfo*)ci->pNext;
    if (a || (u && (u->sType != VK_STRUCTURE_TYPE_IMAGE_VIEW_USAGE_CREATE_INFO || u->pNext)))
        return d_CreateImageView(d, ci, a, out);
    const VkImageUsageFlags usage = u ? u->usage : 0;
    {
        Lock l(g_lock);
        Device& dev = g_devices[d];
        auto it = dev.views.find(ci->image);
        if (it != dev.views.end()) for (View& v : it->second) {
            if (!v.idle || v.usage != usage || v.info.flags != ci->flags || v.info.viewType != ci->viewType ||
                v.info.format != ci->format || memcmp(&v.info.components, &ci->components, sizeof ci->components) ||
                memcmp(&v.info.subresourceRange, &ci->subresourceRange, sizeof ci->subresourceRange)) continue;
            v.idle = false;
            dev.idle_views--;
            *out = v.handle;
            return VK_SUCCESS;
        }
    }
    const VkResult r = d_CreateImageView(d, ci, a, out);
    if (r != VK_SUCCESS) return r;
    Lock l(g_lock);
    Device& dev = g_devices[d];
    dev.views[ci->image].push_back(View{*out, *ci, usage, false});
    dev.view_image[*out] = ci->image;
    return r;
}

VKAPI_ATTR void VKAPI_CALL DestroyImageView(VkDevice d, VkImageView h, const VkAllocationCallbacks* a) {
    if (h) {
        Lock l(g_lock);
        Device& dev = g_devices[d];
        auto it = dev.view_image.find(h);
        if (it != dev.view_image.end()) {
            auto& list = dev.views[it->second];
            size_t idle = 0, at = 0;
            for (size_t i = 0; i < list.size(); i++) { idle += list[i].idle; if (list[i].handle == h) at = i; }
            if (idle < kViewsPerImage && dev.idle_views < kMaxViews) {
                list[at].idle = true;
                dev.idle_views++;
                return;
            }
            list.erase(list.begin() + at);
            dev.view_image.erase(it);
        }
    }
    d_DestroyImageView(d, h, a);
}

// Views an app still has to destroy are the driver's from here on
void forget_views(VkDevice d, VkImage image) {
    std::vector<VkImageView> idle;
    {
        Lock l(g_lock);
        Device& dev = g_devices[d];
        auto it = dev.views.find(image);
        if (it == dev.views.end()) return;
        for (const View& v : it->second) {
            dev.view_image.erase(v.handle);
            if (v.idle) idle.push_back(v.handle);
        }
        dev.idle_views -= idle.size();
        dev.views.erase(it);
    }
    for (VkImageView v : idle) d_DestroyImageView(d, v, nullptr);
}

VKAPI_ATTR void VKAPI_CALL DestroyImage(VkDevice d, VkImage image, const VkAllocationCallbacks* a) {
    if (image) forget_views(d, image);
    d_DestroyImage(d, image, a);
}

// ---- names and tags an app gives its objects

uint64_t named(VkObjectType type, uint64_t h) {
    if (type == VK_OBJECT_TYPE_SEMAPHORE) return (uint64_t)real((VkSemaphore)h, false);
    if (type == VK_OBJECT_TYPE_FENCE) return (uint64_t)real((VkFence)h);
    return h;
}
VKAPI_ATTR VkResult VKAPI_CALL SetDebugUtilsObjectNameEXT(VkDevice d, const VkDebugUtilsObjectNameInfoEXT* info) {
    if (info->objectHandle & 1) return VK_SUCCESS;
    return d_SetDebugUtilsObjectNameEXT(d, info);
}
VKAPI_ATTR VkResult VKAPI_CALL SetDebugUtilsObjectTagEXT(VkDevice d, const VkDebugUtilsObjectTagInfoEXT* info) {
    if (info->objectHandle & 1) return VK_SUCCESS;
    return d_SetDebugUtilsObjectTagEXT(d, info);
}
VKAPI_ATTR VkResult VKAPI_CALL DebugMarkerSetObjectNameEXT(VkDevice d, const VkDebugMarkerObjectNameInfoEXT* info) {
    if (info->object & 1) return VK_SUCCESS;
    return d_DebugMarkerSetObjectNameEXT(d, info);
}
VKAPI_ATTR VkResult VKAPI_CALL DebugMarkerSetObjectTagEXT(VkDevice d, const VkDebugMarkerObjectTagInfoEXT* info) {
    if (info->object & 1) return VK_SUCCESS;
    return d_DebugMarkerSetObjectTagEXT(d, info);
}
uint64_t owner(VkObjectType type, uint64_t h) {  // keeps the driver's object for good
    if (type == VK_OBJECT_TYPE_FENCE) if (Fence* f = mine<Fence>(h)) f->foreign = true;
    if (type == VK_OBJECT_TYPE_SEMAPHORE && (h & 1)) return (uint64_t)real((VkSemaphore)h, true);
    return named(type, h);
}
VKAPI_ATTR VkResult VKAPI_CALL SetPrivateData(VkDevice d, VkObjectType t, uint64_t h, VkPrivateDataSlot s, uint64_t v) {
    return d_SetPrivateData(d, t, owner(t, h), s, v);
}
VKAPI_ATTR VkResult VKAPI_CALL SetPrivateDataEXT(VkDevice d, VkObjectType t, uint64_t h, VkPrivateDataSlot s, uint64_t v) {
    return d_SetPrivateDataEXT(d, t, owner(t, h), s, v);
}
VKAPI_ATTR void VKAPI_CALL GetPrivateData(VkDevice d, VkObjectType t, uint64_t h, VkPrivateDataSlot s, uint64_t* v) {
    d_GetPrivateData(d, t, named(t, h), s, v);
}
VKAPI_ATTR void VKAPI_CALL GetPrivateDataEXT(VkDevice d, VkObjectType t, uint64_t h, VkPrivateDataSlot s, uint64_t* v) {
    d_GetPrivateDataEXT(d, t, named(t, h), s, v);
}

// ---- the device and the way in

VKAPI_ATTR void VKAPI_CALL DestroyDevice(VkDevice d, const VkAllocationCallbacks* a) {
    if (d) {
        Device dev;
        {
            Lock l(g_lock);
            auto it = g_devices.find(d);
            if (it != g_devices.end()) { dev = std::move(it->second); g_devices.erase(it); }
        }
        for (auto& i : dev.views) for (const View& v : i.second) if (v.idle) d_DestroyImageView(d, v.handle, nullptr);
        for (VkSemaphore s : dev.importable) d_DestroySemaphore(d, s, nullptr);
        for (int k = 0; k < 2; k++) {
            for (VkFence f : dev.clean[k]) d_DestroyFence(d, f, nullptr);
            for (VkFence f : dev.used[k]) d_DestroyFence(d, f, nullptr);
        }
    }
    d_DestroyDevice(d, a);
}

struct Hook { const char* name; PFN_vkVoidFunction layer; PFN_vkVoidFunction* driver; };
#define HOOK(name) {"vk" #name, (PFN_vkVoidFunction)name, (PFN_vkVoidFunction*)&d_##name},
const Hook g_hooks[] = {FUNCTIONS(HOOK)};

PFN_vkVoidFunction layer(const char* name, PFN_vkVoidFunction driver) {
    if (driver) for (const Hook& h : g_hooks) if (!strcmp(h.name, name)) return h.layer;
    return driver;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL GetDeviceProcAddr(VkDevice d, const char* name) {
    if (!strcmp(name, "vkGetDeviceProcAddr")) return (PFN_vkVoidFunction)GetDeviceProcAddr;
    return layer(name, g_gdpa(d, name));
}

VKAPI_ATTR VkResult VKAPI_CALL CreateDevice(VkPhysicalDevice p, const VkDeviceCreateInfo* ci,
                                            const VkAllocationCallbacks* a, VkDevice* out) {
    const VkResult r = g_create_device(p, ci, a, out);
    if (r != VK_SUCCESS) return r;
    Lock l(g_lock);
    g_devices[*out];
    // A device names only the functions of what was enabled on it
    for (const Hook& h : g_hooks) if (PFN_vkVoidFunction f = g_gdpa(*out, h.name)) *h.driver = f;
    return r;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL GetInstanceProcAddr(VkInstance i, const char* name) {
    PFN_vkVoidFunction f = g_gipa(i, name);
    if (!f) return f;
    if (!strcmp(name, "vkGetInstanceProcAddr")) return (PFN_vkVoidFunction)GetInstanceProcAddr;
    if (!strcmp(name, "vkGetDeviceProcAddr")) { g_gdpa = (PFN_vkGetDeviceProcAddr)f; return (PFN_vkVoidFunction)GetDeviceProcAddr; }
    if (!strcmp(name, "vkCreateDevice")) {
        g_create_device = (PFN_vkCreateDevice)f;
        if (!g_gdpa) g_gdpa = (PFN_vkGetDeviceProcAddr)g_gipa(i, "vkGetDeviceProcAddr");
        return (PFN_vkVoidFunction)CreateDevice;
    }
    return layer(name, f);
}

int open_driver(const hw_module_t*, const char* id, hw_device_t** out) {
    void* so = dlopen(kReal, RTLD_NOW | RTLD_LOCAL);
    auto* m = so ? (hw_module_t*)dlsym(so, "HMI") : nullptr;
    if (!m) return -2;  // ENOENT
    const int r = m->methods->open(m, id, out);
    char off[PROP_VALUE_MAX] = "";
    __system_property_get("debug.nestbox.vk", off);
    if (r || !strcmp(off, "0")) return r;
    static hwvulkan_device_t device;
    device = *(hwvulkan_device_t*)*out;
    g_gipa = device.GetInstanceProcAddr;
    device.GetInstanceProcAddr = GetInstanceProcAddr;
    *out = &device.common;
    return 0;
}

hw_module_methods_t g_methods = {open_driver};

}  // namespace

extern "C" __attribute__((visibility("default"))) hw_module_t HMI = {
    0x48574d54 /* HWMT */, 1 /* HWVULKAN_MODULE_API_VERSION_0_1 */, 0x100, "vulkan",
    "NestBox Vulkan", "NestBox", &g_methods, nullptr, {}};
