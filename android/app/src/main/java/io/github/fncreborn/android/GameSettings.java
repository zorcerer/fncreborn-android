package io.github.fncreborn.android;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads and changes single values in FNCReborn.toml, the file the game itself
 * reads its settings from. Everything else in the file, including comments and
 * settings changed by hand, is left as it is.
 */
final class GameSettings {
    static final String FRAME_RATE = "fnc_frame_rate";
    static final String RESOLUTION_SCALE = "resolution_scale";
    static final String FRAME_GENERATION = "fnc_frame_generation";
    static final String FRAME_GENERATION_PERFORMANCE = "fnc_frame_generation_performance";
    static final String FRAME_GENERATION_FLOW = "fnc_frame_generation_flow_scale";
    static final String FRAMES_IN_FLIGHT = "vulkan_frames_in_flight";
    static final String SUBMIT_EVERY_DRAWS = "fnc_submit_every_draws";
    static final String BUTTON_MAP = "pad_button_map";
    static final String PRESENT_EFFECT = "present_effect";
    static final String READBACK = "readback_resolve";
    static final String READBACK_SKIP = "readback_resolve_smart_skip_steady";
    static final String PROFILE = "fnc_profile";
    static final String AUDIO_DUMP_SECONDS = "audio_dump_seconds";
    static final String AUDIO_BUFFER = "audio_device_sample_frames";
    static final String AUDIO_QUEUE = "audio_maxqframes";
    static final String GPU_TIMING = "vulkan_gpu_timing";

    private GameSettings() {}

    private static File file(Context context) {
        return new File(Storage.home(context), "FNCReborn.toml");
    }

    private static Pattern line(String key) {
        return Pattern.compile("(?m)^(" + Pattern.quote(key) + "\\s*=\\s*)(-?\\d+)");
    }

    /** The whole-number value of key, or fallback when the file or the key is missing. */
    static int get(Context context, String key, int fallback) {
        try {
            String text = new String(Files.readAllBytes(file(context).toPath()), StandardCharsets.UTF_8);
            Matcher matcher = line(key).matcher(text);
            return matcher.find() ? Integer.parseInt(matcher.group(2)) : fallback;
        } catch (IOException | NumberFormatException e) {
            return fallback;
        }
    }

    private static Pattern textLine(String key) {
        return Pattern.compile("(?m)^(" + Pattern.quote(key) + "\\s*=\\s*)\"([^\"\n]*)\"");
    }

    /** The text value of key, or an empty string when the file or the key is missing. */
    static String getText(Context context, String key) {
        try {
            String text = new String(Files.readAllBytes(file(context).toPath()), StandardCharsets.UTF_8);
            Matcher matcher = textLine(key).matcher(text);
            return matcher.find() ? matcher.group(2) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** Sets key to a text value (which must not contain quotes or line breaks). */
    static void setText(Context context, String key, String value) throws IOException {
        Storage.prepare(context);
        File file = file(context);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = textLine(key).matcher(text);
        if (matcher.find()) {
            text = matcher.replaceFirst(
                    Matcher.quoteReplacement(matcher.group(1) + "\"" + value + "\""));
        } else {
            text += (text.endsWith("\n") ? "" : "\n") + key + " = \"" + value + "\"\n";
        }
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    /** Sets key to value, creating the settings file from the template first if needed. */
    static void set(Context context, String key, int value) throws IOException {
        Storage.prepare(context);
        File file = file(context);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = line(key).matcher(text);
        if (matcher.find()) {
            text = matcher.replaceFirst(Matcher.quoteReplacement(matcher.group(1) + value));
        } else {
            text += (text.endsWith("\n") ? "" : "\n") + key + " = " + value + "\n";
        }
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static Pattern flagLine(String key) {
        return Pattern.compile("(?m)^(" + Pattern.quote(key) + "\\s*=\\s*)(true|false)");
    }

    /** The true/false value of key, or fallback when the file or the key is missing. */
    static boolean getFlag(Context context, String key, boolean fallback) {
        try {
            String text = new String(Files.readAllBytes(file(context).toPath()), StandardCharsets.UTF_8);
            Matcher matcher = flagLine(key).matcher(text);
            return matcher.find() ? matcher.group(2).equals("true") : fallback;
        } catch (IOException e) {
            return fallback;
        }
    }

    /** Sets key to true or false. */
    static void setFlag(Context context, String key, boolean value) throws IOException {
        Storage.prepare(context);
        File file = file(context);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = flagLine(key).matcher(text);
        if (matcher.find()) {
            text = matcher.replaceFirst(Matcher.quoteReplacement(matcher.group(1) + value));
        } else {
            text += (text.endsWith("\n") ? "" : "\n") + key + " = " + value + "\n";
        }
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
}
