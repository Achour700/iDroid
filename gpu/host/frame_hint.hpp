// SPDX-License-Identifier: GPL-3.0-or-later

// The host's part of each frame, timed against the panel's refresh for Android's performance
// hints (APerformanceHint, API 33).
//
// A frame of the compositor's crosses this process in stages: its command buffers, which the
// library takes from the guest, turns into Vulkan work and submits; their completion, which
// the guest's swap waits for; and the swap's present, whose surface the window draws. Each stage
// is short, and each runs on a thread of this process that wakes for it, on a CPU the kernel's
// governor keeps slow while each thread's load looks light. The compositor draws into two
// surfaces, and starts a frame only once the frame two before is off its surface: where the
// stages add up to more than a refresh, the next frame starts a refresh late.
//
// So this process keeps one hint session of its threads, the way a game's renderer does, and
// reports for each present the window drew how long the frame took from the compositor's swap
// (ikernel's SwapEnd) to the window's picture of it, with the panel's refresh period as the
// target. Android raises the session's threads' clamps while frames take longer and lowers
// them as frames fit; with no frames nothing is reported, and the boost lapses. A Pixel 11 Pro
// (PowerVR CXTP-48-1536) dragging its Home Screen at 120 Hz showed 83 to 93 frames a second
// with no session (--no-frame-hint) and 100 to 109 with one over this process's threads
// (**measured** 2026-12-11, docs/gpu/powervr.md); one over a single stage's threads did little,
// one of no thread of this process's (the GPU's headroom alone) nothing, and one over the
// compositor's threads in the guest no more than this one.
//
// The session's threads are this process's, all of them: each guest process's work runs on
// threads of its own, which come and go with it. They are read again at most once a second,
// as frames are reported, and a changed set replaces the session's (setThreads, API 34; before
// it a new session). Where the device has no hint service (before API 33, or a manager or
// session refused) nothing is reported, and the host runs as it would without.
#pragma once
#include <dirent.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdlib.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <condition_variable>
#include <fstream>
#include <map>
#include <mutex>
#include <optional>
#include <sstream>
#include <thread>
#include <vector>

class FrameHint {
 public:
  // `say` writes a line of the host's log.
  explicit FrameHint(void (*say)(const char* fmt, ...), bool narrow = false) : say_(say), narrow_(narrow) {}

  ~FrameHint() {
    {
      std::lock_guard<std::mutex> hold(lock_);
      stopping_ = true;
    }
    changed_.notify_one();
    if (worker_.joinable()) worker_.join();
  }

  // Never run Binder calls or scan /proc on the thread releasing the swap. If the hint
  // service is busy, the next report replaces the pending one without delaying frames.
  void report(uint64_t queued_ns, uint64_t present_ns, uint64_t drawn_ns, uint64_t period_ns) {
    if (!queued_ns || !period_ns || period_ns > kSecondNs || present_ns < queued_ns || drawn_ns <= present_ns ||
        drawn_ns - queued_ns >= kSecondNs)
      return;
    std::lock_guard<std::mutex> hold(lock_);
    pending_ = Sample{static_cast<int64_t>(present_ns - queued_ns),
                      static_cast<int64_t>(drawn_ns - present_ns), static_cast<int64_t>(period_ns),
                      narrow_ ? static_cast<int32_t>(syscall(SYS_gettid)) : 0};
    if (!worker_.joinable()) worker_ = std::thread([this] { run(); });
    changed_.notify_one();
  }

 private:
  struct Sample {
    int64_t before_present_ns;
    int64_t draw_ns;
    int64_t period_ns;
    int32_t present_tid;
  };

  using GetManager = void* (*)();
  using CreateSession = void* (*)(void* manager, const int32_t* tids, size_t size, int64_t target_ns);
  using UpdateTarget = int (*)(void* session, int64_t target_ns);
  using ReportActual = int (*)(void* session, int64_t actual_ns);
  using CloseSession = void (*)(void* session);
  using SetThreads = int (*)(void* session, const pid_t* tids, size_t size);

  static constexpr int64_t kSecondNs = 1000000000;
  static constexpr int64_t kThreadRefreshNs = 2 * kSecondNs;
  static constexpr int64_t kIdleGapNs = 250000000;
  static constexpr size_t kTimes = 256;  // the frames of a second the summary's median is of

