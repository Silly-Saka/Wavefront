package wavefront.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Path;

/**
 * The few things that differ between mod loaders and between Minecraft versions. Keeping them
 * here means the rest of the mod reads the same whichever version it is built for.
 */
public final class Platform {
    private Platform() {}

    /** The folder where mods keep their settings files. */
    public static Path configDir() {
        //? if fabric {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
        //?} else if neoforge {
        /*return net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
        *///?} else {
        /*return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
        *///?}
    }

    /** The time of day in ticks: 0 is 6 in the morning, 6000 noon, 18000 midnight. */
    public static long dayTime(net.minecraft.world.level.Level level) {
        //? if >=26.1 {
        return level.getDefaultClockTime();
        //?} else {
        /*return level.getDayTime();
        *///?}
    }

    /** A sound's name, such as "minecraft:block.stone.step". */
    public static String soundName(SoundInstance sound) {
        //? if >=1.21.11 {
        return String.valueOf(sound.getIdentifier());
        //?} else {
        /*return String.valueOf(sound.getLocation());
        *///?}
    }

    /** The block tag with this name, such as "minecraft:planks", or null if the name is not a valid one. */
    public static TagKey<Block> blockTag(String name) {
        //? if >=1.21.11 {
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(name);
        //?} else {
        /*net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(name);
        *///?}
        return id == null ? null : TagKey.create(Registries.BLOCK, id);
    }

    /** A stand-in "which sound is this" entry whose only job is to carry a subtitle's words to the game's subtitle box. */
    public static net.minecraft.client.sounds.WeighedSoundEvents subtitled(Component text) {
        //? if >=1.21.11 {
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse("wavefront:subtitle");
        //?} else {
        /*net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse("wavefront:subtitle");
        *///?}
        return new net.minecraft.client.sounds.WeighedSoundEvents(id, null) {
            @Override
            public Component getSubtitle() {
                return text;
            }
        };
    }

    /**
     * Opens one of the game's files, such as "minecraft:sounds/random/explode1.ogg", from
     * wherever it currently comes from: the game itself, a mod or a resource pack.
     */
    public static java.io.InputStream open(String name) throws java.io.IOException {
        //? if >=1.21.11 {
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(name);
        //?} else {
        /*net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(name);
        *///?}
        if (id == null) throw new java.io.FileNotFoundException(name);
        return Minecraft.getInstance().getResourceManager().open(id);
    }

    /** Shows the player a line of text: above the hotbar, or in chat. */
    public static void tell(Component text, boolean aboveHotbar) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;
        //? if >=26.1 {
        if (aboveHotbar) client.player.sendOverlayMessage(text);
        else client.player.sendSystemMessage(text);
        //?} else {
        /*client.player.displayClientMessage(text, aboveHotbar);
        *///?}
    }

    /**
     * Writes one line to the game's log once the sound engine is up, saying whether the mod's
     * own text (the names and tooltips in the settings screen) was found. If it was not, the
     * settings screen would show code names instead of words, so this is worth knowing early.
     * It also says how sounds are being timed on this machine (see {@link SoundClock}).
     */
    public static void reportStartUp() {
        boolean text = net.minecraft.locale.Language.getInstance().has("wavefront.screen.title");
        com.redsmods.wavefront.WavefrontMod.DEBUG_LOGGER.info("Wavefront: sound hooks ready; settings text {}; sound timing {}",
                text ? "loaded" : "NOT FOUND", SoundClock.describe());
        SoundMeasures.reportStartUp();
    }

    /** The picture the game uses for this block's breaking particles: in practice, its main texture. */
    public static TextureAtlasSprite mainTexture(BlockState state) {
        //? if >=26.1 {
        return Minecraft.getInstance().getModelManager().getBlockStateModelSet().getParticleMaterial(state).sprite();
        //?} else {
        /*return Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getParticleIcon(state);
        *///?}
    }
}
