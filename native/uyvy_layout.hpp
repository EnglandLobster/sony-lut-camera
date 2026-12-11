#pragma once
#include <cstddef>
#include <cstdint>
#include <stdexcept>

namespace sl {
struct UyvyLayout {
    unsigned width, height;
    size_t stride, first;

    UyvyLayout(unsigned cw, unsigned ch, unsigned w, unsigned h,
               unsigned x, unsigned y, unsigned offset, uint64_t span)
        : width(w), height(h), stride(size_t(cw)*2), first(0) {
        if (w<2 || w%2 || !h || cw%2 || cw>10000 || ch>10000 || x%2 || offset%4
                || uint64_t(x)+w>cw || uint64_t(y)+h>ch)
            throw std::runtime_error("unsupported UYVY geometry");
        uint64_t start=uint64_t(offset)+uint64_t(y)*stride+uint64_t(x)*2;
        if (uint64_t(offset)+uint64_t(cw)*ch*2>span || start+uint64_t(h-1)*stride+uint64_t(w)*2>span)
            throw std::runtime_error("UYVY geometry exceeds memory span");
        first=static_cast<size_t>(start);
    }
};
}
