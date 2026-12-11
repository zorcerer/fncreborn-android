package io.github.fncreborn.android;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;

/**
 * First screen: lets the user grant file access, install the game from their
 * own disc image and start it. Plain buttons, so a controller's D-pad and A
 * button work as well as touch.
 */
public class LauncherActivity extends Activity {
    private static final int REQUEST_PICK_ISO = 1;
    private static final int REQUEST_PICK_DRIVER = 2;
    private static final int REQUEST_PICK_LOSSLESS = 3;
    private static final int REQUEST_PICK_DLC = 4;
    // The values the game accepts (see FNCReborn.toml).
    private static final int[] FRAME_RATES = {30, 40, 50, 60, 120};
    private static final int[] SCALES = {1, 2};
    // Frames generated between two game frames: off, 2x, 3x.
    private static final int[] FRAME_GENERATION_MODES = {0, 1, 2};
    // lsfg-vk flow scale in percent; 70 is the default.
    private static final int[] FRAME_GENERATION_FLOWS = {70, 100, 50};
    // How many frames the game may prepare ahead of the GPU. The first entry is
    // what the game uses when the setting is absent.
    private static final int[] QUEUED_FRAMES = {2, 1, 3};
    // GPU submission: 0 = normal; otherwise also every this many draws.
    private static final int[] SUBMIT_EVERY_DRAWS = {0, 128};
    // Seconds of game audio to save as audio_dump.wav, for reports of bad sound.
    private static final int[] AUDIO_DUMP_SECONDS = {0, 30};
    // Audio device buffer in sample frames at 48 kHz; the first is the default.
    private static final int[] AUDIO_BUFFERS = {2048, 4096, 1024};
    // How the picture is scaled to the screen: present_effect and its label.
    private static final String[][] UPSCALERS = {
        {"fsr", "FSR 1 (sharp)"}, {"cas", "CAS (sharpening)"}, {"bilinear", "bilinear (soft)"},
    };

