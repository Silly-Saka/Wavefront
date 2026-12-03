package wavefront.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Loads and saves a settings object as a file of names and values. This used to be done by
 * the YetAnotherConfigLib mod; doing it here means that mod is not needed.
 *
 * The file is the one that library wrote, so settings carry over: every field marked with the
 * given tag is stored under its own name. Reading is forgiving, because the older files are in
 * the looser "JSON5" form: notes after // or between slash-star marks, names without quotes,
 * single quotes, and a comma after the last entry are all accepted. A value that cannot be
 * read leaves that one setting at its default; it never stops the rest from loading.
 */
public final class SettingsFile<T> {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeSpecialFloatingPointValues().create();

    private final Class<? extends Annotation> tag;
    private final Supplier<Path> path;
    private final T instance;

    /**
     * @param type the settings class; needs a constructor without arguments, which gives the defaults
     * @param tag  the mark on each field that is to be stored
     * @param path where the file lives, asked for only when loading or saving
     */
    public SettingsFile(Class<T> type, Class<? extends Annotation> tag, Supplier<Path> path) {
        this.tag = tag;
        this.path = path;
        try {
            java.lang.reflect.Constructor<T> maker = type.getDeclaredConstructor();
            maker.setAccessible(true);
            this.instance = maker.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("The settings class needs a constructor without arguments", e);
        }
    }

    /** The settings as they stand: the defaults until {@link #load()} is called. */
    public T instance() {
        return instance;
    }

    /**
     * Reads the file into the settings. With no file yet, writes one with the defaults.
     * @return false if there is a file and it could not be read at all; the settings then stay as they were
     */
    public boolean load() {
        Path file = path.get();
        try {
            if (!Files.isRegularFile(file)) {
                save();
                return true;
            }
            apply(instance, parse(Files.readString(file, StandardCharsets.UTF_8)), tag);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Writes the settings to the file, by way of a temporary file so a crash cannot leave half a file. */
    public void save() {
        Path file = path.get();
        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temporary, write(instance, tag), StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            // Nothing sensible can be done here; the settings stay in memory for this session.
        }
    }

    // ------------------------------------------------------------------ fields

    /** Puts the values from a parsed file into the tagged fields of an object. Returns how many were set. */
    public static int apply(Object target, JsonObject values, Class<? extends Annotation> tag) {
        int set = 0;
        for (Field field : target.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getAnnotation(tag) == null) continue;
            JsonElement value = find(values, field.getName());
            if (value == null || value.isJsonNull()) continue;
            try {
                Object parsed = GSON.fromJson(value, field.getGenericType());
                if (parsed == null) continue; // for example the name of a choice that no longer exists
                field.setAccessible(true);
                field.set(target, parsed);
                set++;
            } catch (RuntimeException | IllegalAccessException e) {
                // This one value is the wrong kind of thing: leave the setting at its default.
            }
        }
        return set;
    }

