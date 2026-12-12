// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <cstdio>

namespace idroid {

// A snapshot of Linux's governor reading for the sampled CPU. Android may hide it from apps.
inline unsigned cpu_frequency_khz(int cpu) {
  if (cpu < 0) return 0;
  char path[96];
  snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", cpu);
  FILE* file = fopen(path, "re");
  if (!file) return 0;
  unsigned khz = 0;
  if (fscanf(file, "%u", &khz) != 1) khz = 0;
  fclose(file);
  return khz;
}

}  // namespace idroid
