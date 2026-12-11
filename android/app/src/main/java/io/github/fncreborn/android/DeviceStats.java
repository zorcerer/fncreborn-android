package io.github.fncreborn.android;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.SystemClock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * CPU and GPU load and temperatures for the frame rate counter, from what the
 * system lets an app read. Anything unreadable on a device (many sysfs files
 * are blocked for apps) is left out rather than shown as zero.
 */
final class DeviceStats {
    private static final String[] GPU_BUSY_PERCENT = {
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",  // Adreno: "45 %"
        "/sys/class/misc/mali0/device/utilization",       // some Mali kernels
    };
    private static final String GPU_BUSY_COUNTERS = "/sys/class/kgsl/kgsl-3d0/gpubusy";

    private final Context context;
    private final int cores = Runtime.getRuntime().availableProcessors();
    private final List<File> cpuZones = new ArrayList<>();
    private final List<File> gpuZones = new ArrayList<>();
    private long lastCpuTicks = -1;
    private long lastCpuTime;

    DeviceStats(Context context) {
        this.context = context.getApplicationContext();
        File[] zones = new File("/sys/class/thermal").listFiles();
        if (zones == null) {
            return;
        }
        for (File zone : zones) {
            String type = read(new File(zone, "type"));
            File temp = new File(zone, "temp");
            if (type == null || readTemperature(temp) == null) {
                continue;
            }
            type = type.toLowerCase(Locale.US);
            if (type.startsWith("cpu") || type.contains("cpuss")) {
                cpuZones.add(temp);
            } else if (type.startsWith("gpu") || type.contains("gpuss")) {
                gpuZones.add(temp);
            }
        }
    }

    /** One or two lines of stats, or an empty string when nothing is readable. */
    String text() {
        List<String> load = new ArrayList<>();
        Integer cpu = cpuPercent();
        if (cpu != null) {
            load.add("CPU " + cpu + "%");
        }
        Integer gpu = gpuPercent();
        if (gpu != null) {
            load.add("GPU " + gpu + "%");
        }
        List<String> temps = new ArrayList<>();
        Float cpuTemp = hottest(cpuZones);
        if (cpuTemp != null) {
            temps.add(String.format(Locale.US, "CPU %.0f°C", cpuTemp));
        }
        Float gpuTemp = hottest(gpuZones);
        if (gpuTemp != null) {
            temps.add(String.format(Locale.US, "GPU %.0f°C", gpuTemp));
        }
        Float battery = batteryTemperature();
        if (battery != null) {
            temps.add(String.format(Locale.US, "Bat %.0f°C", battery));
        }
        StringBuilder text = new StringBuilder(String.join(" · ", load));
        if (!temps.isEmpty()) {
            text.append(text.length() > 0 ? "\n" : "").append(String.join(" · ", temps));
        }
        return text.toString();
    }

    /** This app's CPU time since the last call, as a share of all cores. */
    private Integer cpuPercent() {
        String stat = read(new File("/proc/self/stat"));
        if (stat == null) {
            return null;
        }
        // Fields after the command name, which is in parentheses and may contain spaces;
        // utime and stime are fields 14 and 15, in clock ticks of 1/100 s.
        String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
        long ticks;
        try {
            ticks = Long.parseLong(fields[11]) + Long.parseLong(fields[12]);
        } catch (RuntimeException e) {
            return null;
        }
        long now = SystemClock.elapsedRealtime();
        Integer percent = null;
        if (lastCpuTicks >= 0 && now > lastCpuTime) {
            double seconds = (now - lastCpuTime) / 1000.0;
            percent = (int) Math.round((ticks - lastCpuTicks) / (seconds * 100.0 * cores) * 100.0);
        }
        lastCpuTicks = ticks;
        lastCpuTime = now;
        return percent;
    }

    private static Integer gpuPercent() {
        for (String path : GPU_BUSY_PERCENT) {
            String value = read(new File(path));
            if (value != null) {
                try {
                    return Integer.parseInt(value.replace("%", "").trim());
                } catch (NumberFormatException ignored) {
                    // Try the next source.
                }
            }
        }
        // Adreno: "busy total" since the last read.
        String counters = read(new File(GPU_BUSY_COUNTERS));
        if (counters != null) {
            String[] parts = counters.trim().split("\\s+");
            try {
                long busy = Long.parseLong(parts[0]);
                long total = Long.parseLong(parts[1]);
                if (total > 0) {
                    return (int) Math.round(busy * 100.0 / total);
                }
            } catch (RuntimeException ignored) {
                // Unreadable format.
            }
        }
        return null;
    }

    private static Float hottest(List<File> zones) {
        Float hottest = null;
        for (File zone : zones) {
            Float temp = readTemperature(zone);
            if (temp != null && (hottest == null || temp > hottest)) {
                hottest = temp;
            }
        }
        return hottest;
    }

    /** Degrees Celsius; thermal zones report millidegrees, a few report degrees. */
    private static Float readTemperature(File file) {
        String value = read(file);
        if (value == null) {
            return null;
        }
        try {
            float raw = Float.parseFloat(value.trim());
            float celsius = raw > 1000 ? raw / 1000f : raw;
            // Unused zones report nonsense such as 0 or negative values.
            return celsius > 0 && celsius < 150 ? celsius : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Float batteryTemperature() {
        Intent battery = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) {
            return null;
        }
        int tenths = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        return tenths == Integer.MIN_VALUE ? null : tenths / 10f;
    }

    private static String read(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return null;
        }
    }
}