  static int64_t now_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * kSecondNs + ts.tv_nsec;
  }

  void run() {
    const bool use_hints = load();
    const auto self = static_cast<int32_t>(syscall(SYS_gettid));
    for (;;) {
      Sample sample;
      {
        std::unique_lock<std::mutex> hold(lock_);
        changed_.wait(hold, [this] { return stopping_ || pending_.has_value(); });
        if (stopping_) break;
        sample = *pending_;
        pending_.reset();
      }
      const int64_t now = now_ns();
      // Leave headroom for scanout and the app's handoff when the compositor is in its trial.
      const int64_t target = narrow_ ? sample.period_ns * 3 / 4 : sample.period_ns;
      if (use_hints && (threads_at_ == 0 ||
                        now - threads_at_ >= (refused_ ? 10 * kSecondNs : kThreadRefreshNs)))
        update_threads(now, self, sample.present_tid, target);
      if (session_) {
        if (target != target_ns_ && update_target_(session_, target) == 0) target_ns_ = target;
        int64_t actual = sample.before_present_ns + sample.draw_ns;
        if (narrow_ && last_report_at_ && now - last_report_at_ > kIdleGapNs)
          actual = std::max(actual, 2 * target);
        last_report_at_ = now;
        report_(session_, actual);
      }
      note(now, sample);
    }
    if (session_) close_(session_);
  }

  // Whether the hint service's functions and manager are here: looked up once.
  bool load() {
    void* lib = dlopen("libandroid.so", RTLD_NOW);
    if (!lib) return false;
    auto get_manager = reinterpret_cast<GetManager>(dlsym(lib, "APerformanceHint_getManager"));
    auto api_level = reinterpret_cast<int (*)()>(dlsym(lib, "android_get_device_api_level"));
    if (api_level) sdk_ = api_level();
    create_ = reinterpret_cast<CreateSession>(dlsym(lib, "APerformanceHint_createSession"));
    update_target_ = reinterpret_cast<UpdateTarget>(dlsym(lib, "APerformanceHint_updateTargetWorkDuration"));
    report_ = reinterpret_cast<ReportActual>(dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
    close_ = reinterpret_cast<CloseSession>(dlsym(lib, "APerformanceHint_closeSession"));
    set_threads_ = reinterpret_cast<SetThreads>(dlsym(lib, "APerformanceHint_setThreads"));
    if (!get_manager || !create_ || !update_target_ || !report_ || !close_) {
      say_("the frame hint: this Android has no performance hints");
      return false;
    }
    manager_ = get_manager();
    if (!manager_) say_("the frame hint: no performance hint manager");
    return manager_ != nullptr;
  }

  // /proc stat's comm field may contain spaces and parentheses. The tokens after its final
  // ')' start at field 3. User and system CPU time are fields 14 and 15.
  static std::optional<uint64_t> cpu_ticks(int32_t tid) {
    std::ifstream file("/proc/self/task/" + std::to_string(tid) + "/stat");
    std::string line;
    if (!std::getline(file, line)) return std::nullopt;
    const auto end = line.rfind(')');
    if (end == std::string::npos) return std::nullopt;
    std::istringstream fields(line.substr(end + 1));
    std::string field;
    for (int i = 3; i < 14; ++i) fields >> field;
    uint64_t user, system;
    if (!(fields >> user >> system)) return std::nullopt;
    return user + system;
  }

  void rank_threads(std::vector<int32_t>& tids, int32_t present) {
    std::map<int32_t, uint64_t> current, delta;
    for (int32_t tid : tids) {
      if (auto ticks = cpu_ticks(tid)) current[tid] = *ticks;
      auto last = ticks_.find(tid);
      const auto now = current.find(tid);
      delta[tid] = last != ticks_.end() && now != current.end() && now->second >= last->second
          ? now->second - last->second : 0;
    }
    ticks_ = std::move(current);
    std::stable_sort(tids.begin(), tids.end(), [&](int32_t a, int32_t b) {
      if (a == present || b == present) return a == present && b != present;
      return delta.at(a) > delta.at(b);
    });
  }

  // This process's threads, in order.
  static std::vector<int32_t> threads() {
    std::vector<int32_t> tids;
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return tids;
    while (dirent* e = readdir(dir))
      if (e->d_name[0] >= '0' && e->d_name[0] <= '9') tids.push_back(atoi(e->d_name));
    closedir(dir);
    std::sort(tids.begin(), tids.end());
    return tids;
  }

  // The session of this process's threads as they are now, made or changed where they differ
  // from its own.
  void update_threads(int64_t now, int32_t self, int32_t present, int64_t period_ns) {
    threads_at_ = now;
    std::vector<int32_t> tids = threads();
    tids.erase(std::remove(tids.begin(), tids.end(), self), tids.end());
    if (tids.empty()) return;
    if (narrow_) rank_threads(tids, present);
    const size_t initial = std::min(tids.size(), accepted_limit_ ? accepted_limit_ : tids.size());
    size_t previous = 0;
    for (size_t count : {initial, size_t{16}, size_t{8}, size_t{4}, size_t{1}}) {
      if (count > initial || count == previous) continue;
      if (previous && !narrow_) break;
      previous = count;
      std::vector<int32_t> chosen(tids.begin(), tids.begin() + count);
      std::sort(chosen.begin(), chosen.end());
      if (session_ && chosen == tids_) return;
      if (session_ && set_threads_ && set_threads_(session_, chosen.data(), count) == 0) {
        tids_ = std::move(chosen);
        return;
      }
      if (session_) close_(session_);
      session_ = create_(manager_, chosen.data(), count, period_ns);
      if (session_) {
        if (count < initial) accepted_limit_ = count;
        if (tids_.empty() || tids_.size() != count)
          say_("the frame hint: session active for %zu threads", count);
        tids_ = std::move(chosen);
        target_ns_ = period_ns;
        refused_ = false;
        return;
      }
      if (!refused_)
        say_("the frame hint: the session of %zu threads was refused (manager available, sdk=%d uid=%u)",
             count, sdk_, static_cast<unsigned>(getuid()));
    }
    refused_ = true;
    target_ns_ = 0;
    tids_.clear();
  }

  // Sample both sides of kPresent even if the device's hint service is unavailable.
  void note(int64_t now, const Sample& sample) {
    if (last_sample_ && now - last_sample_ > 2 * kSecondNs) {
      times_.clear();
      since_ = before_present_sum_ = draw_sum_ = 0;
    }
    last_sample_ = now;
    if (times_.size() < kTimes) {
      times_.push_back(sample.before_present_ns + sample.draw_ns);
      before_present_sum_ += sample.before_present_ns;
      draw_sum_ += sample.draw_ns;
    }
    if (!since_) since_ = now;
    if (now - since_ < kSecondNs) return;
    std::sort(times_.begin(), times_.end());
    const double scale = 1e6 * times_.size();
    say_("frame timing: %zu samples in %.2f s; swap to picture %.1f ms median, %.1f ms max; "
         "before present %.1f ms and host draw %.1f ms on average, budget %.2f ms",
         times_.size(), (now - since_) / 1e9, times_[times_.size() / 2] / 1e6, times_.back() / 1e6,
         before_present_sum_ / scale, draw_sum_ / scale, sample.period_ns / 1e6);
    times_.clear();
    since_ = now;
    before_present_sum_ = draw_sum_ = 0;
  }

  void (*say_)(const char* fmt, ...);
  const bool narrow_;
  std::mutex lock_;  // protects pending_ and stopping_
  std::condition_variable changed_;
  std::optional<Sample> pending_;
  bool stopping_ = false;
  std::thread worker_;

  // Only the worker touches the session and the sample summaries.
  bool refused_ = false;
  int sdk_ = 0;
  size_t accepted_limit_ = 0;
  std::map<int32_t, uint64_t> ticks_;
  void* manager_ = nullptr;
  void* session_ = nullptr;
  CreateSession create_ = nullptr;
  UpdateTarget update_target_ = nullptr;
  ReportActual report_ = nullptr;
  CloseSession close_ = nullptr;
  SetThreads set_threads_ = nullptr;
  std::vector<int32_t> tids_;  // the session's
  int64_t threads_at_ = 0;     // when they were last read
  int64_t last_report_at_ = 0;
  int64_t target_ns_ = 0;
  int64_t since_ = 0;
  int64_t last_sample_ = 0;
  int64_t before_present_sum_ = 0;
  int64_t draw_sum_ = 0;
  std::vector<int64_t> times_;
};
