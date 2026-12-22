package com.renderingportal.api;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;

/**
 * Events fired when an entity goes through a portal.
 *
 * <p>The events run on both logical sides. The side that decides the movement ("the owner": the client for a
 * player and the vehicle a player steers, the server for everything else) fires them first. The server fires
 * them again when it verifies and applies a move that a client reported. Check
 * {@link PortalCrossEvent#clientSide()} when a handler must run on one side only.
 */
public final class PortalEvents {
	private PortalEvents() {
	}

	/**
	 * Fired before an entity is moved. Return {@code false} from a handler to cancel the crossing.
	 */
	public static final Event<BeforeCross> BEFORE_CROSS = EventFactory.createArrayBacked(BeforeCross.class,
			handlers -> event -> {
				for (BeforeCross handler : handlers) {
					if (!handler.beforeCross(event)) {
						return false;
					}
				}
				return true;
			});

	/**
	 * Fired after an entity (with its riders) has been moved to the exit. The entity already has its new
	 * position, velocity and rotation. Use {@link PortalCrossEvent#transformation()} to carry your own state
	 * across.
	 */
	public static final Event<AfterCross> AFTER_CROSS = EventFactory.createArrayBacked(AfterCross.class,
			handlers -> event -> {
				for (AfterCross handler : handlers) {
					handler.afterCross(event);
				}
			});

	@FunctionalInterface
	public interface BeforeCross {
		/** @return {@code true} to let the entity pass, {@code false} to cancel */
		boolean beforeCross(PortalCrossEvent event);
	}

	@FunctionalInterface
	public interface AfterCross {
		void afterCross(PortalCrossEvent event);
	}
}
