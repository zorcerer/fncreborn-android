package io.github.fncreborn.android;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The player's own DLC packages (Xbox 360 LIVE/PIRS files). FNC Reborn never
 * includes or downloads DLC. A picked package is copied into the FNCReborn/dlc
 * folder; the game unpacks it at its next start (src/fnc_dlc.cpp) into the
 * content folder the game reads.
 */
final class Dlc {
    private Dlc() {}

    private static final String CONTENT = "user/0000000000000000/45410915";

    static File pendingFolder(Context context) {
        return new File(Storage.home(context), "dlc");
    }

    private static File packagesFolder(Context context) {
        return new File(Storage.home(context), CONTENT + "/00000002");
    }

    private static File headersFolder(Context context) {
        return new File(Storage.home(context), CONTENT + "/Headers/00000002");
    }

    /** Copies a picked package into the dlc folder, keeping its file name. */
    static void queue(Context context, Uri uri) throws IOException {
        String name = displayName(context, uri);
        if (name == null || name.isEmpty() || name.contains("/")) {
            throw new IOException("Could not read the file's name.");
        }
        Storage.prepare(context);
        File folder = pendingFolder(context);
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Could not create " + folder + ".");
        }
        File partial = new File(folder, name + ".partial");
        try (InputStream in = context.getContentResolver().openInputStream(uri);
                OutputStream out = new FileOutputStream(partial)) {
            if (in == null) {
                throw new IOException("Could not open the selected file.");
            }
            byte[] buffer = new byte[1 << 20];
            int read;
            boolean first = true;
            while ((read = in.read(buffer)) > 0) {
                if (first) {
                    // Xbox 360 content packages start with "LIVE", "PIRS" or "CON ".
                    String magic = read >= 4
                            ? new String(buffer, 0, 4, StandardCharsets.US_ASCII) : "";
                    if (!magic.equals("LIVE") && !magic.equals("PIRS")
                            && !magic.equals("CON ")) {
                        throw new IOException("That file is not an Xbox 360 content package "
                                + "(LIVE or PIRS file).");
                    }
                    first = false;
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            partial.delete();
            throw e;
        }
        if (!partial.renameTo(new File(folder, name))) {
            partial.delete();
            throw new IOException("Could not save the package.");
        }
    }

    /** Display names of the installed packages, from their header files. */
    static List<String> installed(Context context) {
        List<String> names = new ArrayList<>();
        File[] headers = headersFolder(context).listFiles();
        if (headers == null) {
            return names;
        }
        for (File header : headers) {
            if (!header.getName().endsWith(".header")) {
                continue;
            }
            names.add(headerDisplayName(header));
        }
        return names;
    }

    /** Packages waiting for the next game start, and ones the game could not install. */
    static int[] pendingAndFailed(Context context) {
        int pending = 0;
        int failed = 0;
        File[] files = pendingFolder(context).listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".not-installed")) {
                    failed++;
                } else if (file.isFile() && !file.getName().endsWith(".partial")) {
                    pending++;
                }
            }
        }
        return new int[] {pending, failed};
    }

    /** Removes every installed package and anything still waiting. */
    static void removeAll(Context context) {
        deleteTree(packagesFolder(context));
        deleteTree(headersFolder(context));
        deleteTree(pendingFolder(context));
    }

    // The header starts with the device ID and content type (4 bytes each),
    // then the display name as 128 big-endian UTF-16 characters.
    private static String headerDisplayName(File header) {
        String fallback = header.getName().substring(0, header.getName().length() - 7);
        try {
            byte[] bytes = Files.readAllBytes(header.toPath());
            if (bytes.length < 8 + 256) {
                return fallback;
            }
            String name = new String(bytes, 8, 256, StandardCharsets.UTF_16BE);
            int end = name.indexOf('\0');
            name = (end >= 0 ? name.substring(0, end) : name).trim();
            return name.isEmpty() ? fallback : name;
        } catch (IOException e) {
            return fallback;
        }
    }

    private static String displayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        }
        return uri.getLastPathSegment();
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }
}
