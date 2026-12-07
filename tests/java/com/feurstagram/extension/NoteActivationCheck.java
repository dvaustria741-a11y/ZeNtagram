package com.feurstagram.extension;

/**
 * Plain-Java checks for NoteActivation; run from the repo root with:
 *   java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/nac \
 *     extensions/extension/src/main/java/com/feurstagram/extension/NoteActivation.java \
 *     tests/java/com/feurstagram/extension/NoteActivationCheck.java
 *   java -cp /tmp/nac com.feurstagram.extension.NoteActivationCheck
 */
public final class NoteActivationCheck {
    private static int failed;

    private static void eq(Object expected, Object actual, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "  expected=" + expected + " actual=" + actual));
        if (!ok) failed++;
    }

    /** Shaped like the app's enum: a constant name plus one instance String field holding the wire value. */
    public enum Kind {
        UNRECOGNIZED("unspecified"), PLAIN("plain"), USER_LED_CUSTOMIZATION("user_led_customization");
        public final String wire;

        Kind(String wire) {
            this.wire = wire;
        }
    }

    public enum Doubled {
        A("same"), B("same");
        public final String wire;

        Doubled(String wire) {
            this.wire = wire;
        }
    }

    /** Shaped like NoteCustomTheme: a public constructor with the activation enum first. */
    public static final class Theme {
        public final Kind activation;
        public final Object second;
        public final String text;

        public Theme(Kind activation, Object second, String text) {
            this.activation = activation;
            this.second = second;
            this.text = text;
        }
    }

    public static final class TwoConstructors {
        public TwoConstructors(Kind a, String b) {}

        public TwoConstructors(Kind a, Integer b) {}
    }

    public static final class FirstNotEnum {
        public FirstNotEnum(String a, String b) {}
    }

    public static void main(String[] args) {
        eq(Kind.USER_LED_CUSTOMIZATION, NoteActivation.byWire(Kind.class, "user_led_customization"), "constant by wire value");
        eq(Kind.PLAIN, NoteActivation.byWire(Kind.class, "plain"), "another constant");
        eq(null, NoteActivation.byWire(Kind.class, "missing"), "unknown wire value");
        eq(null, NoteActivation.byWire(Kind.class, null), "null wire value");
        eq(null, NoteActivation.byWire(String.class, "x"), "not an enum");
        eq(null, NoteActivation.byWire(null, "x"), "null type");
        eq(null, NoteActivation.byWire(Doubled.class, "same"), "two constants with one wire value");
        eq("user_led_customization", NoteActivation.USER_LED, "wire constant");

        Object built = NoteActivation.newTheme(Theme.class, 3, NoteActivation.USER_LED);
        eq(true, built instanceof Theme, "theme built");
        if (built instanceof Theme) {
            Theme theme = (Theme) built;
            eq(Kind.USER_LED_CUSTOMIZATION, theme.activation, "activation set");
            eq(null, theme.second, "second parameter null");
            eq(null, theme.text, "text parameter null");
        }
        eq(null, NoteActivation.newTheme(Theme.class, 4, NoteActivation.USER_LED), "no constructor with that count");
        eq(null, NoteActivation.newTheme(Theme.class, 3, "missing"), "unknown wire value gives no theme");
        eq(null, NoteActivation.newTheme(TwoConstructors.class, 2, NoteActivation.USER_LED), "two constructors with that count");
        eq(null, NoteActivation.newTheme(FirstNotEnum.class, 2, NoteActivation.USER_LED), "first parameter not an enum");

        System.out.println(failed == 0 ? "\nALL PASS" : "\n" + failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
