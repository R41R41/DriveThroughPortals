package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.PortalGhosts;
import com.renderingportal.client.view.PortalViewContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The player's own vehicle is drawn inside a portal view of another world (see {@link PortalGhosts}). */
@Mixin(ClientLevel.class)
public abstract class ClientLevelExtraMixin121 {
	@Inject(method = "entitiesForRendering", at = @At("RETURN"), cancellable = true)
	private void renderingportal$ownVehicle(CallbackInfoReturnable<Iterable<Entity>> cir) {
		List<Entity> extra = PortalGhosts.extras();
		if (extra.isEmpty() || PortalViewContext.viewLevel() != (Object) this) {
			return;
		}
		List<Entity> all = new ArrayList<>();
		List<Entity> others = com.renderingportal.client.view.BridgeOthers.shownOrNull();
		for (Entity e : others != null ? others : cir.getReturnValue()) {
			all.add(e);
		}
		for (Entity e : extra) {
			if (!all.contains(e)) {
				all.add(e);
			}
		}
		cir.setReturnValue(all);
	}
}
