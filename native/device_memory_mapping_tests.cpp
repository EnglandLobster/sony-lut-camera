// Host checks for the image mapping guard (run under ASan/UBSan): the
// second read must match the validated handle, physical start and span;
// only that span is mapped; every mapping is unmapped exactly once.
#include "device_memory_mapping.hpp"
#include <cassert>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {
const unsigned PAGE = 4096;

struct FakeSony {
    std::vector<uint8_t> memory;   // backs the mapping, sized exactly as Sony maps it
    int maps = 0, unmaps = 0;
    unsigned mapAddress = 0, mapSpan = 0;
    void* unmapBase = nullptr;
    unsigned unmapLength = 0;
    int unmapFd = 0;
    enum Mode { OK, FAIL, SHORT, NO_DATA, NO_BASE, DATA_BEFORE_BASE, DATA_PAST_END } mode = OK;
};
FakeSony* sony = nullptr;

int fakeMap(void* util, unsigned address, unsigned span, void** data, void** base, unsigned* mapped, int* fd) {
    assert(util == sony);
    ++sony->maps;
    sony->mapAddress = address;
    sony->mapSpan = span;
    if (sony->mode == FakeSony::FAIL) return 0;
    const unsigned offset = address % PAGE;
    sony->memory.assign(size_t(span) + offset, 0xa5);
    uint8_t* start = sony->memory.data();
    *base = sony->mode == FakeSony::NO_BASE ? nullptr : start;
    *data = sony->mode == FakeSony::NO_DATA ? nullptr
        : sony->mode == FakeSony::DATA_BEFORE_BASE ? static_cast<void*>(start + 1)
        : static_cast<void*>(start + offset);
    if (sony->mode == FakeSony::DATA_BEFORE_BASE) *base = start + 2;
    *mapped = span + offset - (sony->mode == FakeSony::SHORT ? 1u : 0u);
    if (sony->mode == FakeSony::DATA_PAST_END) { *data = start + span + offset; }
    *fd = 7;
    return 1;
}

int fakeUnmap(void* util, void* base, unsigned length, int fd) {
    assert(util == sony);
    ++sony->unmaps;
    sony->unmapBase = base;
    sony->unmapLength = length;
    sony->unmapFd = fd;
    return 1;
}

sl::ImageDescriptor scaled(unsigned address) {
    // A6000 S: 3008x2000 Scale output in a 48 MiB slot.
    sl::ImageDescriptor d = {0x4a3b2c10u, address, 50331648u, 50331648u, 3008, 2000, 3008, 2000, 0, 0, 0};
    return d;
}

bool refused(const sl::ImageDescriptor& validated, uint32_t handle, unsigned address, unsigned span, const char* why) {
    try {
        sl::confirmSnapshot(validated, handle, address, span);
        return false;
    } catch (const std::runtime_error& error) {
        return std::string(error.what()).find(why) != std::string::npos;
    }
}

bool mappingRefused(FakeSony::Mode mode, const sl::ImageDescriptor& validated) {
    FakeSony fake;
    sony = &fake;
    fake.mode = mode;
    bool thrown = false;
    try {
        sl::SharedMapping map(&fake, fakeMap, fakeUnmap, validated);
    } catch (const std::runtime_error&) {
        thrown = true;
    }
    const bool hadBase = mode != FakeSony::FAIL && mode != FakeSony::NO_BASE;
    assert(fake.maps == 1 && fake.unmaps == (hadBase ? 1 : 0));
    if (hadBase) assert(fake.unmapLength == validated.span + validated.address % PAGE - (mode == FakeSony::SHORT ? 1u : 0u));
    sony = nullptr;
    return thrown;
}
}

