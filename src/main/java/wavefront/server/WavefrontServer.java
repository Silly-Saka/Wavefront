package wavefront.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;

/**
 * Wavefront on a server. Nothing here works out any sound: that all stays on each player's
 * computer, as it does on any server. What a server running Wavefront adds:
 * <ul>
 *   <li>Players who join without Wavefront get a chat message saying the server is made for it,
 *       with a link. They can play anyway, with vanilla sound. (Setting {@code modMessage}.)</li>
 *   <li>Limits for players who have it: how many Sound Dots they may see ({@code soundDots}) and
 *       whether the sound-path and bass-field views may be used ({@code soundPaths}).</li>
 *   <li>The height of the ground the server has loaded past each player's render distance, for
 *       players who have Wavefront, so far sounds bend over distant hills ({@code farTerrain}).</li>
 *   <li>Working out sounds for players who ask, at the server's quality ({@code serverCalculations},
 *       see ServerCalculations).</li>
 *   <li>For players without Wavefront, the server's worked-out sound sent as an ordinary one
 *       ({@code vanillaPlayers}, see VanillaSound).</li>
 *   <li>The {@code /wavefront} command, from the server console or in game for operators, with
 *       {@code /wavefront help} listing what it does.</li>
 * </ul>
 * Both messages are ordinary chat messages, so no other channel is needed: a player with
 * Wavefront recognises them by their translation key and takes them in silently (see
 * wavefront.mc.ServerLimits); a player without it sees the notice, and the limits arrive as an
 * empty action-bar message, which shows nothing.
 *
 * Without Wavefront on the server, or in single player, players' Wavefront works exactly as
 * before.
 */
public final class WavefrontServer {
    private WavefrontServer() {}

    /** The translation keys the two messages are sent with. A client with Wavefront hides both. */
    public static final String NOTICE_KEY = "wavefront.server.notice";
    public static final String LIMITS_KEY = "wavefront.server.limits";
    public static final String TERRAIN_KEY = TerrainFeed.KEY;
    public static final String SOLVED_KEY = ServerCalculations.KEY;

    /** The command a player's Wavefront sends on joining a server that runs it, so the server knows it is there. */
    public static final String HELLO = "wavefront_client";
    /** How long a player has, after joining, for their Wavefront to say so before requireMod turns them away. */
    private static final long WAIT_MILLIS = 15_000L;

    /** Players whose Wavefront has said hello since they joined. */
    private static final java.util.Set<java.util.UUID> HAVE_IT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The one clock for everything here that happens later: join checks, the terrain feed, late sounds. */
    static final java.util.Timer TIMER = new java.util.Timer("Wavefront server timer", true);

    private static volatile ServerSettings settings;
    private static volatile Path configDir;
    private static volatile MinecraftServer server;

    /** Called once at start-up by the loader-specific code, with the game's config folder. */
    public static void init(Path config) {
        configDir = config;
        org.slf4j.LoggerFactory.getLogger("wavefront").info("Wavefront: server side ready (the /wavefront command and join messages)");
    }

    private static Path file() {
        return (configDir != null ? configDir : Path.of("config")).resolve("wavefront-server.json");
    }

