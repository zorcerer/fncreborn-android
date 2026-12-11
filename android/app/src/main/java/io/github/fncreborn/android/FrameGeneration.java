package io.github.fncreborn.android;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The player's own Lossless.dll (from Lossless Scaling on Steam), which frame
 * generation (lsfg-vk) reads its shaders from. FNC Reborn never ships or
 * downloads it: the player imports their copy, kept in the app's private
 * storage.
 */
final class FrameGeneration {
    private FrameGeneration() {}

    // Lossless.dll is a few megabytes; anything far larger is the wrong file.
    private static final long MAX_DLL_BYTES = 256L << 20;

    static File dll(Context context) {
        return new File(new File(context.getFilesDir(), "lsfg"), "Lossless.dll");
    }

    static boolean hasDll(Context context) {
        return dll(context).isFile();
    }

    /** Copies the picked file in place of any earlier copy. */
    static void importDll(Context context, Uri uri) throws IOException {
        File target = dll(context);
        File folder = target.getParentFile();
        if (folder != null && !folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Could not create " + folder + ".");
        }
        File partial = new File(folder, "Lossless.dll.partial");
        long total = 0;
        try (InputStream in = context.getContentResolver().openInputStream(uri);
                OutputStream out = new FileOutputStream(partial)) {
            if (in == null) {
                throw new IOException("Could not open the selected file.");
            }
            byte[] buffer = new byte[1 << 16];
            int read;
            boolean first = true;
            while ((read = in.read(buffer)) > 0) {
                // Windows DLLs start with "MZ".
                if (first && (read < 2 || buffer[0] != 'M' || buffer[1] != 'Z')) {
                    throw new IOException("That file is not a Windows DLL. Pick Lossless.dll "
                            + "from your Lossless Scaling folder.");
                }
                first = false;
                total += read;
                if (total > MAX_DLL_BYTES) {
                    throw new IOException("That file is too large to be Lossless.dll.");
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            partial.delete();
            throw e;
        }
        if (!partial.renameTo(target)) {
            partial.delete();
            throw new IOException("Could not save Lossless.dll.");
        }
    }

    static void remove(Context context) {
        dll(context).delete();
    }
}
