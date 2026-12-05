package wavefront.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What a server running Wavefront decides for the players on it, kept in
 * {@code config/wavefront-server.json}. Each setting has the same name in the file as in the
 * {@code /wavefront} command, so {@code "soundDots": 0.5} and {@code /wavefront soundDots 0.5}
 * are the same thing.
 */
public final class ServerSettings {
    /** Tell players who join without Wavefront that the server is made for it, with a link. They can play anyway. */
    public boolean modMessage = true;
    /**
     * Turn away players who join without Wavefront, with a message saying where to get it.
     * Off: they can play anyway (and get the message above, if that is on).
     */
    public boolean requireMod = false;
    /** Where that message points. */
    public String modLink = "https://github.com/Silly-Saka/Wavefront";
    /**
     * The most Sound Dots a player may have on this server, as their Sound Dot Amount setting
     * (1 is the usual amount; 0 switches them off). A player's own setting can be lower, never
     * higher. Dots show where sounds come from through walls, which some servers count as an edge.
     */
    public float soundDots = 3.0f;
    /**
     * Whether the Show Sound Paths and Show Bass Field views may be used. They are off on servers
     * unless the server allows them, since they show sounds through walls.
     */
    public boolean soundPaths = false;
    /**
     * Send players who have Wavefront the height of the ground in the chunks the server has
     * loaded around them, so far sounds bend over hills past their own render distance.
     */
    public boolean farTerrain = true;
    /** How far out, in chunks. Only chunks the server has loaded are sent, so its view distance is the real limit. */
    public int farTerrainRange = 32;
    /**
     * Work out how each sound reaches each player with Wavefront on the server, with the
     * server's own physics settings, and send them the answer. Off unless the server turns it on,
     * since it costs the server time. Players can still turn it off for themselves.
     */
    public boolean serverCalculations = false;
    /** The most milliseconds of each 50 ms tick spent on it. */
    public float serverCalculationsBudget = 10f;
    /**
     * Players without Wavefront get the server's worked-out sound, sent as an ordinary sound:
     * from the direction it really arrives from, as loud as Wavefront would play it, late by the
     * time it takes to arrive, and with echoes. Off unless the server turns it on. Uses the same
     * time budget.
     */
    public boolean vanillaPlayers = false;

    /** The most Sound Dot Amount a player can choose in their own settings. */
    public static final float MOST_DOTS = 3.0f;
    public static final int MOST_TERRAIN_RANGE = 128;
    public static final float LEAST_BUDGET = 0.5f, MOST_BUDGET = 40f;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Reads the file, or writes one with the usual settings if there is none. */
    public static ServerSettings load(Path file) {
        ServerSettings s = new ServerSettings();
        try {
            if (Files.isRegularFile(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
                    if (o.has("modMessage")) s.modMessage = o.get("modMessage").getAsBoolean();
                    if (o.has("requireMod")) s.requireMod = o.get("requireMod").getAsBoolean();
                    if (o.has("modLink")) s.modLink = o.get("modLink").getAsString();
                    if (o.has("soundDots")) s.soundDots = clampDots(o.get("soundDots").getAsFloat());
                    if (o.has("soundPaths")) s.soundPaths = o.get("soundPaths").getAsBoolean();
                    if (o.has("farTerrain")) s.farTerrain = o.get("farTerrain").getAsBoolean();
                    if (o.has("farTerrainRange")) s.farTerrainRange = clampRange(o.get("farTerrainRange").getAsInt());
                    if (o.has("serverCalculations")) s.serverCalculations = o.get("serverCalculations").getAsBoolean();
                    if (o.has("vanillaPlayers")) s.vanillaPlayers = o.get("vanillaPlayers").getAsBoolean();
                    if (o.has("serverCalculationsBudget")) s.serverCalculationsBudget = clampBudget(o.get("serverCalculationsBudget").getAsFloat());
                }
            }
            s.save(file); // adds any setting the file did not have yet
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: could not read {}; using the usual server settings", file, e);
        }
        return s;
    }

    /** Writes the settings out. */
    public void save(Path file) {
        try {
            Files.createDirectories(file.getParent());
            JsonObject o = new JsonObject();
            o.addProperty("modMessage", modMessage);
            o.addProperty("requireMod", requireMod);
            o.addProperty("modLink", modLink);
            o.addProperty("soundDots", soundDots);
            o.addProperty("soundPaths", soundPaths);
            o.addProperty("farTerrain", farTerrain);
            o.addProperty("farTerrainRange", farTerrainRange);
            o.addProperty("serverCalculations", serverCalculations);
            o.addProperty("serverCalculationsBudget", serverCalculationsBudget);
            o.addProperty("vanillaPlayers", vanillaPlayers);
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(o, w);
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: could not save {}", file, e);
        }
    }

    public static float clampBudget(float value) {
        return Math.max(LEAST_BUDGET, Math.min(MOST_BUDGET, value));
    }

    public static int clampRange(int value) {
        return Math.max(0, Math.min(MOST_TERRAIN_RANGE, value));
    }

    public static float clampDots(float value) {
        return Math.max(0f, Math.min(MOST_DOTS, value));
    }
}
