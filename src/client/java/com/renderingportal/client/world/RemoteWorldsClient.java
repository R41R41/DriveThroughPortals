package com.renderingportal.client.world;

import com.renderingportal.remote.RemotePayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/**
 * Second client entrypoint (listed in fabric.mod.json): receives the remote view packets and registers
 * {@link RemoteWorlds} as the provider of {@link PortalWorlds}.
 */
public final class RemoteWorldsClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		if (Boolean.getBoolean("renderingportal.noremote")) {
			// development: behave like a client that does not know the remote view (the server must not send it anything)
			return;
		}
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Open.TYPE, (payload, context) -> RemoteWorlds.onOpen(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Chunk.TYPE, (payload, context) -> RemoteWorlds.onChunk(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Forget.TYPE, (payload, context) -> RemoteWorlds.onForget(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Block.TYPE, (payload, context) -> RemoteWorlds.onBlock(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Light.TYPE, (payload, context) -> RemoteWorlds.onLight(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Entities.TYPE, (payload, context) -> RemoteWorlds.onEntities(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Close.TYPE, (payload, context) -> RemoteWorlds.onClose(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemotePayloads.Carried.TYPE, (payload, context) -> com.renderingportal.warp.WarpClient.onCarried(payload));
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> RemoteWorlds.dropAll("joined"));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> RemoteWorlds.dropAll("disconnected"));
		ClientTickEvents.END_CLIENT_TICK.register(client -> RemoteWorlds.tick());
		PortalWorlds.setProvider(RemoteWorlds::get);
		PortalWorlds.setFarProvider(RemoteWorlds::far);
		PortalWorlds.setBridgeProvider(RemoteWorlds::bridge);
	}
}
