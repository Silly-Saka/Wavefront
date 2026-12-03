package com.redsmods.wavefront.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The marks put on each setting in {@link Config}: that it is stored, which row of the
 * settings screen it belongs to, and the range of its slider. They have the names and shapes
 * of the ones YetAnotherConfigLib provided, which this mod used before it handled its own
 * settings, so the settings themselves read as they always did.
 */
public final class Tags {
    private Tags() {}

    /** This field is saved to the settings file, under its own name. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface SerialEntry {
        String value() default "";
        String comment() default "";
    }

    /** Where the setting sits in the settings screen. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface AutoGen {
        String category();
        String group() default "";
    }

    /** The language-file key of the setting's tooltip. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface CustomDescription {
        String[] value() default {};
    }

    /** The language-file key that turns the value into text, such as "%s blocks". */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface FormatTranslation {
        String value() default "";
    }

    /** An on/off setting. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface Boolean {
        Formatter formatter() default Formatter.TRUE_FALSE;
        boolean colored() default false;

        enum Formatter { YES_NO, TRUE_FALSE, ON_OFF }
    }

    /** A setting that steps through a fixed list of choices. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface EnumCycler {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface IntSlider {
        int min();
        int max();
        int step();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface FloatSlider {
        float min();
        float max();
        float step();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface DoubleSlider {
        double min();
        double max();
        double step();
    }

    /** A whole number typed in, within limits. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface IntField {
        int min() default Integer.MIN_VALUE;
        int max() default Integer.MAX_VALUE;
    }

    /** A number typed in, within limits. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public @interface FloatField {
        float min() default -Float.MAX_VALUE;
        float max() default Float.MAX_VALUE;
    }
}
