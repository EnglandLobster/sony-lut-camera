#pragma once
#include <cstddef>
#include <cstdint>
#include <vector>

namespace sl {
// Decode a bounded reference JPEG into the same RGB space as process_preview.
void decode_preview(const uint8_t* jpeg, size_t length, int& width, int& height,
                    std::vector<uint8_t>& rgb);
}
