package io.github.fncreborn.android;

import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;

import java.io.File;

/** Runs the game: SDL's activity with this port's native libraries. */
public class GameActivity extends SDLActivity {
    private static final long FPS_INTERVAL_MS = 500;
    private static final long TOUCH_ATTACH_RETRY_MS = 250;

    /** Frames the game has presented so far, or -1 before its renderer is up (libmain.so). */
    private static native long nativeSwapCount();

    /** Writes the profile in recording builds (FNC_PGO=generate); a no-op otherwise. */
    private static native void nativeWriteProfile();

    /** Connects the touch controls' virtual pad; false until the game's input is up. */
    private static native boolean nativeTouchPadAttach();

    /** Sets the virtual pad: buttons in SDL_GamepadButton order, sticks -1 to 1. */
    private static native void nativeTouchPadSet(int buttons, float leftX, float leftY,
            float rightX, float rightY, float leftTrigger, float rightTrigger);

    /** Touch controls setting: shown when no controller is connected, always, or never. */
    static final String TOUCH_AUTO = "auto", TOUCH_ON = "on", TOUCH_OFF = "off";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private PerformanceHints performanceHints;
    private TextView fpsView;
    private DeviceStats deviceStats;
    private long fpsLastCount = -1;
    private long fpsLastTime;
    private TouchControls touchControls;

    // Frame rate counter: off, the frame rate, or the frame rate with CPU and
    // GPU load and temperatures.
    static final int FPS_OFF = 0;
    static final int FPS_ONLY = 1;
    static final int FPS_STATS = 2;

    static int fpsCounter(Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        // Earlier versions only had an on/off switch.
        return prefs.getInt("fps_counter", prefs.getBoolean("show_fps", false) ? FPS_ONLY : FPS_OFF);
    }