    public static ServerSettings settings() {
        ServerSettings s = settings;
        if (s == null) {
            synchronized (WavefrontServer.class) {
                if (settings == null) settings = ServerSettings.load(file());
                s = settings;
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ joining

    /** Whether this player's Wavefront has said hello since they joined. */
    static boolean hasIt(java.util.UUID player) {
        return HAVE_IT.contains(player);
    }

    /** Called when a player has joined. */
    public static void joined(ServerPlayer player) {
        try {
            server = player.level().getServer();
            startFeeding();
            HAVE_IT.remove(player.getUUID());
            ServerCalculations.left(player.getUUID());
            sendLimits(player); // a player with Wavefront answers this with the hello command
            ServerSettings s = settings();
            if (s.requireMod) checkLater(player);
            // (A player with Wavefront, the host of a single-player world among them, hides it.)
            if (s.modMessage) player.sendSystemMessage(notice(s));
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: could not greet {}", player.getName().getString(), t);
        }
    }

    /** With requireMod on: a while after joining, turns the player away if their Wavefront has not said hello. */
    private static void checkLater(ServerPlayer player) {
        MinecraftServer s = server;
        java.util.UUID id = player.getUUID();
        TIMER.schedule(new java.util.TimerTask() {
            @Override
            public void run() {
                if (s == null) return;
                try {
                    s.execute(() -> {
                        ServerPlayer now = s.getPlayerList().getPlayer(id);
                        if (now == null || HAVE_IT.contains(id) || !settings().requireMod) return;
                        now.connection.disconnect(turnedAway(settings()));
                    });
                } catch (Throwable stopping) {
                    // the server is shutting down (and an error here would stop the shared timer)
                }
            }
        }, WAIT_MILLIS);
    }

    private static volatile boolean feeding;

    /** Once a second from the first join on: the far terrain for players who have Wavefront. */
    private static void startFeeding() {
        if (feeding) return;
        feeding = true;
        TIMER.scheduleAtFixedRate(new java.util.TimerTask() {
            @Override
            public void run() {
                MinecraftServer s = server;
                if (s == null || !s.isRunning()) return;
                try {
                    s.execute(() -> TerrainFeed.tick(s, HAVE_IT));
                } catch (Throwable stopping) {
                    // the server is shutting down
                }
            }
        }, 1000L, 1000L);
    }

    private static Component turnedAway(ServerSettings s) {
        return Component.literal("This server needs Wavefront, a sound physics mod. Get it from:\n" + s.modLink
                + "\n\nAlready have it? Set Chat to Shown or Commands Only (Options, Chat Settings): Wavefront tells the server it is there with a command.");
    }

    /** The limits, as an action-bar message: empty for players without Wavefront, read silently by those with it. */
    static void sendLimits(ServerPlayer player) {
        ServerSettings s = settings();
        Component limits = Component.translatableWithFallback(LIMITS_KEY, "",
                "dots=" + s.soundDots, "paths=" + s.soundPaths,
                "calc=" + (s.serverCalculations && player.level().getServer() != null && player.level().getServer().isDedicatedServer()));
        player.sendSystemMessage(limits, true);
    }

    private static void sendLimitsToAll() {
        MinecraftServer s = server;
        if (s == null) return;
        for (ServerPlayer p : s.getPlayerList().getPlayers()) sendLimits(p);
    }

    private static Component notice(ServerSettings s) {
        // Says what to do, not what the mod does: a request from the server, not an advert.
        MutableComponent link = Component.literal(s.modLink).withStyle(Style.EMPTY.withUnderlined(true).withColor(ChatFormatting.AQUA)
                .withClickEvent(openUrl(s.modLink)));
        return Component.translatableWithFallback(NOTICE_KEY,
                "This server uses the Wavefront mod for its sound. Please install it: %s (you can still play without it)", link);
    }

    private static net.minecraft.network.chat.ClickEvent openUrl(String url) {
        //? if >=1.21.5 {
        return new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create(url));
        //?} else {
        /*return new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.OPEN_URL, url);
        *///?}
    }

    // ------------------------------------------------------------------ the command

    /** Who may use /wavefront: operators (the level that may use /gamemode) and the server console. */
    private static java.util.function.Predicate<CommandSourceStack> admin() {
        //? if >=26.4 {
        /*return Commands.hasPermission(new net.minecraft.server.permissions.PermissionCheck.Require(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER));
        *///?} else if >=1.21.11 {
        return source -> source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        //?} else {
        /*return source -> source.hasPermission(2);
        *///?}
    }

    /** The commands, with what each does: also what /wavefront help prints. Names match the settings file. */
    private static final String[][] HELP = {
            {"/wavefront help", "this list"},
            {"/wavefront show", "the current settings"},
            {"/wavefront modMessage <on|off>", "tell players who join without Wavefront where to get it (they can play anyway)"},
            {"/wavefront requireMod <on|off>", "turn away players who join without Wavefront, telling them where to get it"},
            {"/wavefront modLink <link>", "where the messages point"},
            {"/wavefront soundDots <0 to 3>", "the most Sound Dots a player may have; 0 turns them off"},
            {"/wavefront soundPaths <on|off>", "allow the sound-path and bass-field views (off: they show sounds through walls)"},
            {"/wavefront farTerrain <on|off>", "send players with Wavefront the height of far ground the server has loaded, so far gunshots and explosions bend over hills past their render distance"},
            {"/wavefront farTerrainRange <chunks>", "how far out (0 to 128); the server's view distance is the real limit"},
            {"/wavefront serverCalculations <on|off>", "work out how each sound reaches each player with Wavefront here on the server, at the server's quality (helps slow computers; players can turn it off)"},
            {"/wavefront serverCalculationsBudget <ms>", "the most time a tick may spend on it (0.5 to 40, usually 10); sounds past that are left to the player's own game"},
            {"/wavefront vanillaPlayers <on|off>", "players without Wavefront get the server's worked-out sound: from the way it really comes, quieter through walls, late with distance, with echoes (no muffling: their game cannot)"},
            {"/wavefront testSound", "work out one sound where you stand (or at spawn) and say how long it took"},
            {"/wavefront reload", "read wavefront-server.json again after editing it"},
    };

    public static void commands(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("wavefront").requires(admin());
        root.executes(WavefrontServer::help);
        root.then(Commands.literal("help").executes(WavefrontServer::help));
        root.then(Commands.literal("show").executes(WavefrontServer::show));
        root.then(Commands.literal("reload").executes(c -> {
            synchronized (WavefrontServer.class) {
                settings = ServerSettings.load(file());
            }
            sendLimitsToAll();
            return reply(c, "Read wavefront-server.json again.");
        }));
        root.then(onOff("modMessage", (c, on) -> {
            settings().modMessage = on;
            return saved(c, "modMessage", settings().modMessage ? "on" : "off");
        }));
        root.then(onOff("requireMod", (c, on) -> {
            settings().requireMod = on;
            return saved(c, "requireMod", settings().requireMod ? "on" : "off");
        }));
        root.then(Commands.literal("modLink").then(Commands.argument("link", Args.restOfLine()).executes(c -> {
            settings().modLink = Args.text(c, "link");
            return saved(c, "modLink", settings().modLink);
        })));
        root.then(Commands.literal("soundDots").then(Commands.argument("most", Args.number(0f, ServerSettings.MOST_DOTS)).executes(c -> {
            settings().soundDots = ServerSettings.clampDots(Args.number(c, "most"));
            sendLimitsToAll();
            return saved(c, "soundDots", String.valueOf(settings().soundDots));
        })));
        root.then(onOff("soundPaths", (c, on) -> {
            settings().soundPaths = on;
            sendLimitsToAll();
            return saved(c, "soundPaths", settings().soundPaths ? "on" : "off");
        }));
        root.then(onOff("farTerrain", (c, on) -> {
            settings().farTerrain = on;
            return saved(c, "farTerrain", settings().farTerrain ? "on" : "off");
        }));
        root.then(Commands.literal("farTerrainRange").then(Commands.argument("chunks", Args.whole(0, ServerSettings.MOST_TERRAIN_RANGE)).executes(c -> {
            settings().farTerrainRange = ServerSettings.clampRange(Args.whole(c, "chunks"));
            return saved(c, "farTerrainRange", String.valueOf(settings().farTerrainRange));
        })));
        root.then(onOff("serverCalculations", (c, on) -> {
            settings().serverCalculations = on;
            sendLimitsToAll();
            return saved(c, "serverCalculations", settings().serverCalculations ? "on" : "off");
        }));
        root.then(Commands.literal("serverCalculationsBudget").then(Commands.argument("ms", Args.number(ServerSettings.LEAST_BUDGET, ServerSettings.MOST_BUDGET)).executes(c -> {
            settings().serverCalculationsBudget = ServerSettings.clampBudget(Args.number(c, "ms"));
            return saved(c, "serverCalculationsBudget", String.valueOf(settings().serverCalculationsBudget));
        })));
        root.then(onOff("vanillaPlayers", (c, on) -> {
            settings().vanillaPlayers = on;
            return saved(c, "vanillaPlayers", settings().vanillaPlayers ? "on" : "off");
        }));
        root.then(Commands.literal("testSound").executes(c -> {
            net.minecraft.server.level.ServerLevel level = c.getSource().getLevel();
            net.minecraft.world.phys.Vec3 at = c.getSource().getPosition();
            return reply(c, ServerCalculations.test(level, at));
        }));
        dispatcher.register(root);
        // What a player's Wavefront sends on joining, so the server knows it is there. Anyone may
        // send it; it only tells the server this player has the mod.
        dispatcher.register(Commands.literal(HELLO).then(Commands.literal("hello").executes(c -> {
            ServerPlayer player = c.getSource().getPlayer();
            if (player != null) HAVE_IT.add(player.getUUID());
            return 1;
        })).then(onOff("calculations", (c, on) -> {
            // Their Wavefront asks for (or stops asking for) the server's answers.
            ServerPlayer player = c.getSource().getPlayer();
            if (player != null) ServerCalculations.want(player.getUUID(), on);
            return 1;
        })));
    }

    /** What an on/off setting does once it is known which was typed. */
    private interface OnOff {
        int run(CommandContext<CommandSourceStack> c, boolean on) throws com.mojang.brigadier.exceptions.CommandSyntaxException;
    }

    /**
     * A setting that is on or off: {@code name on} and {@code name off}, as two fixed words. The
     * game offers fixed words when typing a command without the mod having to suggest them
     * (Minecraft 26.4 no longer takes suggestions written by a mod on the server).
     */
    private static LiteralArgumentBuilder<CommandSourceStack> onOff(String name, OnOff then) {
        return Commands.literal(name)
                .then(Commands.literal("on").executes(c -> then.run(c, true)))
                .then(Commands.literal("off").executes(c -> then.run(c, false)));
    }

    /**
     * The typed parts of the commands: text, a number, a whole number. Minecraft 26.4 has its own
     * kinds for these, which it can send to the players' games; before that the command library's
     * kinds were used directly.
     */
    private static final class Args {
        static com.mojang.brigadier.arguments.ArgumentType<String> restOfLine() {
            //? if >=26.4 {
            /*return net.minecraft.commands.arguments.StringArgument.greedyString();
            *///?} else {
            return com.mojang.brigadier.arguments.StringArgumentType.greedyString();
            //?}
        }

        static String text(CommandContext<CommandSourceStack> c, String name) {
            return c.getArgument(name, String.class);
        }

        static com.mojang.brigadier.arguments.ArgumentType<Float> number(float least, float most) {
            //? if >=26.4 {
            /*return net.minecraft.commands.arguments.FloatArgument.floatArg(least, most);
            *///?} else {
            return com.mojang.brigadier.arguments.FloatArgumentType.floatArg(least, most);
            //?}
        }

        static float number(CommandContext<CommandSourceStack> c, String name) {
            return c.getArgument(name, Float.class);
        }

        static com.mojang.brigadier.arguments.ArgumentType<Integer> whole(int least, int most) {
            //? if >=26.4 {
            /*return net.minecraft.commands.arguments.IntegerArgument.integer(least, most);
            *///?} else {
            return com.mojang.brigadier.arguments.IntegerArgumentType.integer(least, most);
            //?}
        }

        static int whole(CommandContext<CommandSourceStack> c, String name) {
            return c.getArgument(name, Integer.class);
        }
    }

    private static int help(CommandContext<CommandSourceStack> c) {
        MutableComponent out = Component.literal("Wavefront server commands (saved in config/wavefront-server.json, same names):").withStyle(ChatFormatting.GOLD);
        for (String[] line : HELP) {
            out.append(Component.literal("\n" + line[0]).withStyle(ChatFormatting.YELLOW));
            out.append(Component.literal("  " + line[1]).withStyle(ChatFormatting.GRAY));
        }
        c.getSource().sendSuccess(() -> out, false);
        return 1;
    }

    private static int show(CommandContext<CommandSourceStack> c) {
        ServerSettings s = settings();
        return reply(c, "modMessage " + (s.modMessage ? "on" : "off") + ", requireMod " + (s.requireMod ? "on" : "off") + ", modLink " + s.modLink
                + ", soundDots " + s.soundDots + ", soundPaths " + (s.soundPaths ? "on" : "off")
                + ", farTerrain " + (s.farTerrain ? "on" : "off") + ", farTerrainRange " + s.farTerrainRange
                + ", serverCalculations " + (s.serverCalculations ? "on" : "off") + ", serverCalculationsBudget " + s.serverCalculationsBudget
                + ", vanillaPlayers " + (s.vanillaPlayers ? "on" : "off")
                + " (players using it: " + ServerCalculations.WANTED.size() + "; sounds worked out: " + ServerCalculations.solved
                + ", for players without Wavefront: " + ServerCalculations.vanillaSolved
                + ", left to players for time: " + ServerCalculations.skippedBudget + ", for unloaded land: " + ServerCalculations.skippedUnloaded + ")");
    }

    private static int saved(CommandContext<CommandSourceStack> c, String name, String value) {
        settings().save(file());
        return reply(c, name + " is now " + value + " (saved).");
    }

    private static int reply(CommandContext<CommandSourceStack> c, String text) {
        c.getSource().sendSuccess(() -> Component.literal("Wavefront: " + text), true);
        return 1;
    }
}
