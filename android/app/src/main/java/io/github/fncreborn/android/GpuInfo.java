package io.github.fncreborn.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;

/**
 * The device's GPU name, for example "Adreno (TM) 740" or "Mali-G615 MC6", as
 * the system's OpenGL ES driver reports it. Read once from a small off-screen
 * context and kept until the next system update.
 */
final class GpuInfo {
    private GpuInfo() {}

    /** The GPU name, or an empty string when it can't be read. */
    static String name(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        if (Build.FINGERPRINT.equals(prefs.getString("gpu_fingerprint", null))) {
            return prefs.getString("gpu_name", "");
        }
        String name = query();
        prefs.edit().putString("gpu_fingerprint", Build.FINGERPRINT)
                .putString("gpu_name", name).apply();
        return name;
    }

    /** Arm Mali (and Immortalis) GPUs, where the system driver may not run the game. */
    static boolean isMali(Context context) {
        String name = name(context);
        return name.contains("Mali") || name.contains("Immortalis");
    }

    private static String query() {
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, null, 0, null, 0)) {
            return "";
        }
        EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            int[] configAttributes = {
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, 1, count, 0)
                    || count[0] == 0) {
                return "";
            }
            eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                return "";
            }
            String renderer = GLES20.glGetString(GLES20.GL_RENDERER);
            return renderer != null ? renderer.trim() : "";
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, surface);
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, eglContext);
            }
            EGL14.eglTerminate(display);
        }
    }
}
