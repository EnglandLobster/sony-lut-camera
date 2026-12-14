#pragma once
// Mapping a Sony image for the LUT or the review copy. The span mapped is
// the validated descriptor's, and a second read of the image's handle,
// physical start and span right before mapping must equal that snapshot:
// a buffer of the same size at another address is refused before any
// mapping, so nothing is read or written.
#include <cstdint>
#include <stdexcept>
#include "device_memory_descriptor.hpp"

namespace sl {
/** [a, a+aSpan) and [b, b+bSpan) share at least one byte (no 32-bit wrap). */
inline bool spansOverlap(unsigned a, unsigned aSpan, unsigned b, unsigned bSpan) {
    return aSpan && bSpan && uint64_t(a) < uint64_t(b) + bSpan && uint64_t(b) < uint64_t(a) + aSpan;
}

/** The second read must name the same handle, physical start and span. */
inline void confirmSnapshot(const ImageDescriptor& validated, uint32_t handle, unsigned address, unsigned span) {
    if (!validated.handle || !validated.address || !validated.span)
        throw std::runtime_error("image descriptor incomplete");
    if (handle != validated.handle) throw std::runtime_error("image handle changed since validation");
    if (address != validated.address) throw std::runtime_error("image physical address changed since validation");
    if (span != validated.span) throw std::runtime_error("image span changed since validation");
}

// CameraSeqUtil::mapSharedMemory / unmapSharedMemory. Sony maps from the
// page start: data = base + address % page, mapped = span + address % page
// (all 20 firmwares, scripts/emulate_sony_mapping.py).
typedef int (*MapShared)(void*, unsigned, unsigned, void**, void**, unsigned*, int*);
typedef int (*UnmapShared)(void*, void*, unsigned, int);

class SharedMapping {
    void* util_;
    UnmapShared unmap_;
    void* base_;
    unsigned mapped_;
    int fd_;
    SharedMapping(const SharedMapping&);
    SharedMapping& operator=(const SharedMapping&);
    void release() {
        if (base_) {
            void* base = base_;
            base_ = nullptr;
            unmap_(util_, base, mapped_, fd_);
        }
    }
public:
    void* data;
    unsigned size;

    /** Maps validated.span bytes at validated.address, nothing else. */
    SharedMapping(void* util, MapShared map, UnmapShared unmap, const ImageDescriptor& validated)
        : util_(util), unmap_(unmap), base_(nullptr), mapped_(0), fd_(-1), data(nullptr), size(0) {
        if (!util || !map || !unmap) throw std::runtime_error("Sony image mapping service unavailable");
        if (!validated.address || !validated.span) throw std::runtime_error("image descriptor incomplete");
        void* mappedData = nullptr;
        void* base = nullptr;
        unsigned mapped = 0;
        int fd = -1;
        if (!map(util, validated.address, validated.span, &mappedData, &base, &mapped, &fd))
            throw std::runtime_error("Sony image mapping failed");
        base_ = base;
        mapped_ = mapped;
        fd_ = fd;
        const uintptr_t at = reinterpret_cast<uintptr_t>(mappedData), start = reinterpret_cast<uintptr_t>(base);
        // The writable window [data, data + span) must lie inside the mapping.
        if (!mappedData || !base || at < start || at - start > mapped || mapped - (at - start) < validated.span) {
            release();
            throw std::runtime_error("Sony image mapping returned an invalid span");
        }
        data = mappedData;
        size = validated.span;
    }

    ~SharedMapping() { release(); }
};
}
