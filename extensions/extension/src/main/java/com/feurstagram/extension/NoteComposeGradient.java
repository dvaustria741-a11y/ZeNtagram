package com.feurstagram.extension;

import android.graphics.Color;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Gives the immersive viewer's bubble the gradient it was never handed.
 *
 * The Compose bubble draws a gradient from a list of Compose colors that its caller passes in.
 * The new Notes row builds that list from the note theme's list of gradient hexes; the immersive
 * viewer passes none, so it always draws one solid color. The patch calls {@link #composeGradient}
 * with the theme just before the viewer calls the bubble, and passes the result in place of that
 * missing list. Without a list of two or more colors it returns null and nothing changes.
 *
 * A Compose color is an object that wraps one long: the ARGB int in the high 32 bits. Its class
 * is obfuscated, so the patch passes its name through {@link #setColorClass}.
 */
public final class NoteComposeGradient {

    private static String colorClass;
    private static Constructor<?> colorConstructor;

    private NoteComposeGradient() {}

    /** Called by the patch before each use; the first name wins. */
    public static void setColorClass(String name) {
        if (colorClass == null) colorClass = name;
    }

    /** The theme's gradient hexes as Compose colors, or null when there are fewer than two. */
    @SuppressWarnings("rawtypes")
    public static List composeGradient(Object theme) {
        try {
            if (theme == null || colorClass == null) return null;
            List<?> hexes = hexesOf(theme);
            if (hexes == null || hexes.size() < 2) return null;

            Constructor<?> constructor = colorConstructor();
            List<Object> colors = new ArrayList<>(hexes.size());
            for (Object hex : hexes) {
                if (!(hex instanceof String)) return null;
                colors.add(constructor.newInstance(pack(Color.parseColor((String) hex))));
            }
            return colors;
        } catch (Throwable t) {
            return null;
        }
    }

    /** A Compose color keeps its ARGB int in the high 32 bits of a long. */
    static long pack(int argb) {
        return ((long) argb) << 32;
    }

    private static Constructor<?> colorConstructor() throws Exception {
        if (colorConstructor == null) {
            Constructor<?> constructor = Class.forName(colorClass).getDeclaredConstructor(long.class);
            constructor.setAccessible(true);
            colorConstructor = constructor;
        }
        return colorConstructor;
    }

    /** The one List field of the note theme: its gradient hexes. */
    private static List<?> hexesOf(Object theme) throws Exception {
        Field found = null;
        for (Field field : theme.getClass().getDeclaredFields()) {
            if (List.class.isAssignableFrom(field.getType())) {
                if (found != null) return null; // not the shape this was written for
                found = field;
            }
        }
        if (found == null) return null;
        found.setAccessible(true);
        Object value = found.get(theme);
        return value instanceof List ? (List<?>) value : null;
    }
}
