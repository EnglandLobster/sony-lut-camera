#pragma once
// One descriptor check shared by the pre-scale validation and the LUT
// mapping, so the buffer the LUT writes is the buffer that was validated.
#include <cstdint>
#include <stdio.h>
#include <stdexcept>
#include <string>
#include "uyvy_layout.hpp"

namespace sl {
struct ImageDescriptor {
    uint32_t handle;      // OptimizedImage.mNativeMemory (identity)
    unsigned address;     // physical start (never logged in clear)
    unsigned span;        // mapped span
    unsigned reported;    // Sony "memory-size"
    unsigned canvasWidth, canvasHeight, width, height, x, y, offset;

    /** Validates bounds against the stricter of span and memory-size and
     * the expected output size; returns the layout the LUT may write. */
    UyvyLayout layout(unsigned expectedWidth, unsigned expectedHeight) const {
        if (!handle || !address || !span || !reported)
            throw std::runtime_error("image descriptor incomplete");
        UyvyLayout result(canvasWidth, canvasHeight, width, height, x, y, offset, reported < span ? reported : span);
        if (result.width != expectedWidth || result.height != expectedHeight)
            throw std::runtime_error("UYVY target differs from the expected image size");
        return result;
    }

    /** Filter outputs: Sony's own size must lie inside the physical span. */
    void reportedWithinSpan() const {
        if (reported > span) throw std::runtime_error("reported UYVY memory exceeds physical span");
    }

    /** FNV-1a over every field: equal only for the same buffer, layout and
     * placement. Published as hex so logs never carry a physical address. */
    uint64_t fingerprint() const {
        const uint32_t fields[] = {handle, address, span, reported, canvasWidth, canvasHeight,
                                   width, height, x, y, offset};
        uint64_t h = 1469598103934665603ULL;
        for (uint32_t v : fields)
            for (int i = 0; i < 4; ++i) { h ^= (v >> (8 * i)) & 0xffu; h *= 1099511628211ULL; }
        return h;
    }

    std::string token() const {
        char text[24];
        snprintf(text, sizeof text, "%016llx", static_cast<unsigned long long>(fingerprint()));
        return text;
    }

    /** Before mapping: the image still has the descriptor recorded when it
     * was validated. An empty expectation means no earlier record (L tier
     * without pre-scale validation is still checked by layout()). */
    void expect(const std::string& expected) const {
        if (!expected.empty() && expected != token())
            throw std::runtime_error("image descriptor changed since validation");
    }

    /** Diagnostics without the physical address. */
    std::string summary() const {
        char text[160];
        snprintf(text, sizeof text, "desc=%s canvas=%ux%u target=%ux%u+%u+%u offset=%u mem=%u span=%u",
                      token().c_str(), canvasWidth, canvasHeight, width, height, x, y, offset, reported, span);
        return text;
    }
};
}
