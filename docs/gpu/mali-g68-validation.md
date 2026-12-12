<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Mali-G68 compositor measurements

The 10:34–10:36 RMX3771 capture is from Test 5 at 60 Hz. Across 43 summaries,
38.6 ms is the median of the medians, with a recorded maximum of 377.4 ms.
Before present and host draw were 36.4 ms and 4.1 ms as medians of interval
averages. There were 1,090 calls to `0x105`, totaling 17.30 out of 19.64
recorded host seconds. Backboardd accounted for 15.35 of those 17.30 seconds.
The old counters do not identify their individual operation types.
Summing GPU intervals across clients does not give a busy percentage for a
single wall-clock interval. The trace has 11 camera breakpoints across four
guest process IDs and 12 widget breakpoints across four extensions. It contains
no chronod startup status and does not establish whether the ISP was usable.

Test 6 at 60 Hz recorded 316 successful swaps to the host window copy. The
median was 38.8 ms, p95 89.7 ms and the maximum 267.8 ms. Of those samples,
225 exceeded 16.7 ms. The p95 before present was 85.1 ms, and the p95 of host
draw alone was 11.0 ms. The median of interval medians was 44.4 ms. This
capture and Test 5 used different sessions and cannot establish a speedup.
Render pipelines accounted for 4.29 s of the 5.37 s summed across `0x105`
calls. Backboardd alone spent 3.94 s making render pipelines. The CPU counter
recorded 97.1 million emulated instructions, 69.8 million address PAC and
27.3 million PACGA. Those counts do not measure handler wall time.

## Capture on a phone

Keep the wallpaper, Home pages, app contents, Android refresh policy and starting
battery temperature the same. Install the APK over the existing installation and
use **Display rendering → GPU compositor trial**. For the control run on this build,
select **GPU trial refresh rate → 60 Hz**. A new small-floor trial starts at 30 Hz.
Android may choose a physical display mode other than the guest's cadence.
The **Frame timing diagnostics** row enables frame samples and SIGILL counters
without ADB. Run the same screen gestures and export **Share logs** either way.

Test 7 adds **Pipeline answer cache** in the trial. Start with it off, then
enable it at the same refresh rate and repeat the workload twice with a restart
between runs. The first run populates the device's reflection cache. The
second run should report seeded entries in `pipeline answers: enabled`.
The host still submits every create to the device. A matching reflection lets
the bundle proceed, with the create's own answer taken on demand via selector
`0x7`. Check the `shared`, `local` and `shared fallback` counts, `0x7` time and
first-use waits alongside `0x105` time, before-present p95 and frame p95. A
shorter Submit call alone cannot show that frames are faster. This cache is
independent of the Vulkan driver pipeline cache. The same test can be enabled
via `--shared-pipeline-answers` in `gpu-host.args` when using ADB.

The first Test 7 run with the switch on has 674 frames at 60 Hz. Its p50 is
29.3 ms and p95 is 94.4 ms. Render creates in backboardd took 2.07 s across 159
calls. This is a separate workload from Test 6. The capture has zero seeded
reflections or shared hits, 18 local deferrals and 168 shared fallbacks. Vulkan
loaded an 8,230,044-byte driver cache. Test 7's Vulkan platform had no disk
identity for reflection answers. Test 8 derives one from its translation
profile, cache format versions and driver. It also lets first users of a made
pipeline proceed before the cache write. Check `keyed replies` during the first
run and `seeded` after restarting the same APK.

Test 8's overlay counts new guest frames sent to Android for display. It
reports FPS over the latest second and the most recent inter-frame interval,
four times per second. It samples both the GPU surface and the software panel
link. It can be turned off in **FPS and frame time overlay** independently of
the logging. On panels that advertise the modes at the current resolution,
the trial offers 90 Hz and 120 Hz. Android still controls its physical mode.
Run the same motion at 60 Hz first and compare the warm traces before testing
120 Hz. At 120 Hz the frame interval is 8.33 ms. The graphics trial also retries
rejected frame hint sessions with fewer threads and enables idle Vulkan cache
checkpoints.

## The 120 Hz Test 8 capture and upstream fixes

