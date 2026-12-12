// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.util.Log;
import android.view.Display;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Hardware rendering (gpu/README.md): the GPU's host, a process of this app beside iOS's.
 * The package carries it as three native libraries, the one place an app may execute a
 * file from: libgpuhost.so (gpu-host), libreims_vgpu.so (the library it holds the device
 * of) and libreims_vgpu_compile.so (the library's shader compile helper). iOS's side, the
 * Metal bundle, is among the package's assets and goes into the root at every boot, so
 * the two ends are always of one build.
 */
final class Gpu {
    private static final String TAG = "iDroid";
    /** The host's socket, in the abstract namespace: this app's processes alone may connect. */
    private static final String SOCKET = "@dev.armguest.mali.gpu";
    /** The Metal bundle: the phone's, and the same marked as watchOS's for the watch. */
    private static final String BUNDLE = "assets/gpu/reims-graphics.bundle/";
    private static final String WATCH_BUNDLE = "assets/gpu-watch/reims-graphics.bundle/";
    /** The GPU's host, as the package carries it. */
    static final String HOST = "libgpuhost.so";
    static final String[] PROGRAMS = {HOST, "libreims_vgpu_compile.so", "libidroidrelay.so"};

    private Gpu() { }

    /**
     * Mesa's Turnip and what loads it (scripts/build-gpu.sh driver; gpu/README.md), where the
     * package carries them: the driver the host takes, through libidroid_vulkan.so and
     * libadrenotools (gpu-host --driver), where the device's own is below metal2vulkan's floor,
     * as Qualcomm's for the Adreno 740 is (no shaderInt64).
     */
    static final String TURNIP = "libvulkan_freedreno.so";
    private static final String SHIM = "libidroid_vulkan.so";
    /** Beside the root: the driver the last host that took a device had, "turnip" or "system". */
    private static final String DRIVER = "gpu-driver";
    private static final String PREFS = "graphics";
    private static final String TRY_GPU_COMPOSITOR = "try-gpu-compositor";
    private static final String TRIAL_REFRESH = "trial-refresh-hz";
    private static final String TRIAL_DIAGNOSTICS = "trial-diagnostics";
    private static final String TRIAL_PIPELINE_ANSWERS = "trial-pipeline-answers";
    private static final String CACHE_CHECKPOINTS = "M2V_IDLE_CACHE_CHECKPOINTS=1";
    private static final int[] TRIAL_REFRESH_RATES = {30, 45, 60, 90, 120};

    static boolean tryGpuCompositor(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(TRY_GPU_COMPOSITOR, false);
    }

    static void setTryGpuCompositor(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(TRY_GPU_COMPOSITOR, enabled).apply();
    }

    static int trialRefresh(Context c) {
        int hz = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(TRIAL_REFRESH, 30);
        int[] rates = trialRefreshRates(c);
        for (int rate : rates) if (rate == hz) return hz;
        return hz > 60 ? rates[rates.length - 1] : 30;
    }

    static int[] trialRefreshRates(Context c) {
        float fastest = fastestRefresh(c);
        return Arrays.copyOf(TRIAL_REFRESH_RATES, fastest >= 119 ? 5 : fastest >= 89 ? 4 : 3);
    }

    private static float fastestRefresh(Context c) {
        DisplayManager displays = c.getSystemService(DisplayManager.class);
        Display display = displays != null ? displays.getDisplay(Display.DEFAULT_DISPLAY) : null;
        float fastest = 0;
        if (display != null) {
            Display.Mode current = display.getMode();
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight())
                    fastest = Math.max(fastest, mode.getRefreshRate());
            }
        }
        return fastest;
    }

    static void setTrialRefresh(Context c, int hz) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(TRIAL_REFRESH, hz).apply();
    }

    static boolean trialDiagnostics(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(TRIAL_DIAGNOSTICS, false);
    }

    static void setTrialDiagnostics(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(TRIAL_DIAGNOSTICS, enabled).apply();
    }

    static boolean trialPipelineAnswers(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(TRIAL_PIPELINE_ANSWERS, false);
    }

    static void setTrialPipelineAnswers(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(TRIAL_PIPELINE_ANSWERS, enabled).apply();
    }

    /**
     * Starts the host and returns ikernel's options for a boot that draws with it; none
     * where there is no host to start (a package built without it, a file `no-gpu` beside
     * the root, a GPU the library does not take): iOS then draws on the CPU. The driver the
     * last boot's host had is tried first, then the other, where the package carries Turnip.
     * If neither driver clears the full floor, try the small floor, which also accepts
     * devices with 512-thread compute workgroups and no shaderOutputLayer. On phones,
     * the opt-in display trial tries that floor with a window before falling back to
     * GPU rendering for the apps and CPU composition for the window server.
     */
    static List<String> start(Context c, File home, PhoneDisplay display) {
        String libs = c.getApplicationInfo().nativeLibraryDir;
        File host = new File(libs, HOST);
        if (!host.exists() || new File(home, "no-gpu").exists()) return Collections.emptyList();
        File dir = new File(home, "gpu"), log = new File(home, "gpu-host.log");
        new File(dir, "tmp").mkdirs();
        try {
            boolean watch = Device.current(c) == Device.WATCH;
            if (!installBundle(c, watch ? WATCH_BUNDLE : BUNDLE,
                    new File(home, "root/System/Library/Extensions/reims-graphics.bundle"))) {
                return Collections.emptyList();  // a package without this device's bundle
            }
            log.delete();
            boolean tryDisplay = !watch && tryGpuCompositor(c);
            List<String> previous = knownDriver(c, home);
            int firstPass = previous.size() == 3 && previous.get(2).equals("small") ? 1 : 0;
            List<Boolean> driverOrder = drivers(c, previous);
            boolean stuck = false;
            for (int pass = firstPass; pass < (tryDisplay ? 3 : 2) && !stuck; pass++)
            for (boolean turnip : driverOrder) {
                boolean small = pass != 0;
                boolean displayTrial = tryDisplay && pass == 1;
                boolean appsOnly = small && !displayTrial;
                boolean trial = tryDisplay && !appsOnly;
                // The frames go to this app's window through the relay the package carries for a
                // host of another user (the development boot's): for this one it only connects.
                // For debugging, a file gpu-host.args beside the root, one argument a line: the
                // host's options in place of --stats (--trace: a line for each command buffer), after
                // the driver's, so that they can change them.
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driver(c, turnip));
                List<String> flags = Kernel.lines(new File(home, "gpu-host.args"));
                if (flags.isEmpty()) {
                    cmd.add("--stats");
                    if (trial) {
                        Collections.addAll(cmd, "--narrow-frame-hint", "--env", CACHE_CHECKPOINTS);
                        if (trialDiagnostics(c))
                            Collections.addAll(cmd, "--frame-samples",
                                    "--env", "REIMS_VGPU_FIRST_USE_TIMING=1", "--env", "M2V_CACHE_TIMING=1");
                        if (trialPipelineAnswers(c)) cmd.add("--shared-pipeline-answers");
                    }
                } else cmd.addAll(flags);
                // In phone apps-only mode, backboardd sends the CPU-composited frames
                // over the panel link. This GPU host has no window to present into.
                if (!appsOnly || watch) {
                    if (display != null) {
                        Collections.addAll(cmd, "--mode", display.mode());
                    } else if (!watch) {
                        int[] panel = panel(home);
                        if (panel != null)
                            Collections.addAll(cmd, "--mode", panel[0] + "x" + panel[1]);
                    }
                    Collections.addAll(cmd, "--display", libs + "/libidroidrelay.so");
                }
                if (displayTrial) cmd.add("--require-display");
                cmd.add(SOCKET);
                long from = log.length();
                Process p = launch(cmd, dir, log, small);
                // It listens once it has its device: a moment where there is one.
                if (listens(p, log, from, SOCKET)) {
                    Log.i(TAG, "the GPU's host is up (" + (turnip ? "Turnip" : "the device's driver")
                            + (displayTrial ? ", GPU display trial" : appsOnly ? ", for the apps alone" : "") + ")");
                    remember(c, home, turnip, small);
                    List<String> o = options(c, home, small, trial);
                    if (appsOnly) Collections.addAll(o, "--gpu-not", "backboardd");
                    return o;
                }
                boolean ended = end(p);
                Log.w(TAG, "the GPU's host did not start with " + (turnip ? "Turnip" : "the device's driver"));
                // One that has not ended may still hold the socket: no other is tried.
                if (!ended) { stuck = true; break; }
            }
            Log.w(TAG, "no GPU's host (files/gpu-host.log): drawing on the CPU");
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "no GPU's host: drawing on the CPU", e);
        }
        return Collections.emptyList();
    }

    /** APPS: for the apps alone, the window server compositing on the CPU (the second pass of `start`). */
    enum Probe { YES, APPS, NO_HOST, REFUSED }

    /**
     * Can this device's GPU draw for iOS? The host is started as a boot starts it (without
     * the display, on a socket of its own) and asked nothing: it listens once the library
     * has taken the device. Both floors use the device's driver, then Turnip where the
     * package carries it. A few seconds; not on the main thread.
     */
    static Probe probe(Context c) {
        File host = new File(c.getApplicationInfo().nativeLibraryDir, HOST);
        if (!host.exists()) return Probe.NO_HOST;
        File home = Kernel.home(c);
        File dir = new File(home, "gpu"), log = new File(home, "gpu-probe.log");
        new File(dir, "tmp").mkdirs();
        log.delete();
        try {
            List<String> previous = knownDriver(c, home);
            int firstPass = previous.size() == 3 && previous.get(2).equals("small") ? 1 : 0;
            List<Boolean> driverOrder = drivers(c, previous);
            boolean stuck = false;
            for (int pass = firstPass; pass < 2 && !stuck; pass++)
            for (boolean turnip : driverOrder) {
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driver(c, turnip));
                Collections.addAll(cmd, "-v", SOCKET + "-probe");
                long from = log.length();
                Process p = launch(cmd, dir, log, pass == 1);
                boolean up = listens(p, log, from, SOCKET + "-probe");
                boolean ended = end(p);
                if (up) {
                    remember(c, home, turnip, pass == 1);
                    return pass == 1 ? Probe.APPS : Probe.YES;
                }
                if (!ended) { stuck = true; break; }
            }
            Log.w(TAG, "the GPU's host did not start (files/gpu-probe.log)");
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "the GPU's host did not start", e);
        }
        return Probe.REFUSED;
    }

    /**
     * The drivers to try, in order: false for the device's own, true for Turnip. Turnip only
     * where the package carries it; first where the last host that took a device had it, with
     * this package and this system (`home`'s record, stamped: an update of either can change
     * which driver takes the device, the device's own first again then; none given: the device's
     * own first).
     */
    private static List<Boolean> drivers(Context c, List<String> previous) throws InterruptedException {
        File libs = new File(c.getApplicationInfo().nativeLibraryDir);
        boolean carried = new File(libs, TURNIP).exists() && new File(libs, SHIM).exists();
        boolean last = carried && !previous.isEmpty() && previous.get(0).equals("turnip");
        List<Boolean> order = new ArrayList<>();
        order.add(last);
        if (carried && (last || qualcommVulkan())) order.add(!last);
        return order;
    }

    private static boolean qualcommVulkan() throws InterruptedException {
        Process property = null;
        try {
            property = new ProcessBuilder("/system/bin/getprop", "ro.hardware.vulkan").start();
            if (!property.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)) return false;
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(property.getInputStream()))) {
                String value = reader.readLine();
                if (value == null) return false;
                value = value.trim().toLowerCase(java.util.Locale.ROOT);
                return value.equals("adreno") || value.equals("qcom") || value.equals("qualcomm")
                        || value.startsWith("adreno.");
            }
        } catch (IOException e) {
            return false;
        } finally {
            if (property != null && property.isAlive()) property.destroyForcibly();
        }
    }

    private static List<String> knownDriver(Context c, File home) {
        List<String> record = Kernel.lines(new File(home, DRIVER));
        if ((record.size() == 2 || record.size() == 3) && record.get(1).equals(stamp(c)))
            return record;
        return Collections.emptyList();
    }

    /**
     * The host's options for a driver: none for the device's own; for Turnip, --driver, and
     * Turnip's buffers uncompressed (TU_DEBUG=noubwc). What Turnip writes UBWC-compressed the
     * system's driver reads right only where both set TP_UBWC_FLAG_HINT alike, which the app
     * cannot read: where they differ (Mesa leaves it off for the Adreno 740, the system drivers of
     * recent firmware set it) SurfaceFlinger shows diamond-shaped black dots, worst while it
     * composites another app's window over this one on the GPU. Uncompressed, nothing depends on
     * the hint. gpu-host.args, after these, can turn compression back on where the firmware's
     * hint is known (docs/gpu/adreno-740-turnip.md).
     */
    private static List<String> driver(Context c, boolean turnip) {
        List<String> o = new ArrayList<>();
        if (!turnip) return o;
        Collections.addAll(o, "--env", "TU_DEBUG=noubwc", "--driver", c.getApplicationInfo().nativeLibraryDir);
        return o;
    }

    /** Records the driver that took the device, with this package's and this system's stamp. */
    private static void remember(Context c, File home, boolean turnip, boolean small) {
        String record = (turnip ? "turnip" : "system") + "\n" + stamp(c) + "\n" + (small ? "small" : "full") + "\n";
        File fresh = null;
        try {
            fresh = File.createTempFile(".gpu-driver-", ".tmp", home);
            java.nio.file.Files.write(fresh.toPath(), record.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.nio.file.Files.move(fresh.toPath(), new File(home, DRIVER).toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Log.w(TAG, "cannot record the GPU's driver", e);
        } finally {
            if (fresh != null) fresh.delete();
        }
    }

    /** This package's install (its last update) and this system's build, the drivers' both. */
    private static String stamp(Context c) {
        long installed = 0;
        try {
            installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            Log.w(TAG, "no package info", e);
        }
        return installed + " " + android.os.Build.FINGERPRINT;
    }

    /**
     * Ends a host that did not take the device, and waits for it, so that its socket is free for
     * the next: SIGTERM first, which ends a host that has not started at once (gpu-host.cpp,
     * exit_on_sigterm), then SIGKILL after 3 s, waited for 3 s more. False where it has not ended
     * then (inside a call to the GPU's driver, which a SIGKILL waits for): its socket may still be
     * taken, and the caller tries no other host, so that iOS boots on the CPU without waiting.
     */
    private static boolean end(Process p) throws InterruptedException {
        p.destroy();
        if (p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) return true;
        p.destroyForcibly();
        return p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** The host started in `dir`, its output added to `log`, its caches (compiled pipelines) under HOME. */
    private static Process launch(List<String> cmd, File dir, File log, boolean small) throws IOException {
        ProcessBuilder b = new ProcessBuilder(cmd)
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        b.environment().put("HOME", dir.getPath());
        if (small) b.environment().put("M2V_SMALL_FLOOR", "1");
        b.environment().put("TMPDIR", new File(dir, "tmp").getPath());
        return b.start();
    }

    static void checkpointCache(Context c) {
        File home = Kernel.home(c);
        File host = new File(c.getApplicationInfo().nativeLibraryDir, HOST);
        boolean trial = Device.current(c) == Device.PHONE && tryGpuCompositor(c);
        new Thread(() -> {
            List<String> flags = Kernel.lines(new File(home, "gpu-host.args"));
            if (!(flags.isEmpty() ? trial : flags.contains(CACHE_CHECKPOINTS))) return;
            try {
                new ProcessBuilder(host.getPath(), "--checkpoint-cache", SOCKET).start().waitFor();
            } catch (IOException e) {
                Log.d(TAG, "cache checkpoint request unavailable", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "gpu-cache-checkpoint").start();
    }

    /**
     * Whether the host listens on `socket` within 15 s, once it has its device, and is still
     * running then. A host that ends, even after saying it listens, or a driver the library
     * refuses (which it says, and then ends), is no. `from`: the log's length before the host
     * started, so that only its own output counts, however fast it comes.
     */
    private static boolean listens(Process p, File log, long from, String socket)
            throws InterruptedException {
        String ready = "gpu-host: listening on " + socket + "\n";
        for (int i = 0; i < 150; i++) {
            // Its line first, then whether it runs: a host that ends after the line is no.
            boolean said = says(log, from, ready);
            if (!p.isAlive()) return false;
            if (said) return true;
            Thread.sleep(100);
        }
        return false;
    }

    /**
     * The panel the guest draws, from the identity the firmware's preparation wrote
     * (kernel/identity.cpp), or null where there is none or it is the default's.
     */
    private static int[] panel(File home) {
        int w = 0, h = 0;
        for (String line : Kernel.lines(new File(home, "root/System/Library/Caches/idroid/identity"))) {
            try {
                if (line.startsWith("panel_width=")) w = Integer.parseInt(line.substring(12).trim());
                else if (line.startsWith("panel_height=")) h = Integer.parseInt(line.substring(13).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    /** The probe's own log, kept short enough to read and paste from the setup screen. */
    static String probeDetail(Context c, Probe outcome) {
        StringBuilder detail = new StringBuilder();
        // NO_HOST did not run the host or replace a log left by an earlier probe.
        if (outcome != Probe.NO_HOST) {
            File log = new File(Kernel.home(c), "gpu-probe.log");
            try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
                byte[] b = new byte[(int) Math.min(r.length(), 65536)];
                r.readFully(b);
                for (String line : new String(b, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    line = line.trim();
                    if (!line.contains("the device is below the runtime floor: it lacks")
                            && !line.contains("the device is below the runtime's floor: it lacks")
                            && !line.startsWith("gpu-host:")) continue;
                    int limit = Math.min(1024, 4096 - detail.length() - (detail.length() > 0 ? 1 : 0));
                    if (limit < 2) break;
                    if (detail.length() > 0) detail.append('\n');
                    detail.append(line.length() > limit ? line.substring(0, limit - 1) + "…" : line);
                    if (detail.length() >= 4096) break;
                }
            } catch (IOException e) {
                // A missing or unreadable log is a finding too, not another probe.
            }
        }
        return outcome.name() + "\n" + (detail.length() == 0
                ? c.getString(R.string.gpu_detail_missing) : detail.toString());
    }

    /** What scripts/boot-gpu.sh gives ikernel, and why, is said there. */
    private static List<String> options(Context c, File home, boolean small, boolean trial) {
        List<String> o = new ArrayList<>();
        Collections.addAll(o, "--gpu", SOCKET);
        boolean smallPhone = small && Device.current(c) == Device.PHONE;
        List<String> features = Kernel.lines(new File(home, "gpu-enable-guest-features"));
        File cameraProvider = new File(home, "root/System/Library/MediaCapture/ISP.mediacapture");
        // The small-floor Mali driver spends a long time compiling the camera service's
        // pipelines, several of which require features outside the runtime's support.
        if (!cameraProvider.isFile() || (smallPhone && !features.contains("cameracaptured")))
            Collections.addAll(o, "--gpu-not", "cameracaptured");
        for (String gate : new String[] {"CA_DISABLE_PRECOMPILED_PIPELINES", "CA_DISABLE_COMPRESSED_CG_IMAGES",
                "RB_DISABLE_GPU", "CA_DISABLE_COMPUTE_BLUR", "CA_DISABLE_BACKDROP_COMPUTE"}) {
            if (!features.contains(gate)) Collections.addAll(o, "--guest-env", gate + "=1");
        }
        if (trial) {
            Collections.addAll(o, "--refresh", String.valueOf(trialRefresh(c)));
            return o;
        }
        // Kernel.boot sets the rate for the CPU-composited phone panel link.
        if (smallPhone) return o;
        // Request the fastest mode that the panel can use at its current resolution.
        int fastest = Math.round(fastestRefresh(c));
        if (fastest > 60) Collections.addAll(o, "--refresh", String.valueOf(fastest));
        return o;
    }

    /** The bundle's files (those under `from` in the package) into `to`, where they differ; false where the package has none. */
    private static boolean installBundle(Context c, String from, File to) throws IOException {
        boolean any = false;
        try (ZipFile apk = new ZipFile(c.getApplicationInfo().sourceDir)) {
            for (Enumeration<? extends ZipEntry> all = apk.entries(); all.hasMoreElements(); ) {
                ZipEntry e = all.nextElement();
                if (e.isDirectory() || !e.getName().startsWith(from)) continue;
                any = true;
                File f = new File(to, e.getName().substring(from.length()));
                if (!f.getCanonicalPath().startsWith(to.getCanonicalPath() + File.separator)) continue;
                f.getParentFile().mkdirs();
                try (InputStream in = apk.getInputStream(e)) {
                    byte[] bytes = readAll(in);
                    if (f.exists() && f.length() == bytes.length && java.util.Arrays.equals(bytes, readAll(f))) continue;
                    // A new file, not the old one written over: a process that has it mapped keeps its own.
                    File fresh = new File(f.getPath() + ".new");
                    try (OutputStream out = new FileOutputStream(fresh)) {
                        out.write(bytes);
                    }
                    if (!fresh.renameTo(f)) throw new IOException("cannot put " + f + " in place");
                }
            }
        }
        return any;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) all.write(buf, 0, n);
        return all.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readAll(in);
        }
    }

    /** Whether `log`, from byte `from` on (its first 64 KiB of that), says `what`. */
    private static boolean says(File log, long from, String what) {
        try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
            r.seek(Math.min(from, r.length()));
            byte[] b = new byte[(int) Math.min(r.length() - r.getFilePointer(), 65536)];
            r.readFully(b);
            return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).contains(what);
        } catch (IOException e) {
            return false;
        }
    }
}