    /** The tagged fields of an object as text, in the order they are declared. */
    public static String write(Object target, Class<? extends Annotation> tag) {
        JsonObject out = new JsonObject();
        for (Field field : target.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getAnnotation(tag) == null) continue;
            try {
                field.setAccessible(true);
                out.add(field.getName(), GSON.toJsonTree(field.get(target), field.getGenericType()));
            } catch (RuntimeException | IllegalAccessException e) {
                // skip a field that cannot be read
            }
        }
        return GSON.toJson(out) + "\n";
    }

    /** Finds a value by the field's name: exactly, or ignoring capitals and underscores. */
    private static JsonElement find(JsonObject values, String name) {
        JsonElement exact = values.get(name);
        if (exact != null) return exact;
        String plain = plain(name);
        for (String key : values.keySet()) {
            if (plain(key).equals(plain)) return values.get(key);
        }
        return null;
    }

    private static String plain(String name) {
        return name.replace("_", "").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ reading the text

    /**
     * Reads the text of a settings file. Accepts plain JSON and the looser JSON5.
     * @throws IllegalArgumentException if the text is not a list of names and values at all
     */
    public static JsonObject parse(String text) {
        Reader reader = new Reader(text);
        JsonElement root = reader.value();
        reader.skipSpace();
        if (reader.at < text.length()) throw reader.wrong("text after the end");
        if (!root.isJsonObject()) throw new IllegalArgumentException("The settings file does not hold names and values");
        return root.getAsJsonObject();
    }

    private static final class Reader {
        private final String s;
        private int at = 0;

        Reader(String s) {
            this.s = s.startsWith("﻿") ? s.substring(1) : s;
        }

        IllegalArgumentException wrong(String what) {
            return new IllegalArgumentException("Settings file: " + what + " at character " + at);
        }

        /** Moves past spaces, line ends and notes. */
        void skipSpace() {
            while (at < s.length()) {
                char c = s.charAt(at);
                if (Character.isWhitespace(c)) {
                    at++;
                } else if (c == '/' && at + 1 < s.length() && s.charAt(at + 1) == '/') {
                    while (at < s.length() && s.charAt(at) != '\n') at++;
                } else if (c == '/' && at + 1 < s.length() && s.charAt(at + 1) == '*') {
                    int end = s.indexOf("*/", at + 2);
                    at = end < 0 ? s.length() : end + 2;
                } else if (c == '#') {
                    while (at < s.length() && s.charAt(at) != '\n') at++;
                } else {
                    return;
                }
            }
        }

        JsonElement value() {
            skipSpace();
            if (at >= s.length()) throw wrong("the file ends too soon");
            char c = s.charAt(at);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"' || c == '\'') return new JsonPrimitive(quoted());
            return bare();
        }

        private JsonObject object() {
            JsonObject out = new JsonObject();
            at++; // {
            while (true) {
                skipSpace();
                if (at >= s.length()) throw wrong("a list of settings is never closed");
                char c = s.charAt(at);
                if (c == '}') {
                    at++;
                    return out;
                }
                if (c == ',') { // a comma after the last entry, or a doubled one
                    at++;
                    continue;
                }
                String name;
                if (c == '"' || c == '\'') {
                    name = quoted();
                } else {
                    int start = at;
                    while (at < s.length() && ":,{}[] \t\r\n".indexOf(s.charAt(at)) < 0) at++;
                    name = s.substring(start, at);
                    if (name.isEmpty()) throw wrong("a name is missing");
                }
                skipSpace();
                if (at >= s.length() || s.charAt(at) != ':') throw wrong("a colon is missing after " + name);
                at++;
                out.add(name, value());
            }
        }

        private JsonArray array() {
            JsonArray out = new JsonArray();
            at++; // [
            while (true) {
                skipSpace();
                if (at >= s.length()) throw wrong("a list is never closed");
                char c = s.charAt(at);
                if (c == ']') {
                    at++;
                    return out;
                }
                if (c == ',') {
                    at++;
                    continue;
                }
                out.add(value());
            }
        }

        private String quoted() {
            char quote = s.charAt(at++);
            StringBuilder out = new StringBuilder();
            while (true) {
                if (at >= s.length()) throw wrong("a piece of text is never closed");
                char c = s.charAt(at++);
                if (c == quote) return out.toString();
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (at >= s.length()) throw wrong("a piece of text is never closed");
                char e = s.charAt(at++);
                switch (e) {
                    case 'n': out.append('\n'); break;
                    case 't': out.append('\t'); break;
                    case 'r': out.append('\r'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case '\n': break; // a line carried on
                    case 'u':
                        if (at + 4 > s.length()) throw wrong("a character code is cut short");
                        try {
                            out.append((char) Integer.parseInt(s.substring(at, at + 4), 16));
                        } catch (NumberFormatException bad) {
                            throw wrong("a character code is not a number");
                        }
                        at += 4;
                        break;
                    default: out.append(e); // \" \' \\ \/
                }
            }
        }

        /** A value without quotes: a number, true, false, null, or a bare word. */
        private JsonElement bare() {
            int start = at;
            while (at < s.length() && ",{}[] \t\r\n".indexOf(s.charAt(at)) < 0
                    && !(s.charAt(at) == '/' && at + 1 < s.length() && (s.charAt(at + 1) == '/' || s.charAt(at + 1) == '*'))) at++;
            String word = s.substring(start, at);
            if (word.isEmpty()) throw wrong("a value is missing");
            switch (word) {
                case "true": return new JsonPrimitive(true);
                case "false": return new JsonPrimitive(false);
                case "null": return JsonNull.INSTANCE;
                case "NaN": return new JsonPrimitive(Double.NaN);
                case "Infinity":
                case "+Infinity": return new JsonPrimitive(Double.POSITIVE_INFINITY);
                case "-Infinity": return new JsonPrimitive(Double.NEGATIVE_INFINITY);
                default:
            }
            try {
                String number = word.startsWith("+") ? word.substring(1) : word;
                String lower = number.toLowerCase(Locale.ROOT);
                if (lower.startsWith("0x")) return new JsonPrimitive(Long.parseLong(lower.substring(2), 16));
                if (lower.startsWith("-0x")) return new JsonPrimitive(-Long.parseLong(lower.substring(3), 16));
                if (lower.indexOf('.') < 0 && lower.indexOf('e') < 0) return new JsonPrimitive(Long.parseLong(number));
                return new JsonPrimitive(Double.parseDouble(number));
            } catch (NumberFormatException notANumber) {
                return new JsonPrimitive(word); // a bare word, such as the name of a choice
            }
        }
    }
}
