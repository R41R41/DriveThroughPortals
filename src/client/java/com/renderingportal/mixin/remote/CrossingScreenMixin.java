package com.renderingportal.mixin.remote;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.view.PortalViewContext;
import com.renderingportal.warp.WarpClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No loading screen on the way through a portal into another dimension. The screen would stay until the chunk section around the camera
 * is built, and until then the server holds the player and the vehicle: a boat would stand still for seconds. The copy of the
 * destination is on the screen anyway, so the client reports "loaded" as soon as the chunk the player stands in is there.
 *
 * <p>The whole method is left out (not only the call that opens the screen), so a mod that changes that call does not collide with this.
 */
@Mixin(ClientPacketListener.class)
public abstract class CrossingScreenMixin {
	/** The chunk did not come for this long: the normal loading screen after all. */
	@Unique
	private static final long RENDERINGPORTAL$MAX_WAIT = 5_000_000_000L;

	@Shadow
	private ClientLevel level;
	@Shadow
	private LevelLoadTracker levelLoadTracker;

	@Shadow
	private void notifyPlayerLoaded() {
		throw new AssertionError();
	}

	@Shadow
	private void startWaitingForNewLevel(LocalPlayer player, ClientLevel level, LevelLoadingScreen.Reason reason) {
		throw new AssertionError();
	}

	@Unique
	@Nullable
	private ClientLevel renderingportal$waitingIn;
	@Unique
	private LevelLoadingScreen.Reason renderingportal$reason;
	@Unique
	private long renderingportal$waitingSince;

	@Inject(method = "handleRespawn", at = @At("HEAD"))
	private void renderingportal$whichPortal(ClientboundRespawnPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			WarpClient.beforeNewLevel(packet.commonPlayerSpawnInfo().dimension());
		}
	}

	@Inject(method = "startWaitingForNewLevel", at = @At("HEAD"), cancellable = true)
	private void renderingportal$noLoadingScreen(LocalPlayer player, ClientLevel level, LevelLoadingScreen.Reason reason, CallbackInfo ci) {
		if (this.renderingportal$waitingIn == level) {
			this.renderingportal$waitingIn = null; // waited long enough, see below
			return;
		}
		this.renderingportal$waitingIn = null;
		if (!PortalViewContext.isCrossingTo(level.dimension())) {
			return;
		}
		this.levelLoadTracker = null;
		ci.cancel();
		if (WarpClient.drivesOnWithoutChunks()) {
			this.notifyPlayerLoaded();
			return;
		}
		this.renderingportal$waitingIn = level;
		this.renderingportal$reason = reason;
		this.renderingportal$waitingSince = System.nanoTime();
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void renderingportal$loadedWhenChunkIsThere(CallbackInfo ci) {
		ClientLevel waiting = this.renderingportal$waitingIn;
		if (waiting == null) {
			return;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || player.level() != waiting || this.level != waiting) {
			this.renderingportal$waitingIn = null;
		} else if (renderingportal$hasChunk(waiting, player.blockPosition())) {
			this.renderingportal$waitingIn = null;
			this.notifyPlayerLoaded();
		} else if (System.nanoTime() - this.renderingportal$waitingSince > RENDERINGPORTAL$MAX_WAIT) {
			RenderingPortalMod.LOGGER.info("[portal-warp] the chunk at {} did not come: normal loading screen", player.blockPosition());
			this.startWaitingForNewLevel(player, waiting, this.renderingportal$reason);
			this.levelLoadTracker.loadingPacketsReceived(); // the server said long ago that the chunks are on their way
		}
	}

	/** {@code ClientLevel.hasChunkAt} is no use here: it always says yes. */
	@Unique
	private static boolean renderingportal$hasChunk(ClientLevel level, BlockPos pos) {
		return level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
	}

	/** "Press Left Shift to dismount": the rider never got off, the vehicle was only made anew over there. */
	@WrapWithCondition(method = "handleSetEntityPassengersPacket",
			//? if >=26.1 {
			/*at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;setOverlayMessage(Lnet/minecraft/network/chat/Component;Z)V"))
	private boolean renderingportal$noDismountHint(net.minecraft.client.gui.Hud hud, Component message, boolean animate) {
			*///?} else {
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;setOverlayMessage(Lnet/minecraft/network/chat/Component;Z)V"))
	private boolean renderingportal$noDismountHint(net.minecraft.client.gui.Gui gui, Component message, boolean animate) {
			//?}
		return !WarpClient.rodeThroughPortal();
	}
}
