// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once
#include <cstdio>
#include <sched.h>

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

// Restrict this thread to the highest-capacity CPUs in its current Android cpuset.
// With incomplete topology or a homogeneous mask, keep the scheduler's placement.
inline int pin_to_performance_cpus() {
  cpu_set_t allowed, best;
  if (sched_getaffinity(0, sizeof allowed, &allowed) != 0) return -1;
  CPU_ZERO(&best);
  unsigned lowest = ~0u, highest = 0;
  for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) {
    if (!CPU_ISSET(cpu, &allowed)) continue;
    char path[80];
    snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", cpu);
    FILE* file = fopen(path, "re");
    if (!file) return 0;
    unsigned capacity = 0;
    const bool known = fscanf(file, "%u", &capacity) == 1 && capacity != 0;
    fclose(file);
    if (!known) return 0;
    if (capacity < lowest) lowest = capacity;
    if (capacity > highest) {
      CPU_ZERO(&best);
      highest = capacity;
    }
    if (capacity == highest) CPU_SET(cpu, &best);
  }
  if (lowest >= highest) return 0;
  return sched_setaffinity(0, sizeof best, &best) == 0 ? CPU_COUNT(&best) : -1;
}

}  // namespace idroid