    private static final String[] READBACK_LABELS = {
        "fast", "careful", "full", "off",
    };
    private static final String[] READBACK_NOTES = {
        "Fighters and ring ropes can disappear for a moment",
        "Default",
        "Slowest",
        "Test only: clothing and skin may break",
    };
    // Mesa Turnip only: TU_DEBUG value and label. Turnip normally decides per
    // render pass whether to render in tiles or straight to memory.
    private static final String[][] TURNIP_MODES = {
        {"", "automatic"}, {"sysmem", "direct (sysmem)"}, {"gmem", "tiled (gmem)"},
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button accessButton;
    private Button installButton;
    private Button startButton;
    private Button cancelButton;
    private Button driverButton;
    private Button systemDriverButton;
    private TextView losslessStatus;
    private Button losslessRemoveButton;
    private Ui.Row frameGenerationButton;
    private Ui.Row frameGenerationModeButton;
    private Ui.Row frameGenerationFlowButton;
    private TextView dlcStatus;
    private Button dlcRemoveButton;
    private boolean dlcCopying;
    private Ui.Row frameRateButton;
    private Ui.Row resolutionButton;
    private Ui.Row queuedFramesButton;
    private Ui.Row submissionButton;
    private Ui.Row upscalerButton;
    private Ui.Row readbackButton;
    private Ui.Row profileButton;
    private Ui.Row fpsButton;
    private Ui.Row hintsButton;
    private Ui.Row touchButton;
    private Ui.Row touchVibrationButton;
    private Ui.Row audioDumpButton;
    private Ui.Row audioBufferButton;
    private Ui.Row audioDriverButton;
    private Ui.Row turnipButton;
    private ProgressBar progress;
    private IsoInstaller installer;
    private String message = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        useCarefulReadbackOnce();

        LinearLayout column = Ui.page(this);
        Ui.header(this, column, "FNC Reborn", "Fight Night Champion for Android");

        status = Ui.card(this, column);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GOLD));
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progressParams.topMargin = Ui.dp(this, 12);
        column.addView(progress, progressParams);

        startButton = Ui.button(this, column, "Start game", true, v -> startGame());
        accessButton = Ui.button(this, column, "Allow file access", false,
                v -> requestAllFilesAccess());
        installButton = Ui.button(this, column, "Select disc image (.iso)", false,
                v -> pickFile(REQUEST_PICK_ISO));
        cancelButton = Ui.button(this, column, "Cancel", false, v -> {
            if (installer != null) {
                installer.cancel.set(true);
            }
        });

        // Settings are rows that step through their values, so a controller
        // can change them with A alone.
        Ui.section(this, column, "Graphics");
        frameRateButton = Ui.row(this, column, "Frame rate limit",
                v -> cycle(GameSettings.FRAME_RATE, FRAME_RATES));
        resolutionButton = Ui.row(this, column, "Rendering resolution",
                v -> cycle(GameSettings.RESOLUTION_SCALE, SCALES));
        upscalerButton = Ui.row(this, column, "Upscaling", v -> cycleUpscaler());
        queuedFramesButton = Ui.row(this, column, "Frames queued for the GPU",
                v -> cycle(GameSettings.FRAMES_IN_FLIGHT, QUEUED_FRAMES));
        submissionButton = Ui.row(this, column, "GPU submission",
                v -> cycle(GameSettings.SUBMIT_EVERY_DRAWS, SUBMIT_EVERY_DRAWS));
        readbackButton = Ui.row(this, column, "Texture readback", v -> cycleReadback());
        fpsButton = Ui.row(this, column, "Frame rate counter", v -> {
            GameActivity.setFpsCounter(this, (GameActivity.fpsCounter(this) + 1) % 3);
            refresh();
        });
        hintsButton = Ui.row(this, column, "Performance hints", v -> {
            PerformanceHints.setEnabled(this, !PerformanceHints.enabled(this));
            refresh();
        });

        Ui.section(this, column, "Audio");
        audioDriverButton = Ui.row(this, column, "Audio output", v -> {
            GameActivity.setAudioDriver(this,
                    GameActivity.audioDriver(this).isEmpty() ? "openslES" : "");
            refresh();
        });
        audioBufferButton = Ui.row(this, column, "Audio buffer", v -> cycleAudioBuffer());

        Ui.section(this, column, "Controls");
        touchButton = Ui.row(this, column, "Touch controls", v -> {
            String mode = GameActivity.touchControls(this);
            GameActivity.setTouchControls(this, mode.equals(GameActivity.TOUCH_AUTO)
                    ? GameActivity.TOUCH_ON : mode.equals(GameActivity.TOUCH_ON)
                    ? GameActivity.TOUCH_OFF : GameActivity.TOUCH_AUTO);
            refresh();
        });
        touchVibrationButton = Ui.row(this, column, "Touch vibration", v -> {
            GameActivity.setTouchVibration(this, !GameActivity.touchVibration(this));
            refresh();
        });
        Ui.button(this, column, "Remap buttons", false,
                v -> startActivity(new Intent(this, ControlsActivity.class)));

        Ui.section(this, column, "GPU driver");
        if (GpuInfo.isMali(this)) {
            TextView maliNote = Ui.text(this, "Mali GPU: the system driver may not start the "
                    + "game. If it doesn't, install a PanVK driver with Install GPU driver "
                    + "(.zip). Performance is low on some Mali chips; the port is tuned on "
                    + "Adreno.", 14, Ui.MUTED);
            maliNote.setLineSpacing(0, 1.15f);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = Ui.dp(this, 8);
            column.addView(maliNote, params);
        }
        driverButton = Ui.button(this, column, "Install GPU driver (.zip)", false,
                v -> pickFile(REQUEST_PICK_DRIVER));
        systemDriverButton = Ui.button(this, column, "Use the system GPU driver", false, v -> {
            GpuDriver.remove(this);
            message = "";
            refresh();
        });
        turnipButton = Ui.row(this, column, "Turnip rendering", v -> {
            GpuDriver.setTurnipMode(this,
                    TURNIP_MODES[(turnipMode() + 1) % TURNIP_MODES.length][0]);
            refresh();
        });

        Ui.section(this, column, "Frame generation");
        losslessStatus = Ui.text(this, "", 14, Ui.MUTED);
        losslessStatus.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams losslessParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        losslessParams.bottomMargin = Ui.dp(this, 8);
        column.addView(losslessStatus, losslessParams);
        Ui.button(this, column, "Import Lossless.dll", false,
                v -> pickFile(REQUEST_PICK_LOSSLESS));
        frameGenerationButton = Ui.row(this, column, "Frame generation",
                v -> cycle(GameSettings.FRAME_GENERATION, FRAME_GENERATION_MODES));
        frameGenerationModeButton = Ui.row(this, column, "Frame generation mode", v -> {
            try {
                GameSettings.setFlag(this, GameSettings.FRAME_GENERATION_PERFORMANCE,
                        !GameSettings.getFlag(this, GameSettings.FRAME_GENERATION_PERFORMANCE,
                                true));
                message = "";
            } catch (IOException e) {
                message = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            refresh();
        });
        frameGenerationFlowButton = Ui.row(this, column, "Flow scale",
                v -> cycle(GameSettings.FRAME_GENERATION_FLOW, FRAME_GENERATION_FLOWS));
        losslessRemoveButton = Ui.button(this, column, "Remove Lossless.dll", false, v -> {
            FrameGeneration.remove(this);
            message = "";
            refresh();
        });

        Ui.section(this, column, "DLC");
        dlcStatus = Ui.text(this, "", 14, Ui.MUTED);
        dlcStatus.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams dlcParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlcParams.bottomMargin = Ui.dp(this, 8);
        column.addView(dlcStatus, dlcParams);
        Ui.button(this, column, "Install DLC package", false, v -> pickFile(REQUEST_PICK_DLC));
        dlcRemoveButton = Ui.button(this, column, "Remove all DLC", false, v -> {
            Dlc.removeAll(this);
            message = "";
            refresh();
        });

        Ui.section(this, column, "Diagnostics");
        audioDumpButton = Ui.row(this, column, "Record game audio",
                v -> cycle(GameSettings.AUDIO_DUMP_SECONDS, AUDIO_DUMP_SECONDS));
        profileButton = Ui.row(this, column, "Profiler", v -> {
            try {
                boolean on = !GameSettings.getFlag(this, GameSettings.PROFILE, false);
                GameSettings.setFlag(this, GameSettings.PROFILE, on);
                GameSettings.setFlag(this, GameSettings.GPU_TIMING, on);
                message = "";
            } catch (IOException e) {
                message = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            refresh();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean installing = installer != null;
        boolean access = Storage.hasAllFilesAccess();
        boolean installed = Storage.isGameInstalled(this);

        StringBuilder text = new StringBuilder();
        if (installing) {
            text.append("Installing the game files...");
        } else if (installed) {
            text.append("Ready to play.");
        } else {
            text.append("Game files not installed yet.\n\n")
                    .append("Select the disc image (.iso) of your own copy of Fight Night Champion ")
                    .append("for Xbox 360 (USA, Europe). The game files are copied into the ")
                    .append("app's private storage; about 5.5 GB is needed.");
        }
        File oldGame = Storage.oldGameFolder(this);
        if (oldGame != null && !installing) {
            text.append("\n\nAn older copy of the game files is in\n").append(oldGame)
                    .append(installed ? "\nIt is no longer used; delete it to free the space."
                                      : "\nThis version reads them from private storage, so "
                                              + "select your disc image again. Afterwards you "
                                              + "can delete the old folder.");
        }
        if (!access && !installing) {
            text.append("\n\nWithout file access, saves, settings and the log are kept in the ")
                    .append("app's own folder, which file managers cannot open.");
        }
        String driver = GpuDriver.displayName(this);
        String gpu = GpuInfo.name(this);
        if (!gpu.isEmpty()) {
            text.append("\n\nGPU: ").append(gpu);
        }
        text.append(gpu.isEmpty() ? "\n\n" : "\n").append("GPU driver: ")
                .append(driver != null ? driver : "system driver");
        if (!message.isEmpty()) {
            text.append("\n\n").append(message);
        }
        status.setText(text);

        accessButton.setVisibility(!access && !installing ? View.VISIBLE : View.GONE);
        installButton.setVisibility(!installed && !installing ? View.VISIBLE : View.GONE);
        cancelButton.setVisibility(installing ? View.VISIBLE : View.GONE);
        progress.setVisibility(installing ? View.VISIBLE : View.GONE);
        startButton.setEnabled(installed && !installing);
        int frameRate = GameSettings.get(this, GameSettings.FRAME_RATE, 30);
        frameRateButton.set(frameRate + " fps", frameRate == 30
                ? "The original, recommended"
                : "Above 30 can be buggy, and knockouts happen more often");
        int scale = GameSettings.get(this, GameSettings.RESOLUTION_SCALE, 1);
        resolutionButton.set((1280 * scale) + " x " + (720 * scale),
                scale == 1 ? "The original" : null);
        upscalerButton.set(UPSCALERS[upscaler()][1]);
        int queued = GameSettings.get(this, GameSettings.FRAMES_IN_FLIGHT, QUEUED_FRAMES[0]);
        queuedFramesButton.set(String.valueOf(queued), queued <= 1 ? "Least input lag"
                : queued == 2 ? "Default" : "Smoothest, most input lag");
        readbackButton.set(READBACK_LABELS[readback()], READBACK_NOTES[readback()]);
        boolean earlySubmission = GameSettings.get(this, GameSettings.SUBMIT_EVERY_DRAWS, 0) > 0;
        submissionButton.set(earlySubmission ? "Early (experimental)" : "Normal",
                earlySubmission
                        ? "Starts GPU work sooner. Can be faster or slower depending on the "
                                + "phone, and might break graphics; switch back if it does"
                        : null);
        int fpsCounter = GameActivity.fpsCounter(this);
        fpsButton.set(fpsCounter == GameActivity.FPS_STATS ? "With CPU, GPU and temperatures"
                : fpsCounter == GameActivity.FPS_ONLY ? "On" : "Off",
                fpsCounter == GameActivity.FPS_STATS ? "What the phone lets the app read" : null);
        touchVibrationButton.set(GameActivity.touchVibration(this) ? "On" : "Off",
                "A short buzz when you press a touch button");
        hintsButton.set(PerformanceHints.enabled(this) ? "On" : "Off",
                "Asks Android for higher clocks when frames run late");
        String touch = GameActivity.touchControls(this);
        touchButton.set(touch.equals(GameActivity.TOUCH_AUTO) ? "Auto"
                        : touch.equals(GameActivity.TOUCH_ON) ? "On" : "Off",
                touch.equals(GameActivity.TOUCH_AUTO)
                        ? "Shown when no controller is connected; hidden once one is used"
                        : touch.equals(GameActivity.TOUCH_ON) ? "Always shown" : null);
        audioDriverButton.set(GameActivity.audioDriver(this).isEmpty() ? "AAudio" : "OpenSL ES",
                GameActivity.audioDriver(this).isEmpty() ? "Default" : null);
        int audioBuffer = GameSettings.get(this, GameSettings.AUDIO_BUFFER, AUDIO_BUFFERS[0]);
        audioBufferButton.set(Math.round(audioBuffer / 48.0) + " ms",
                audioBuffer == AUDIO_BUFFERS[0] ? "Default"
                        : audioBuffer > AUDIO_BUFFERS[0] ? "More delay" : "Least delay");
        turnipButton.set(TURNIP_MODES[turnipMode()][1], "Only for a Mesa Turnip driver");
        int dump = GameSettings.get(this, GameSettings.AUDIO_DUMP_SECONDS, 0);
        audioDumpButton.set(dump > 0 ? "First " + dump + " s" : "Off",
                dump > 0 ? "Saved as audio_dump.wav in the FNCReborn folder" : null);
        profileButton.set(GameSettings.getFlag(this, GameSettings.PROFILE, false) ? "On" : "Off",
                "Writes timings to FNCReborn.log");
        for (View row : new View[] {frameRateButton, resolutionButton, upscalerButton,
                queuedFramesButton, submissionButton, readbackButton, fpsButton, hintsButton,
                touchButton, touchVibrationButton, audioDriverButton, frameGenerationButton,
                frameGenerationModeButton, frameGenerationFlowButton,
                audioBufferButton, turnipButton, audioDumpButton, profileButton}) {
            row.setEnabled(!installing);
        }
        boolean lossless = FrameGeneration.hasDll(this);
        losslessStatus.setText(lossless
                ? "Lossless.dll imported. Frame generation shows extra frames between the "
                        + "game's own, with about a frame of extra input lag. Experimental; it "
                        + "needs GPU headroom, so it can make slower phones worse."
                : "Frame generation uses Lossless Scaling's algorithm (lsfg-vk). Import "
                        + "Lossless.dll from your own copy of Lossless Scaling (Steam); "
                        + "FNC Reborn doesn't include it.");
        int generated = GameSettings.get(this, GameSettings.FRAME_GENERATION, 0);
        int gameFps = GameSettings.get(this, GameSettings.FRAME_RATE, 30);
        frameGenerationButton.set(generated <= 0 ? "Off"
                        : (generated + 1) + "x (" + (gameFps * (generated + 1)) + " fps)",
                generated > 0 ? "The display is asked for " + (gameFps * (generated + 1))
                        + " Hz" : null);
        frameGenerationButton.setVisibility(lossless ? View.VISIBLE : View.GONE);
        boolean performance =
                GameSettings.getFlag(this, GameSettings.FRAME_GENERATION_PERFORMANCE, true);
        frameGenerationModeButton.set(performance ? "Performance" : "Quality",
                performance ? "Lighter; more artifacts" : "Fewer artifacts; more GPU work");
        int flow = GameSettings.get(this, GameSettings.FRAME_GENERATION_FLOW, 70);
        frameGenerationFlowButton.set(flow + "%",
                "Higher follows fast and blurred motion better; more GPU work");
        boolean frameGenerationOn = lossless
                && GameSettings.get(this, GameSettings.FRAME_GENERATION, 0) > 0;
        frameGenerationModeButton.setVisibility(frameGenerationOn ? View.VISIBLE : View.GONE);
        frameGenerationFlowButton.setVisibility(frameGenerationOn ? View.VISIBLE : View.GONE);
        losslessRemoveButton.setVisibility(lossless && !installing ? View.VISIBLE : View.GONE);
        java.util.List<String> dlc = Dlc.installed(this);
        int[] dlcQueue = Dlc.pendingAndFailed(this);
        StringBuilder dlcText = new StringBuilder();
        if (dlcCopying) {
            dlcText.append("Copying the package…");
        } else if (dlc.isEmpty() && dlcQueue[0] == 0) {
            dlcText.append("Install DLC from your own Xbox 360 content packages (LIVE or PIRS "
                    + "files). FNC Reborn doesn't include or download DLC.");
        } else {
            for (String name : dlc) {
                dlcText.append(dlcText.length() > 0 ? "\n" : "").append("• ").append(name);
            }
            if (dlcQueue[0] > 0) {
                dlcText.append(dlcText.length() > 0 ? "\n" : "").append(dlcQueue[0])
                        .append(dlcQueue[0] == 1 ? " package" : " packages")
                        .append(" installed at the next game start");
            }
        }
        if (dlcQueue[1] > 0) {
            dlcText.append("\n").append(dlcQueue[1])
                    .append(dlcQueue[1] == 1 ? " package" : " packages")
                    .append(" could not be installed (see FNCReborn.log)");
        }
        dlcStatus.setText(dlcText);
        dlcRemoveButton.setVisibility(!dlc.isEmpty() || dlcQueue[0] > 0 || dlcQueue[1] > 0
                ? View.VISIBLE : View.GONE);
        driverButton.setVisibility(!installing ? View.VISIBLE : View.GONE);
        systemDriverButton.setVisibility(!installing && driver != null ? View.VISIBLE : View.GONE);
        if (installed && !installing) {
            startButton.requestFocus();
        }
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(intent);
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    private void pickFile(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, request);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQUEST_PICK_DLC) {
            final Uri dlcPackage = data.getData();
            dlcCopying = true;
            message = "";
            refresh();
            new Thread(() -> {
                String result = "DLC package added; it's installed when the game next starts.";
                try {
                    Dlc.queue(this, dlcPackage);
                } catch (IOException | RuntimeException e) {
                    result = e.getMessage() != null ? e.getMessage() : e.toString();
                }
                final String done = result;
                handler.post(() -> {
                    dlcCopying = false;
                    message = done;
                    refresh();
                });
            }, "DlcCopy").start();
            return;
        }
        if (requestCode == REQUEST_PICK_DRIVER) {
            installDriver(data.getData());
            return;
        }
        if (requestCode == REQUEST_PICK_LOSSLESS) {
            try {
                FrameGeneration.importDll(this, data.getData());
                message = "Lossless.dll imported.";
            } catch (IOException e) {
                message = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            refresh();
            return;
        }
        if (requestCode != REQUEST_PICK_ISO) {
            return;
        }
        final Uri iso = data.getData();
        final File game = Storage.gameFolder(this);
        final IsoInstaller running = new IsoInstaller();
        installer = running;
        message = "";
        refresh();
        updateProgress(running);

        new Thread(() -> {
            String error = "";
            try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(iso, "r")) {
                if (descriptor == null) {
                    throw new IOException("Could not open the selected file.");
                }
                Storage.prepare(this);
                try (FileInputStream stream = new FileInputStream(descriptor.getFileDescriptor());
                        FileChannel channel = stream.getChannel()) {
                    running.install(channel, game);
                }
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final String result = error;
            handler.post(() -> {
                installer = null;
                message = result;
                refresh();
            });
        }, "IsoInstaller").start();
    }

    /** Moves a setting on to the next of its allowed values. */
    private void cycle(String key, int[] values) {
        int current = GameSettings.get(this, key, values[0]);
        int next = values[0];
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) {
                next = values[(i + 1) % values.length];
            }
        }
        try {
            GameSettings.set(this, key, next);
            message = "";
        } catch (IOException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
        }
        refresh();
    }

    /** Index into UPSCALERS of the current setting; bilinear when it is not set. */
    private int upscaler() {
        String effect = GameSettings.getText(this, GameSettings.PRESENT_EFFECT);
        for (int i = 0; i < UPSCALERS.length; i++) {
            if (UPSCALERS[i][0].equals(effect)) {
                return i;
            }
        }
        return UPSCALERS.length - 1;
    }

    /**
     * Next audio buffer size. The game only queues audio_maxqframes frames of
     * 256 samples; a device buffer larger than that queue is half silence and
     * slows the sound, and with it the cutscenes, which follow the sound. So
     * the queue is set to twice the buffer.
     */
    private void cycleAudioBuffer() {
        cycle(GameSettings.AUDIO_BUFFER, AUDIO_BUFFERS);
        int buffer = GameSettings.get(this, GameSettings.AUDIO_BUFFER, AUDIO_BUFFERS[0]);
        try {
            GameSettings.set(this, GameSettings.AUDIO_QUEUE, Math.min(64, Math.max(8, buffer / 128)));
        } catch (IOException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
            refresh();
        }
    }

    private void cycleUpscaler() {
        try {
            GameSettings.setText(this, GameSettings.PRESENT_EFFECT,
                    UPSCALERS[(upscaler() + 1) % UPSCALERS.length][0]);
            message = "";
        } catch (IOException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
        }
        refresh();
    }

    /**
     * How results the game draws on the GPU get back to its CPU side (clothing,
     * skin): 0 skips the ones repeated every frame, 1 copies those a frame
     * late, 2 copies everything at once. Slower with each step.
     */
    private int readback() {
        String mode = GameSettings.getText(this, GameSettings.READBACK);
        if (mode.equals("none")) {
            return 3;
        }
        if (!mode.equals("smart")) {
            return 2;
        }
        return GameSettings.getFlag(this, GameSettings.READBACK_SKIP, false) ? 0 : 1;
    }

    /**
     * Up to 1.0.0 the settings file started with "fast" readback, which skips
     * copies the game sometimes needs: fighters and the ring ropes could vanish
     * for a moment. Switches an existing "fast" setting to "careful" once; a
     * user who picks "fast" again afterwards keeps it.
     */
    private void useCarefulReadbackOnce() {
        android.content.SharedPreferences prefs = getSharedPreferences("ui", MODE_PRIVATE);
        if (prefs.getBoolean("readback_careful_default", false)) {
            return;
        }
        try {
            if (Storage.isGameInstalled(this) || new File(Storage.home(this), "FNCReborn.toml").isFile()) {
                if (readback() == 0) {
                    GameSettings.setFlag(this, GameSettings.READBACK_SKIP, false);
                }
            }
            prefs.edit().putBoolean("readback_careful_default", true).apply();
        } catch (IOException e) {
            // Tried again on the next start.
        }
    }

    private void cycleReadback() {
        int next = (readback() + 1) % READBACK_LABELS.length;
        try {
            GameSettings.setText(this, GameSettings.READBACK,
                    next == 3 ? "none" : next == 2 ? "full" : "smart");
            GameSettings.setFlag(this, GameSettings.READBACK_SKIP, next == 0);
            message = "";
        } catch (IOException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
        }
        refresh();
    }

    private int turnipMode() {
        String mode = GpuDriver.turnipMode(this);
        for (int i = 0; i < TURNIP_MODES.length; i++) {
            if (TURNIP_MODES[i][0].equals(mode)) {
                return i;
            }
        }
        return 0;
    }

    private void installDriver(Uri zip) {
        try (InputStream in = getContentResolver().openInputStream(zip)) {
            if (in == null) {
                throw new IOException("Could not open the selected file.");
            }
            GpuDriver.install(this, in);
            message = "";
        } catch (IOException | RuntimeException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
        }
        refresh();
    }

    private void updateProgress(IsoInstaller running) {
        if (installer != running) {
            return;
        }
        long total = running.bytesTotal.get();
        long done = running.bytesDone.get();
        progress.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
        if (total > 0) {
            status.setText("Installing the game files... " + (done >> 20) + " of " + (total >> 20)
                    + " MB");
        }
        handler.postDelayed(() -> updateProgress(running), 250);
    }

    private void startGame() {
        try {
            Storage.prepare(this);
            // The profiler switch covers the GPU timer as well, also in a
            // settings file written before there was one.
            if (GameSettings.getFlag(this, GameSettings.PROFILE, false)
                    != GameSettings.getFlag(this, GameSettings.GPU_TIMING, false)) {
                GameSettings.setFlag(this, GameSettings.GPU_TIMING,
                        GameSettings.getFlag(this, GameSettings.PROFILE, false));
            }
        } catch (IOException e) {
            message = e.getMessage() != null ? e.getMessage() : e.toString();
            refresh();
            return;
        }
        startActivity(new Intent(this, GameActivity.class));
    }
}