    static void setFpsCounter(Context context, int mode) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                .putInt("fps_counter", mode).apply();
    }

    /** SDL's Android audio driver: "" for SDL's choice (AAudio) or "openslES". */
    static String audioDriver(Context context) {
        return context.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("audio_driver", "");
    }

    static void setAudioDriver(Context context, String driver) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                .putString("audio_driver", driver).apply();
    }

    static String touchControls(Context context) {
        return context.getSharedPreferences("ui", Context.MODE_PRIVATE)
                .getString("touch_controls", TOUCH_AUTO);
    }

    static void setTouchControls(Context context, String mode) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                .putString("touch_controls", mode).apply();
    }

    /** Whether a press on the touch controls gives a short vibration. */
    static boolean touchVibration(Context context) {
        return context.getSharedPreferences("ui", Context.MODE_PRIVATE)
                .getBoolean("touch_vibration", true);
    }

    static void setTouchVibration(Context context, boolean on) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                .putBoolean("touch_vibration", on).apply();
    }

    /** Whether a physical controller (built in or connected) is present. */
    static boolean controllerConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && !device.isVirtual()
                    && (device.getSources() & InputDevice.SOURCE_GAMEPAD)
                            == InputDevice.SOURCE_GAMEPAD) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // The native side reads FNC_HOME to find the game files, saves and
        // settings; it has to be set before SDL starts the game's thread.
        try {
            Os.setenv("FNC_HOME", Storage.home(this).getAbsolutePath(), true);
            Os.setenv("FNC_GAME", Storage.gameFolder(this).getAbsolutePath(), true);
            // The player's own Lossless.dll for frame generation (lsfg-vk).
            if (FrameGeneration.hasDll(this)) {
                Os.setenv("LSFG_DLL_PATH_UNIX", FrameGeneration.dll(this).getAbsolutePath(), true);
            } else {
                Os.unsetenv("LSFG_DLL_PATH_UNIX");
            }
            // Written as the first [FNC-APP] line of FNCReborn.log.
            Os.setenv("FNC_APP_INFO", appInfo(), true);
            // A custom Vulkan driver installed from the launcher: the runtime
            // hands these to libadrenotools when it opens Vulkan.
            File driver = GpuDriver.library(this);
            if (driver != null) {
                Os.setenv("REX_VULKAN_DRIVER_DIR", driver.getParent() + "/", true);
                Os.setenv("REX_VULKAN_DRIVER_NAME", driver.getName(), true);
                Os.setenv("REX_VULKAN_DRIVER_HOOK_DIR",
                        getApplicationInfo().nativeLibraryDir + "/", true);
                Os.setenv("REX_VULKAN_DRIVER_TMP_DIR", getCodeCacheDir().getAbsolutePath() + "/",
                        true);
            }
            // SDL reads its audio driver from the environment when the game
            // opens audio. Unset, it picks AAudio.
            String audio = audioDriver(this);
            if (audio.isEmpty()) {
                Os.unsetenv("SDL_AUDIO_DRIVER");
            } else {
                Os.setenv("SDL_AUDIO_DRIVER", audio, true);
            }
            // Mesa drivers (Turnip, PanVK) keep compiled shaders on disk only
            // when given a folder: Android has no default one for them. The
            // system drivers ignore these.
            File shaderCache = new File(getCacheDir(), "mesa_shader_cache");
            Os.setenv("MESA_SHADER_CACHE_DIR", shaderCache.getAbsolutePath(), true);
            Os.setenv("MESA_SHADER_CACHE_MAX_SIZE", "512M", true);
            String turnip = GpuDriver.turnipMode(this);
            if (!turnip.isEmpty()) {
                Os.setenv("TU_DEBUG", turnip, true);
            }
        } catch (ErrnoException e) {
            Log.e("FNCReborn", "Could not pass settings to the game", e);
        }
        super.onCreate(savedInstanceState);
        requestFrameGenerationRefreshRate();
        if (PerformanceHints.enabled(this)) {
            performanceHints = PerformanceHints.create(this,
                    GameSettings.get(this, GameSettings.FRAME_RATE, 30), GameActivity::swapCount);
        }
        String touch = touchControls(this);
        if (touch.equals(TOUCH_ON) || (touch.equals(TOUCH_AUTO) && !controllerConnected())) {
            addTouchControls();
        }
        if (fpsCounter(this) != FPS_OFF) {
            if (fpsCounter(this) == FPS_STATS) {
                deviceStats = new DeviceStats(this);
            }
            addFpsView();
        }
    }

    private void addTouchControls() {
        touchControls = new TouchControls(this, touchVibration(this), (buttons, leftX, leftY, rightX, rightY,
                leftTrigger, rightTrigger) -> {
            try {
                nativeTouchPadSet(buttons, leftX, leftY, rightX, rightY, leftTrigger,
                        rightTrigger);
            } catch (UnsatisfiedLinkError e) {
                // The game library is not loaded yet.
            }
        });
        addContentView(touchControls, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        handler.post(this::attachTouchPad);
    }

    // The virtual pad can only be connected once the game has started SDL's
    // gamepad support, a moment after the activity is up.
    private void attachTouchPad() {
        if (touchControls == null) {
            return;
        }
        boolean attached;
        try {
            attached = nativeTouchPadAttach();
        } catch (UnsatisfiedLinkError e) {
            attached = false;
        }
        if (!attached) {
            handler.postDelayed(this::attachTouchPad, TOUCH_ATTACH_RETRY_MS);
        }
    }

    // In Auto mode the overlay steps aside once a controller is used. The pad
    // stays connected and idle, so the game does not see a disconnect.
    private void hideTouchControlsForController(InputDevice device) {
        if (touchControls == null || touchControls.getVisibility() != View.VISIBLE
                || device == null || device.isVirtual()
                || (device.getSources() & InputDevice.SOURCE_GAMEPAD)
                        != InputDevice.SOURCE_GAMEPAD
                || !touchControls(this).equals(TOUCH_AUTO)) {
            return;
        }
        touchControls.setVisibility(View.GONE);
        try {
            nativeTouchPadSet(0, 0, 0, 0, 0, 0, 0);
        } catch (UnsatisfiedLinkError e) {
            // Nothing to release.
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        hideTouchControlsForController(event.getDevice());
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        hideTouchControlsForController(event.getDevice());
        return super.dispatchGenericMotionEvent(event);
    }

    // A view of the app's window above the game's surface: the system puts it
    // on screen, the game's renderer never sees it.
    private void addFpsView() {
        fpsView = new TextView(this);
        fpsView.setTextColor(Color.WHITE);
        fpsView.setShadowLayer(4, 1, 1, Color.BLACK);
        // Smaller with the extra lines of stats.
        fpsView.setTextSize(deviceStats != null ? 14 : 18);
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        fpsView.setPadding(pad, pad / 2, pad, pad / 2);
        addContentView(fpsView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
        handler.postDelayed(this::updateFps, FPS_INTERVAL_MS);
    }

    private void updateFps() {
        if (fpsView == null) {
            return;
        }
        long count;
        try {
            count = nativeSwapCount();
        } catch (UnsatisfiedLinkError e) {
            // The game library is not loaded (yet): try again later.
            count = -1;
        }
        long now = SystemClock.elapsedRealtime();
        if (count >= 0 && fpsLastCount >= 0 && now > fpsLastTime) {
            String fps = String.valueOf(Math.round((count - fpsLastCount) * 1000.0
                    / (now - fpsLastTime)));
            String stats = deviceStats != null ? deviceStats.text() : "";
            fpsView.setText(stats.isEmpty() ? fps : fps + " fps\n" + stats);
        }
        fpsLastCount = count;
        fpsLastTime = now;
        handler.postDelayed(this::updateFps, FPS_INTERVAL_MS);
    }

    /**
     * With frame generation on, the presenter shows the generated and the game
     * frame a display refresh apart, so the display should refresh at
     * (generated + 1) x the game's frame rate: 60 Hz for 2x at 30 fps.
     */
    private void requestFrameGenerationRefreshRate() {
        int generated = GameSettings.get(this, GameSettings.FRAME_GENERATION, 0);
        if (generated <= 0 || !FrameGeneration.hasDll(this)) {
            return;
        }
        float rate = GameSettings.get(this, GameSettings.FRAME_RATE, 30) * (generated + 1);
        android.view.WindowManager.LayoutParams params = getWindow().getAttributes();
        params.preferredRefreshRate = rate;
        getWindow().setAttributes(params);
        Log.i("FNCReborn", "Frame generation: display refresh rate " + rate + " Hz requested");
    }

    /** App version, device, chip, Android version, GPU and GPU driver, for the log. */
    private String appInfo() {
        String version;
        try {
            android.content.pm.PackageInfo info =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            version = info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            version = "?";
        }
        String driver = GpuDriver.displayName(this);
        return "FNC Reborn Android " + version
                + " | " + Build.MANUFACTURER + " " + Build.MODEL
                + " | " + Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL
                + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + " | GPU " + GpuInfo.name(this)
                + " | driver " + (driver != null ? driver : "system");
    }

    /** nativeSwapCount, or -1 while the game library is not loaded. */
    private static long swapCount() {
        try {
            return nativeSwapCount();
        } catch (UnsatisfiedLinkError e) {
            return -1;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (performanceHints != null) {
            performanceHints.start();
        }
    }

    @Override
    protected void onPause() {
        if (performanceHints != null) {
            performanceHints.stop();
        }
        try {
            nativeWriteProfile();
        } catch (UnsatisfiedLinkError e) {
            // The game library is not loaded.
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (performanceHints != null) {
            performanceHints.close();
            performanceHints = null;
        }
        fpsView = null;
        touchControls = null;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    protected String[] getLibraries() {
        // SDL is linked into the runtime library, which therefore also carries
        // the JNI entry points SDL's Java classes call.
        return new String[] {"c++_shared", "rexruntime", "main"};
    }
}
