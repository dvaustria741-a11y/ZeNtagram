package com.feurstagram.extension;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * Builds a NoteCustomTheme that the post request will not skip.
 *
 * The request method reads the theme's activation type first and jumps over the whole
 * note_customization block when it is null (457.0.0.55.73). A theme with every field null
 * therefore never sends a font, a text color or an emoji. This class gives the theme the
 * activation type the app's own Bubble Editor already uses, "user_led_customization".
 *
 * Nothing here names an obfuscated class: the activation enum is the type of the theme
 * constructor's first parameter, and its constant is found by the enum's own wire string.
 */
final class NoteActivation {

    /** Wire value of the activation type the Bubble Editor writes for user-picked colors. */
    static final String USER_LED = "user_led_customization";

    private NoteActivation() {}

    /**
     * The enum constant of [enumType] whose one instance String field equals [wire], or null when
     * [enumType] is not an enum, has no such constant, or more than one.
     */
    static Object byWire(Class<?> enumType, String wire) {
        if (enumType == null || wire == null || !enumType.isEnum()) return null;
        Object[] constants = enumType.getEnumConstants();
        if (constants == null) return null;
        Object match = null;
        try {
            for (Object constant : constants) {
                for (Field field : enumType.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) continue;
                    field.setAccessible(true);
                    if (wire.equals(field.get(constant))) {
                        if (match != null && match != constant) return null;
                        match = constant;
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return match;
    }

    /**
     * A theme built from the one public constructor with [paramCount] parameters, every parameter
     * null except the first, which is the activation constant. Null when the constructor is not
     * unique, its first parameter is not an enum, or the constant is missing.
     */
    static Object newTheme(Class<?> themeType, int paramCount, String wire) {
        try {
            Constructor<?> match = null;
            for (Constructor<?> constructor : themeType.getConstructors()) {
                if (constructor.getParameterTypes().length != paramCount) continue;
                if (match != null) return null;
                match = constructor;
            }
            if (match == null) return null;
            Object activation = byWire(match.getParameterTypes()[0], wire);
            if (activation == null) return null;
            Object[] args = new Object[paramCount];
            args[0] = activation;
            return match.newInstance(args);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
