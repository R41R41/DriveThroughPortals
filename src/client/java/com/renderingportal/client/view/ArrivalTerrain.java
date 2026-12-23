package com.renderingportal.client.view;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;

/** After a crossing into another dimension: how much of what the copy of the new world shows can the real one show too? */
final class ArrivalTerrain {
	/** How many looks in a row found nothing left to build. The list of sections grows a moment after the building, so one is not enough. */
	private static final int SETTLED_LOOKS = 5;
	private static int looksWithoutWork;

	private ArrivalTerrain() {
	}

	static void begin() {
		looksWithoutWork = 0;
	}

	static boolean settled() {
		return looksWithoutWork >= SETTLED_LOOKS;
	}

	/**
	 * 0 to 1: the part of the sections the copy draws that the real world has built and faded in. 1 if the copy draws none. The copy may
	 * also draw sections that are hidden behind others. When the real world has nothing left to build, they count if their chunk is there.
	 */
	static float ready(LevelRenderer copy, LevelRenderer real) {
		Minecraft mc = Minecraft.getInstance();
		LongSet there = new LongOpenHashSet();
		double near = Math.max(1, PortalViewSettings.distance() - 2) * 16.0;
		net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition();
		boolean work = false;
		long now = net.minecraft.util.Util.getMillis();
		long fade = (long) (mc.options.chunkSectionFadeInTime().get() * 1000.0);
		for (SectionRenderDispatcher.RenderSection section : sections(real)) {
			boolean built = section.getSectionMesh() != net.minecraft.client.renderer.chunk.CompiledSectionMesh.UNCOMPILED;
			if (built && section.getSectionMesh().hasRenderableLayers() && shown(section, now, fade)) {
				there.add(section.getSectionNode());
			} else if ((!built || section.getSectionMesh().hasRenderableLayers()) && section.getBoundingBox().distanceToSqr(eye) < near * near) {
				work = true;
			}
		}
		looksWithoutWork = work ? 0 : looksWithoutWork + 1;
		boolean settled = settled();
		int all = 0;
		int ready = 0;
		for (SectionRenderDispatcher.RenderSection section : sections(copy)) {
			if (section.getSectionMesh().hasRenderableLayers()) {
				all++;
				long node = section.getSectionNode();
				if (there.contains(node) || settled && mc.level.getChunkSource().hasChunk(SectionPos.x(node), SectionPos.z(node))) {
					ready++;
				}
			}
		}
		return all == 0 ? 1.0f : (float) ready / all;
	}

	private static Iterable<SectionRenderDispatcher.RenderSection> sections(LevelRenderer renderer) {
		//? if >=26.1 {
		/*return renderer.visibleSections();
		*///?} else {
		return renderer.getVisibleSections();
		//?}
	}

	private static boolean shown(SectionRenderDispatcher.RenderSection section, long now, long fade) {
		//? if >=26.1 {
		/*return section.getVisibility(now, fade) >= 0.9f;
		*///?} else {
		return section.getVisibility(now) >= 0.9f;
		//?}
	}
}
