// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <map>
#include <string>

namespace idroid::gpulink {

// reims_graphics_wire.h, version 3. Keep this table available to the stand-alone ikernel
// build, which does not require the GPU sources. Unlisted commands retain their wire ID.
inline const char* submit_class(uint32_t type) {
  switch (type) {
    case 525: case 558: return "render-pipeline";
    case 526: return "compute-pipeline";
    case 524: case 530: case 531: case 569: return "library";
    case 537: case 566: case 567: case 568: return "function";
    case 519: case 520: case 521: case 533: case 534: case 535: case 539: case 562:
    case 574: case 575: case 576: case 577: return "texture";
    case 516: case 517: case 518: case 532: case 540: case 542: case 555: case 557:
    case 571: case 573: return "buffer";
    case 514: case 515: case 536: case 554: case 572: return "heap";
    case 768: case 769: case 770: return "command-buffer";
    default: return "other";
  }
}

class SubmitStats {
 public:
  void note(const void* bytes, size_t size, uint64_t micros) {
    uint32_t type = 0;
    if (size >= sizeof type) memcpy(&type, bytes, sizeof type);
    auto& t = entries_[type];
    ++t.count;
    t.total_us += micros;
    t.max_us = std::max(t.max_us, micros);
    t.over_5ms += micros > 5000;
  }

  std::string take() {
    std::string line;
    for (const auto& [type, t] : entries_) {
      char entry[120];
      snprintf(entry, sizeof entry, " %s/%u=%llux%.3fms,max=%.3fms,over5=%llu", submit_class(type), type,
               (unsigned long long)t.count, t.total_us / 1e3, t.max_us / 1e3, (unsigned long long)t.over_5ms);
      line += entry;
    }
    entries_.clear();
    return line;
  }

 private:
  struct Timing { uint64_t count = 0, total_us = 0, max_us = 0, over_5ms = 0; };
  std::map<uint32_t, Timing> entries_;
};

}  // namespace idroid::gpulink
