package com.renderingportal.remote;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Development helper: a hash of all block states of a chunk, so a copy can be compared with the server's chunk across processes. */
public final class RemoteHash {
	private RemoteHash() {
	}

	public static long hash(LevelChunk chunk) {
		long h = 1125899906842597L;
		LevelChunkSection[] sections = chunk.getSections();
		for (int i = 0; i < sections.length; i++) {
			LevelChunkSection s = sections[i];
			if (s == null || s.hasOnlyAir()) {
				h = h * 31 + 7;
				continue;
			}
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						h = h * 31 + Block.getId(s.getBlockState(x, y, z));
					}
				}
			}
		}
		return h;
	}
}
