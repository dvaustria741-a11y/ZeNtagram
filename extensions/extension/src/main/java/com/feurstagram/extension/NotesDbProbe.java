package com.feurstagram.extension;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Part of the Instants probe: describes what Instagram keeps in its local notes database.
 *
 * <p>Found in the app's code (version 457.0.0.55.73): the notes tray is stored by a Room
 * database named {@code notes_tray_db} whose {@code tray_items} table holds one raw JSON
 * document per tray item ({@code tray_item_json}), and the app has a note reaction model that
 * carries the reacting user. So whether other people's notes come with who reacted can be read
 * off this table, on the phone, without capturing network traffic.
 *
 * <p>Nothing is changed: the database is opened read-only. Like the rest of the probe, only
 * structure is written: table definitions, row counts and, for each tray item, the key paths and
 * value types of its JSON (via {@link InstantsProbe#describe}). Later rows only add the lines the
 * earlier ones did not have, marked {@code +}, so fields that exist on some notes only (for
 * example reactions on your own note) stand out.
 */
final class NotesDbProbe {

    private static final int MAX_ROWS = 40;
    private static final int MAX_DESCRIBED_ROWS = 25;

    private NotesDbProbe() {}

    /** The description, or a short reason it could not be made. Off the main thread. */
    static String describe(Context context) {
        StringBuilder out = new StringBuilder();
        try {
            File directory = context.getDatabasePath("probe").getParentFile();
            File[] files = directory == null ? null : directory.listFiles();
            if (files == null) return "(no databases directory)\n";
            boolean any = false;
            for (File file : files) {
                String name = file.getName();
                if (!name.toLowerCase(Locale.ROOT).contains("note")) continue;
                if (name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal")) continue;
                any = true;
                out.append("### ").append(InstantsProbe.cleanPath(name)).append(" (").append(file.length())
                        .append(" bytes)\n");
                describeDatabase(file, out);
            }
            if (!any) out.append("(no database with \"note\" in its name)\n");
        } catch (Throwable t) {
            out.append("(failed: ").append(t.getClass().getSimpleName()).append(")\n");
        }
        return out.toString();
    }

    private static void describeDatabase(File file, StringBuilder out) {
        SQLiteDatabase db = null;
        try {
            db = SQLiteDatabase.openDatabase(file.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            try (Cursor tables = db.rawQuery(
                    "SELECT name, sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'", null)) {
                while (tables.moveToNext()) {
                    String table = tables.getString(0);
                    out.append("table ").append(table).append(": ").append(tables.getString(1)).append('\n');
                    try (Cursor count = db.rawQuery("SELECT COUNT(*) FROM `" + table.replace("`", "") + "`", null)) {
                        if (count.moveToFirst()) out.append("  rows=").append(count.getLong(0)).append('\n');
                    }
                }
            }
            describeTrayItems(db, out);
        } catch (Throwable t) {
            out.append("(could not open: ").append(t.getClass().getSimpleName()).append(")\n");
        } finally {
            if (db != null) db.close();
        }
    }

    private static void describeTrayItems(SQLiteDatabase db, StringBuilder out) {
        try (Cursor rows = db.rawQuery(
                "SELECT tray_item_json FROM tray_items ORDER BY tray_item_index LIMIT " + MAX_ROWS, null)) {
            Set<String> seen = new HashSet<>();
            int index = 0;
            while (rows.moveToNext() && index < MAX_DESCRIBED_ROWS) {
                String json = rows.getString(0);
                if (json == null) continue;
                String description = InstantsProbe.describe(json);
                StringBuilder added = new StringBuilder();
                for (String line : description.split("\n")) {
                    if (line.isEmpty() || !seen.add(line)) continue;
                    added.append(index == 0 ? "" : "+ ").append(line).append('\n');
                }
                out.append("tray item ").append(index).append(index == 0 ? " (all lines)" : " (new lines only)")
                        .append('\n').append(added.length() == 0 ? "  (same as earlier items)\n" : added);
                index++;
            }
            if (index == 0) out.append("(tray_items is empty or unreadable)\n");
        } catch (Throwable t) {
            out.append("(no tray_items table: ").append(t.getClass().getSimpleName()).append(")\n");
        }
    }
}
