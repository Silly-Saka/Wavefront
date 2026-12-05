package wavefront.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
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

    /** Called when a player has joined. */
    public static void joined(ServerPlayer player) {
        try {
            server = player.level().getServer();
            sendLimits(player);
            ServerSettings s = settings();
            // (A player with Wavefront, the host of a single-player world among them, hides it.)
            if (s.modMessage) player.sendSystemMessage(notice(s));
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: could not greet {}", player.getName().getString(), t);
        }
    }

    /** The limits, as an action-bar message: empty for players without Wavefront, read silently by those with it. */
    static void sendLimits(ServerPlayer player) {
        ServerSettings s = settings();
        Component limits = Component.translatableWithFallback(LIMITS_KEY, "",
                "dots=" + s.soundDots, "paths=" + s.soundPaths);
        player.sendSystemMessage(limits, true);
    }

    private static void sendLimitsToAll() {
        MinecraftServer s = server;
        if (s == null) return;
        for (ServerPlayer p : s.getPlayerList().getPlayers()) sendLimits(p);
    }

    private static Component notice(ServerSettings s) {
        String text = "This server's sound is made for Wavefront, a sound physics mod: walls muffle sound, it bends round corners, "
                + "echoes off cliffs and carries through floors. You can play without it. Get it here: ";
        MutableComponent link = Component.literal(s.modLink).withStyle(Style.EMPTY.withUnderlined(true).withColor(ChatFormatting.AQUA)
                .withClickEvent(openUrl(s.modLink)));
        return Component.translatableWithFallback(NOTICE_KEY, text + "%s", link);
    }

    private static net.minecraft.network.chat.ClickEvent openUrl(String url) {
        //? if >=1.21.5 {
        return new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create(url));
        //?} else {
        /*return new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.OPEN_URL, url);
        *///?}
    }

    // ------------------------------------------------------------------ the command

    private static boolean isAdmin(CommandSourceStack source) {
        //? if >=1.21.11 {
        return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        //?} else {
        /*return source.hasPermission(2);
        *///?}
    }

    /** The commands, with what each does: also what /wavefront help prints. Names match the settings file. */
    private static final String[][] HELP = {
            {"/wavefront help", "this list"},
            {"/wavefront show", "the current settings"},
            {"/wavefront modMessage <on|off>", "tell players who join without Wavefront where to get it (they can play anyway)"},
            {"/wavefront modLink <link>", "where that message points"},
            {"/wavefront soundDots <0 to 3>", "the most Sound Dots a player may have; 0 turns them off"},
            {"/wavefront soundPaths <on|off>", "allow the sound-path and bass-field views (off: they show sounds through walls)"},
            {"/wavefront reload", "read wavefront-server.json again after editing it"},
    };

    public static void commands(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("wavefront").requires(WavefrontServer::isAdmin);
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
        root.then(Commands.literal("modMessage").then(onOff(c -> {
            settings().modMessage = bool(c);
            return saved(c, "modMessage", settings().modMessage ? "on" : "off");
        })));
        root.then(Commands.literal("modLink").then(Commands.argument("link", StringArgumentType.greedyString()).executes(c -> {
            settings().modLink = StringArgumentType.getString(c, "link");
            return saved(c, "modLink", settings().modLink);
        })));
        root.then(Commands.literal("soundDots").then(Commands.argument("most", FloatArgumentType.floatArg(0f, ServerSettings.MOST_DOTS)).executes(c -> {
            settings().soundDots = ServerSettings.clampDots(FloatArgumentType.getFloat(c, "most"));
            sendLimitsToAll();
            return saved(c, "soundDots", String.valueOf(settings().soundDots));
        })));
        root.then(Commands.literal("soundPaths").then(onOff(c -> {
            settings().soundPaths = bool(c);
            sendLimitsToAll();
            return saved(c, "soundPaths", settings().soundPaths ? "on" : "off");
        })));
        dispatcher.register(root);
    }

    /** An "on" or "off" argument. */
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> onOff(com.mojang.brigadier.Command<CommandSourceStack> then) {
        return Commands.argument("value", StringArgumentType.word())
                .suggests((c, b) -> b.suggest("on").suggest("off").buildFuture())
                .executes(c -> {
                    String v = StringArgumentType.getString(c, "value");
                    if (!v.equalsIgnoreCase("on") && !v.equalsIgnoreCase("off") && !v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false")) {
                        c.getSource().sendFailure(Component.literal("Use on or off."));
                        return 0;
                    }
                    return then.run(c);
                });
    }

    private static boolean bool(CommandContext<CommandSourceStack> c) {
        String v = StringArgumentType.getString(c, "value");
        return v.equalsIgnoreCase("on") || v.equalsIgnoreCase("true");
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
        return reply(c, "modMessage " + (s.modMessage ? "on" : "off") + ", modLink " + s.modLink
                + ", soundDots " + s.soundDots + ", soundPaths " + (s.soundPaths ? "on" : "off"));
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