int main() {
    for (unsigned address : {0x81234000u, 0x81234017u, 0x9ffff000u + 123u}) {
        const sl::ImageDescriptor d = scaled(address);
        const unsigned offset = address % PAGE;

        // Same snapshot: maps exactly the validated span at the validated address.
        FakeSony fake;
        sony = &fake;
        sl::confirmSnapshot(d, d.handle, d.address, d.span);
        {
            sl::SharedMapping map(&fake, fakeMap, fakeUnmap, d);
            assert(fake.maps == 1 && fake.mapAddress == address && fake.mapSpan == d.span);
            assert(map.size == d.span && map.data == fake.memory.data() + offset);
            // The whole window is writable and ends at the mapping's end (ASan bounds).
            uint8_t* window = static_cast<uint8_t*>(map.data);
            window[0] = 1;
            window[map.size - 1] = 2;
            assert(fake.unmaps == 0);
        }
        assert(fake.unmaps == 1 && fake.unmapBase == fake.memory.data()
               && fake.unmapLength == d.span + offset && fake.unmapFd == 7);
        sony = nullptr;

        // Same size, another physical start: refused before any mapping (zero writes).
        assert(refused(d, d.handle, address + PAGE, d.span, "physical address changed"));
        assert(refused(d, d.handle, address - 64, d.span, "physical address changed"));
        assert(refused(d, d.handle ^ 4u, d.address, d.span, "handle changed"));
        assert(refused(d, d.handle, d.address, d.span - 2, "span changed"));
        assert(refused(d, d.handle, d.address, d.span + PAGE, "span changed"));
        sl::ImageDescriptor empty = d;
        empty.address = 0;
        assert(refused(empty, d.handle, 0, d.span, "incomplete"));
        empty = d;
        empty.handle = 0;
        assert(refused(empty, 0, d.address, d.span, "incomplete"));

        // Invalid results from Sony: unmapped once when a base came back, never otherwise.
        for (FakeSony::Mode mode : {FakeSony::FAIL, FakeSony::SHORT, FakeSony::NO_DATA, FakeSony::NO_BASE,
                                    FakeSony::DATA_BEFORE_BASE, FakeSony::DATA_PAST_END})
            assert(mappingRefused(mode, d));
    }

    // A missing service or an incomplete snapshot never reaches Sony.
    FakeSony idle;
    sony = &idle;
    try { sl::SharedMapping map(nullptr, fakeMap, fakeUnmap, scaled(0x81234000u)); assert(false); }
    catch (const std::runtime_error&) {}
    sl::ImageDescriptor noSpan = scaled(0x81234000u);
    noSpan.span = 0;
    try { sl::SharedMapping map(&idle, fakeMap, fakeUnmap, noSpan); assert(false); }
    catch (const std::runtime_error&) {}
    assert(idle.maps == 0 && idle.unmaps == 0);
    sony = nullptr;

    // Interval overlap (pre-scale output against its input).
    const unsigned slot = 50331648u;
    assert(!sl::spansOverlap(0x80000000u, slot, 0x80000000u + slot, slot));          // adjacent
    assert(!sl::spansOverlap(0x80000000u + slot, slot, 0x80000000u, slot));
    assert(!sl::spansOverlap(0x80000000u, slot, 0x80000000u + slot + 7680u, slot));  // A6000 beta.8: 7,680 B apart
    assert(sl::spansOverlap(0x80000000u, slot, 0x80000000u + slot - 1, slot));        // one shared byte
    assert(sl::spansOverlap(0x80000000u, slot, 0x80001000u, 4096));                   // contained
    assert(sl::spansOverlap(0x80001000u, 4096, 0x80000000u, slot));
    assert(sl::spansOverlap(0x80000000u, slot, 0x80000000u, slot));                   // same slot
    assert(!sl::spansOverlap(0xfffff000u, 0x2000u, 0, 0x1000u));                       // no 32-bit wrap-around
    assert(sl::spansOverlap(0xfffff000u, 0x1000u, 0xfffffffeu, 1));
    assert(!sl::spansOverlap(0x80000000u, 0, 0x80000000u, slot));                      // empty span
    std::puts("PASS image mapping: second read matches handle/address/span, exact validated window, single unmap, interval overlap");
}
