package io.github.fncreborn.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PerformanceHintManager;
import android.util.Log;
import android.view.Choreographer;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Tells Android how long the game's frames take against the frame rate limit
 * (Android's performance hint API, ADPF). When frames run late the system
 * raises the clocks of the threads that make them; when they are on time it
 * can lower them again and save heat. Without it, phones often keep the big
 * cores well below their top speed while the game misses frames.
 */
final class PerformanceHints implements Choreographer.FrameCallback {
    private static final String TAG = "FNCReborn";
    // The threads that do each frame's work: the main thread, the game's
    // render and simulation threads and the GPU emulation. Linux cuts thread
    // names at 15 characters, so these are prefixes.
    private static final String[] FRAME_THREADS = {
        "SDLThread", "FGGameRender", "FGGameSim", "GPU Commands",
    };
    private static final long THREAD_SCAN_INTERVAL_MS = 2000;
    private static final int THREAD_SCAN_ATTEMPTS = 60;

    private final PerformanceHintManager manager;
    private final LongSupplier swapCount;
    private final long targetNanos;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PerformanceHintManager.Session session;
    private int[] sessionThreads = new int[0];
    private int scansLeft = THREAD_SCAN_ATTEMPTS;
    private long lastCount = -1;
    private long lastSwapNanos;
    private boolean running;

    static boolean enabled(Context context) {
        return context.getSharedPreferences("ui", Context.MODE_PRIVATE)
                .getBoolean("performance_hints", true);
    }

    static void setEnabled(Context context, boolean on) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                .putBoolean("performance_hints", on).apply();
    }

    /** Null when the device has no performance hint support. */
    static PerformanceHints create(Context context, int frameRate, LongSupplier swapCount) {
        PerformanceHintManager manager = context.getSystemService(PerformanceHintManager.class);
        if (manager == null || manager.getPreferredUpdateRateNanos() < 0) {
            return null;
        }
        return new PerformanceHints(manager, swapCount, 1_000_000_000L / Math.max(frameRate, 1));
    }

    private PerformanceHints(PerformanceHintManager manager, LongSupplier swapCount,
            long targetNanos) {
        this.manager = manager;
        this.swapCount = swapCount;
        this.targetNanos = targetNanos;
    }

    void start() {
        if (running) {
            return;
        }
        running = true;
        lastCount = -1;
        Choreographer.getInstance().postFrameCallback(this);
        handler.post(this::scanThreads);
    }

    void stop() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        handler.removeCallbacksAndMessages(null);
    }

    void close() {
        stop();
        if (session != null) {
            session.close();
            session = null;
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) {
            return;
        }
        long count = swapCount.getAsLong();
        if (count >= 0 && lastCount >= 0 && count > lastCount && session != null) {
            long perFrame = (frameTimeNanos - lastSwapNanos) / (count - lastCount);
            if (perFrame > 0) {
                session.reportActualWorkDuration(perFrame);
            }
        }
        if (count != lastCount) {
            lastCount = count;
            lastSwapNanos = frameTimeNanos;
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    // The game's threads appear over the first seconds of a session: look for
    // them until all are there, and rebuild the session when more turn up.
    private void scanThreads() {
        if (!running) {
            return;
        }
        int[] found = findFrameThreads();
        if (found.length > sessionThreads.length) {
            if (session != null) {
                session.close();
            }
            session = manager.createHintSession(found, targetNanos);
            sessionThreads = found;
            Log.i(TAG, "Performance hints for " + found.length + " threads, target "
                    + targetNanos / 1000 + " us: " + (session != null ? "on" : "not supported"));
        }
        if (found.length < FRAME_THREADS.length && --scansLeft > 0) {
            handler.postDelayed(this::scanThreads, THREAD_SCAN_INTERVAL_MS);
        }
    }

    private static int[] findFrameThreads() {
        List<Integer> tids = new ArrayList<>();
        File[] tasks = new File("/proc/self/task").listFiles();
        if (tasks == null) {
            return new int[0];
        }
        for (File task : tasks) {
            String name;
            try {
                name = new String(Files.readAllBytes(new File(task, "comm").toPath()),
                        StandardCharsets.UTF_8).trim();
            } catch (Exception e) {
                continue;
            }
            for (String prefix : FRAME_THREADS) {
                if (name.startsWith(prefix)) {
                    try {
                        tids.add(Integer.parseInt(task.getName()));
                    } catch (NumberFormatException ignored) {
                        // Not a thread id.
                    }
                    break;
                }
            }
        }
        int[] result = tids.stream().mapToInt(Integer::intValue).toArray();
        Arrays.sort(result);
        return result;
    }
}
