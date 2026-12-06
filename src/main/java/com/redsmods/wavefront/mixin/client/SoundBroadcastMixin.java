package com.redsmods.wavefront.mixin.client;

import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Wavefront, on the server (the one hook that is not in the player's game, despite the package
 * name every hook shares): sees each sound the server sends to the players near it, so that with
 * serverCalculations on it can work out how the sound reaches each of them
 * (wavefront.server.ServerCalculations). With vanillaPlayers on, it sends sounds itself, so that
 * players without Wavefront can be sent the worked-out sound instead.
 */
// For both sides, where the other hooks are for the player's game only. On Fabric the list of hooks is
// made from these marks when the mod is built; on NeoForge and Forge it is written by hand.
//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.MAIN)
//?}
@Mixin(PlayerList.class)
public abstract class SoundBroadcastMixin {
    @Shadow @Final private MinecraftServer server;

    @Inject(method = "broadcast", at = @At("HEAD"), cancellable = true, require = 0)
    private void wavefront$sound(Player except, double x, double y, double z, double radius, ResourceKey<Level> dimension,
                                 Packet<?> packet, CallbackInfo ci) {
        try {
            if (wavefront.server.ServerCalculations.broadcast(server, except, x, y, z, radius, dimension, packet)) ci.cancel();
        } catch (Throwable ignored) {
            // the sound goes out as usual
        }
    }
}
