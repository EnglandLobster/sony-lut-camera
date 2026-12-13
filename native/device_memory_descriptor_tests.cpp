#include "device_memory_descriptor.hpp"
#include <cassert>
#include <cstdio>
#include <cstring>

static sl::ImageDescriptor scaled() {
    // RX1R II S tier: 3984x2656 scale output, 88 MiB slot.
    sl::ImageDescriptor d = {0x4a3b2c10u, 0x81234000u, 88080384u, 88080384u, 3984, 2656, 3984, 2656, 0, 0, 0};
    return d;
}

static bool throws(const sl::ImageDescriptor& d, unsigned w, unsigned h) {
    try { d.layout(w, h); return false; } catch (const std::runtime_error&) { return true; }
}

int main() {
    sl::ImageDescriptor d = scaled();
    sl::UyvyLayout layout = d.layout(3984, 2656);
    assert(layout.width == 3984 && layout.height == 2656 && layout.stride == 3984 * 2 && layout.first == 0);
    const std::string token = d.token();
    assert(token.size() == 16);
    d.expect(token);
    d.expect("");

    // Identity, placement and layout changes each change the descriptor.
    const uint32_t sony = 0x81234000u;
    for (int field = 0; field < 11; ++field) {
        sl::ImageDescriptor m = scaled();
        unsigned* fields[] = {nullptr, &m.address, &m.span, &m.reported, &m.canvasWidth, &m.canvasHeight,
                              &m.width, &m.height, &m.x, &m.y, &m.offset};
        if (field == 0) m.handle ^= 4; else *fields[field] += 2;
        assert(m.token() != token);
        try { m.expect(token); assert(false); } catch (const std::runtime_error&) {}
    }

    // Bounds use the stricter memory-size, never only the mapped span.
    sl::ImageDescriptor big = scaled(); big.reported = big.span + 1;
    try { big.reportedWithinSpan(); assert(false); } catch (const std::runtime_error&) {}
    scaled().reportedWithinSpan();
    sl::ImageDescriptor tight = scaled(); tight.reported = 0xffffffffu; tight.span = 3984u * 2656u * 2u - 4u;
    assert(throws(tight, 3984, 2656));        // the span bounds when memory-size is larger
    sl::ImageDescriptor small = scaled(); small.reported = 3984u * 2656u * 2u - 4u;
    assert(throws(small, 3984, 2656));
    sl::ImageDescriptor wide = scaled(); wide.span = 120u * 1024u * 1024u; // modern span larger than memory-size
    assert(!throws(wide, 3984, 2656));
    assert(throws(scaled(), 7952, 5304));      // expected developed size, got scaled buffer
    sl::ImageDescriptor empty = scaled(); empty.handle = 0;
    assert(throws(empty, 3984, 2656));
    sl::ImageDescriptor cropped = {0x10u, sony, 48234496u, 48234496u, 4016, 2656, 3984, 2240, 16, 208, 0};
    assert(cropped.layout(3984, 2240).first == size_t(208) * 4016 * 2 + 16 * 2);

    // Published text never contains the physical address in any base.
    const std::string text = d.summary();
    char hex[16], dec[16], sdec[16];
    snprintf(hex, sizeof hex, "%x", sony);
    snprintf(dec, sizeof dec, "%u", sony);
    snprintf(sdec, sizeof sdec, "%d", int(sony));
    assert(text.find(hex) == std::string::npos && text.find(dec) == std::string::npos
           && text.find(sdec) == std::string::npos);
    assert(text.find("desc=" + token) == 0);
    std::puts("PASS image descriptor: identity/layout/placement fingerprint, stricter bounds, no address in logs");
}