The 13:10 capture has 878 successful host copies at an 8.33 ms frame budget.
Swap-to-copy p50 is 51.8 ms and p95 is 167.3 ms. Before-present p95 is
161.9 ms, while host draw p95 is 11.5 ms. Android reported 120 Hz. Backboardd
spent 6.20 s across 258 synchronous render creates. There were 28 first-use
pipeline waits, the longest 252.8 ms. The host started with zero saved
reflections and reported 31 shared hits later in the run. The Vulkan cache
loaded and wrote new data, and the 16-thread ADPF fallback started.

| Upstream change | Applies to this fork |
| --- | --- |
| [#163](https://github.com/tiann/iDroid/pull/163) and [#541](https://github.com/tiann/iDroid/pull/541) | The relaxed floor and guarded descriptors are already present. The full-floor probe on this phone stops at layer output and the 512-invocation compute limit. Small-floor composition runs on Vulkan. Drivers without native null descriptors bind stand-in resources and use SPIR-V guards for texture operations. Test 9 uploads only the dirty span of each affected descriptor class and scopes the ordering barrier to the occupancy buffer. |
| [#549](https://github.com/tiann/iDroid/pull/549) and [#745](https://github.com/tiann/iDroid/pull/745) | Non-coherent host imports and the reduced cost of copied buffers are already in the fork. The log shows in-place cached scanout surfaces. It does not show the hit rate for ordinary host-pointer imports. |
| [#634](https://github.com/tiann/iDroid/pull/634) | Test 9 backports separate interface size and backing scale. At 390 pt the 2× buffer is 780 × 1688, 44% of the pixels of the 3× buffer. The app supplies matching mode dimensions to the guest and GPU host on restart. |
| [#39](https://github.com/tiann/iDroid/pull/39) and [#827](https://github.com/tiann/iDroid/pull/827) | Test 9 adapts the image format query cache for definitive Vulkan answers without a pNext chain. It also adapts the ADPF headroom and idle wake for the existing reduced-thread trial. Neither changes the pipeline or frame timing measurements. |
| [#730](https://github.com/tiann/iDroid/pull/730) | Open PanVK experiment for devices rejected by their stock driver. There is no verified G68 result in that PR. The supplied capture already uses the Realme system driver for composition. |

To compare backing scales, use **Interface size → 390 pt** at both settings
and choose **Rendering quality → 2×** or **3×**. Check `frame surface` for
the new dimensions. Test an identical 60 Hz workload once the new APK's cache
is warm. Keep the 120 Hz capture as a separate experiment.

Use ADB from this checkout, selecting the phone with `ANDROID_SERIAL` if needed.
Save existing `files/ikernel.args`, `files/gpu-host.args` and
`files/gpu-enable-guest-features` before changing them.

```sh
adb devices
adb shell -T 'run-as dev.armguest.mali sh -c "cat > files/ikernel.args"' <<'FLAGS'
--log
frames,isa
FLAGS
adb shell -T 'run-as dev.armguest.mali sh -c "cat > files/gpu-host.args"' <<'FLAGS'
--stats
--frame-samples
--env
REIMS_VGPU_FIRST_USE_TIMING=1
--env
M2V_CACHE_TIMING=1
FLAGS
adb shell am force-stop dev.armguest.mali
adb shell am start -n dev.armguest.mali/dev.idroid.panel.MainActivity
IDROID_TARGET=app gpu/perf/cpu.sh 10
adb shell dumpsys battery | awk '/temperature:/'
adb shell wm size
```

Repeat the CPU check until the Home Screen's boot activity has settled. Start on its
first page. Use five repeatable 12-second sequences of Android touch input. The
example coordinates assume 1080 × 2412. Scale to the effective size of the phone.
If the shell cannot inject touch, use the same motions by hand or forward the
current guest port, read from `adb shell run-as dev.armguest.mali cat files/panel.port`.
With `adb forward tcp:27142 tcp:PORT`, run `IDROID_PANEL_PORT=27142 python3 tools/panel.py`
with normalized `swipe` arguments. Keep the input route the same between runs.

```sh
mkdir -p captures/control
adb exec-out run-as dev.armguest.mali cat files/gpu-host.log > captures/control/gpu-before.log
start=$SECONDS
adb shell 'for pass in 1 2 3 4 5; do
    for drag in 1 2 3 4 5 6; do
        input swipe 900 1200 180 1200 500
        input swipe 180 1200 900 1200 500
        sleep 1
    done
done'
elapsed=$((SECONDS - start))
adb exec-out run-as dev.armguest.mali cat files/gpu-host.log > captures/control/gpu-full.log
adb exec-out run-as dev.armguest.mali cat files/ikernel.log > captures/control/ikernel.log
tail -n +"$(( $(wc -l < captures/control/gpu-before.log) + 1 ))" captures/control/gpu-full.log > captures/control/gpu-workload.log
python3 gpu/perf/frame-summary.py captures/control/gpu-workload.log --seconds "$elapsed" --client backboardd
```

The input commands add some overhead to the nominal 60 seconds. Then open the same
Settings screen, static Safari page and local photo, save captures with
`adb exec-out screencap -p`, and export **Settings → Share logs**. Keep those
captures separate from the Home benchmark. If needed, request the runtime counters
after timing completes:

```sh
adb shell 'run-as dev.armguest.mali sh -c "kill -USR1 \$(pidof libgpuhost.so)"'
```

`frame sample` measures swap to the host's window copy, before Android scanout.
Keep the 50 ms present timeout count beside the percentiles, as an unacknowledged
copy produces no sample. Collect both runs with the same diagnostics. Frequency
is the sampled CPU's governor reading and may be inaccessible to the app. A
process reaped between SIGILL samples can contribute to the total without appearing
in the five displayed process slots.

## Experiments and acceptance

Apply one option at a time and keep both captures. Environment assignments go
after a `--env` line in `gpu-host.args`. Repeat runs before combining options.

| Area | Comparison |
| --- | --- |
| T0 / T1 submission | Compare the render-pipeline, compute-pipeline, library, resource and other `0x105` buckets. The host already replies with reflection before the eager Vulkan finish. Test `REIMS_VGPU_DEFER_RENDER=1` separately. The first draw can get longer and a late driver refusal can move to that draw. Compare `first-use wait` and runtime first-use counters as well as frame p95. The goal is at least 80% fewer calls above 5 ms/minute and a warm maximum under 30 ms. |
| T1 compilation scheduling | Test `REIMS_VGPU_BACKGROUND_COMPILE=1` and `REIMS_VGPU_COMPILE_THREADS=2` independently. The first sets positive nice on compiler workers and helpers. The second keeps the per-context fairness rule while reducing the pool size. Less contention can trade off against a longer cold start. Session-local recipes reference libraries, context IDs and resources. A future prewarm needs portable keys and artifacts, a measured idle budget and cancellation on foreground work. |
| T2 cache | Add `M2V_IDLE_CACHE_CHECKPOINTS=1`. For an isolated cold/warm pair also pass `HOME=/data/user/0/dev.armguest.mali/files/gpu-cache-experiment` with a fresh directory created with `run-as`. Use it for both boots. Leave Android's activity after the first workload and capture the cache write before restarting. Verify the default `files/gpu/.cache` survives `adb install -r`. The driver stamp governs selection. Check whether warm `0x105` time reaches 20% of cold. Blob size is opaque. The 90% hit-rate goal requires Vulkan pipeline creation feedback or equivalent driver telemetry. |
| T3 CPU | Compare `--narrow-frame-hint` separately from `--pin-render-threads` and `--pin-swap-thread` followed by `1` in `ikernel.args`. Look for an accepted ADPF session and compare before-present p50 against the 30% reduction target. Capacity comes from Linux. Missing topology or equal-capacity cores keep affinity as inherited. Pinning can increase contention or heat on two big cores. The helper is lower priority in the T1 experiment. Java ADPF for the host's TIDs, efficiency-core placement for the helpers and game/thermal policy experiments need separate device validation. |
| T4 cadence | Test 30, 45, 60 Hz at equal workload. Target p95 ≤ 1.2 × period and max < 100 ms. Restart between rates. `CA_HEARTBEAT_RATE` is used at render-server startup. Adaptive cadence needs a proven live Core Animation refresh path before it can be offered. Add `--guest-env` followed by `CA_DISABLE_ASYNCHRONOUS=1` as its own test. |
| T5 surfaces | Check `frame surface` for nominal stride × height, format and copy route. It does not measure offscreen allocations or DRAM traffic. `CAEnableDeepFramebuffer=false` is already set for supported installations. The `&RhA` refusals were from SBRendererService. A deep offscreen texture does not establish an HDR scanout. Profile 53157 exposes `VK_EXT_image_compression_control` and `imageCompressionControl`, with swapchain compression control false. Query `vkGetPhysicalDeviceImageFormatProperties2` and `VkImageCompressionPropertiesEXT` for the actual format, usage and external AHardwareBuffer tiling, then compare captures and bandwidth counters against the 40% cut target. |
| T6 startup | On a fresh APK stamp the system driver can try the full floor first. On the following boot verify one successful small-floor start in `gpu-host.log` and compare boot-to-Home time. Turnip needs a Qualcomm property or a previously successful stamped Turnip selection. |
| T7 ISA | Compare traps by category on idle Home and the same swipes. `dee46cb` keeps Mach deadlines on the guest A15 timebase, with direct reads only when frequency and offset are compatible. Validate physical vs virtual counter readings, ordering and the guest timebase before rewriting any `CNTPCT` site. A load-time compatibility pass needs private executable pages, recognized encodings, instruction cache synchronization, register and fault semantics, and a slow path for unrecognized sites. It must respect code-signing and W^X. Test dyld and application binaries separately and leave JIT mappings alone until independently specified and tested. |
| T8 crashes | Run three idle minutes and compare crash counts and `ikernel.log` size. The earlier fix keeps chronod eager and removes stale disabled overrides. Compare chronod's start and exit timeline and service availability before assigning the current WidgetKit failures a cause. The fallback camera throttle is for the no-provider case. With a provider, `cameracaptured` in `gpu-enable-guest-features` tests the upstream GPU-preview hypothesis. `android-exits.txt` may explain an Android kill of a tracked process. A raw guest child PID does not always have an `ApplicationExitInfo` entry. |
| T9 guest workarounds | Use the one-line setting below for each entry in the next table. Compare same-screen pixels, compilation and frame p95. |
| T10 Android | Alternate between Android Home and the guest 10 times. Rotate and return. Check sensor delivery, buffer releases, black/old frames and `no surface` messages. The app already uses release fences where supported. Reproduction is needed to distinguish normal surface destruction notices from a fence or relay ownership bug. |

### Guest flags on this Vulkan profile

```sh
printf '%s\n' RB_DISABLE_GPU | adb shell -T 'run-as dev.armguest.mali sh -c "cat > files/gpu-enable-guest-features"'
```

| Omit this workaround | Reason to check on Mali-G68 |
| --- | --- |
| `CA_DISABLE_PRECOMPILED_PIPELINES` | No `VK_EXT_attachment_feedback_loop_layout`. Rasterization-order color attachment access is available. The translated own-input path may work for a subset of pipelines. Test boot and Home/Safari because a refused pipeline can abort the compositor. |
| `CA_DISABLE_COMPRESSED_CG_IMAGES` | Metal bytes-no-copy has a separate layout requirement. Vulkan image compression control and guarded descriptors do not imply that iOS encoded texture bytes can be shared as Vulkan image memory. Check Photos and image-heavy Safari. |
| `RB_DISABLE_GPU` | Rasterization ordering helps framebuffer fetch through subpasses. It does not guarantee every RenderBox shader maps to that path. Check Settings corners, Home widgets and scroll. |
| `CA_DISABLE_COMPUTE_BLUR` | Metal imageblocks still need lowering. The 512-thread ceiling and Mali's memory/barrier costs matter independent of framebuffer fetch. Compare Home at the end of a page and Control Center blur. |
| `CA_DISABLE_BACKDROP_COMPUTE` | Same workgroup and imageblock constraints. Test separately as it can move the workload between compute and render passes. |

The supplied summary groups precision notes but does not identify their pipelines
or show corresponding pixels. Denormals, native division, dot products and
fast-math can affect boundary values. sRGB decoding can affect visible color.
Count each note and link it to a pipeline with `--trace-draws` on a separate short
run. Keep that verbose trace out of the timed workload.

Restore the saved option files or remove the ones created solely for the test.
For a cadence regression, return to 60 Hz. For a graphical regression, restore
the guest flags or select **Automatic display rendering** for the CPU compositor
fallback. These operations reboot the guest and reuse its installation and Data volume.
