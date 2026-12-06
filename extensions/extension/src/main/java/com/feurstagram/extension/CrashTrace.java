package com.feurstagram.extension;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * Diagnostic for crashes that have no log on the phone. Keeps the stack trace of the last
 * uncaught exception in the app's private files and, on the next launch, copies it to the
 * clipboard so it can be pasted into a message. Remove once the Notes creation crash is fixed.
 */
public final class CrashTrace {

    private static final String FILE = "feurstagram_last_crash.txt";
    private static final int MAX_BYTES = 64 * 1024;

    private static boolean installed;

    private CrashTrace() {}

    /** Main thread, once per process. Never throws. */
    public static void install(Context context) {
        if (context == null || installed) return;
        installed = true;
        try {
            final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    write(app, thread, error);
                } catch (Throwable ignored) {
                    // Never hide the original crash.
                }
                if (previous != null) previous.uncaughtException(thread, error);
            });
            copyPrevious(app);
        } catch (Throwable ignored) {
            // The app works the same without it.
        }
    }

    private static void write(Context context, Thread thread, Throwable error) throws Exception {
        StringWriter text = new StringWriter();
        PrintWriter out = new PrintWriter(text);
        out.println("thread: " + (thread != null ? thread.getName() : "?"));
        out.println("time: " + System.currentTimeMillis());
        error.printStackTrace(out);
        out.flush();
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        int length = Math.min(bytes.length, MAX_BYTES);
        try (FileOutputStream stream = new FileOutputStream(new File(context.getFilesDir(), FILE))) {
            stream.write(bytes, 0, length);
            stream.getFD().sync();
        }
    }

    private static void copyPrevious(Context context) {
        try {
            File file = new File(context.getFilesDir(), FILE);
            if (!file.isFile()) return;
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (FileInputStream in = new FileInputStream(file)) {
                byte[] chunk = new byte[4096];
                int read;
                while ((read = in.read(chunk)) > 0) buffer.write(chunk, 0, read);
            }
            String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null || text.isEmpty()) return;
            clipboard.setPrimaryClip(ClipData.newPlainText("Feurstagram crash", text));
            file.delete();
            Toast.makeText(context, "Last crash copied to the clipboard", Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
            // Keep the file for the next launch.
        }
    }
}
