package com.redsmods.wavefront.mixin.client;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Wavefront: a server running Wavefront sends two messages of its own (the "get Wavefront"
 * notice and what it allows). A player with Wavefront takes them in here, so they never show.
 */
//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.CLIENT)
//?}
@Mixin(ClientPacketListener.class)
public abstract class ServerMessageMixin {
    @Inject(method = "handleSystemChat", at = @At("HEAD"), cancellable = true)
    private void wavefront$serverMessage(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        if (wavefront.mc.ServerLimits.accept(packet.content())) ci.cancel();
    }
}
