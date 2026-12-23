package com.renderingportal.remote;

import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * Which chunks a viewer may see through a portal: the area in front of the exit plate, long along the plate's
 * normal and narrow across it (a few chunks wider than the plate), instead of a round area.
 * Pure math, no game state.
 */
public final class RemoteRegion {
	/** Blocks kept behind the exit plate. */
	public static final double BACK_BLOCKS = 16.0;
	/** Extra width on each side of the plate. */
	public static final double MARGIN_BLOCKS = 32.0;
	public static final double MIN_DEPTH_BLOCKS = 96.0;
	public static final double MAX_DEPTH_BLOCKS = 160.0;

	/** Blocks in front of the exit plate that have to be loaded, see {@link #nearest}. */
	private static final double NEAREST = 48.0;

	private RemoteRegion() {
	}

	/** How far in front of the exit plate to load, by plate size (bigger plate = you see farther). */
	public static double depthFor(double width, double height) {
		return Math.min(MAX_DEPTH_BLOCKS, Math.max(MIN_DEPTH_BLOCKS, 80.0 + 8.0 * Math.max(width, height)));
	}

	/**
	 * Chunks (packed like {@code ChunkPos.asLong}) that touch the area, nearest to the exit center first.
	 *
	 * @param cx,cz    plate center (horizontal)
	 * @param nx,nz    horizontal part of the plate normal (any length)
	 * @param size     the larger of plate width and height
	 */
	public static LongArrayList chunks(double cx, double cz, double nx, double nz, double size, double depth) {
		LongArrayList out = new LongArrayList();
		double half = size / 2.0 + MARGIN_BLOCKS;
		double len = Math.sqrt(nx * nx + nz * nz);
		double minX;
		double maxX;
		double minZ;
		double maxZ;
		if (len < 0.5) {
			// floor or ceiling plate: no front direction on the ground, a square around it
			double r = half + 32.0;
			minX = cx - r;
			maxX = cx + r;
			minZ = cz - r;
			maxZ = cz + r;
			len = 0.0;
		} else {
			nx /= len;
			nz /= len;
			double tx = -nz;
			double tz = nx;
			double[] us = {-BACK_BLOCKS, depth};
			double[] vs = {-half, half};
			minX = Double.MAX_VALUE;
			maxX = -Double.MAX_VALUE;
			minZ = Double.MAX_VALUE;
			maxZ = -Double.MAX_VALUE;
			for (double u : us) {
				for (double v : vs) {
					double x = cx + nx * u + tx * v;
					double z = cz + nz * u + tz * v;
					minX = Math.min(minX, x);
					maxX = Math.max(maxX, x);
					minZ = Math.min(minZ, z);
					maxZ = Math.max(maxZ, z);
				}
			}
		}
		int x0 = (int) Math.floor((minX - 8.0) / 16.0);
		int x1 = (int) Math.floor((maxX + 8.0) / 16.0);
		int z0 = (int) Math.floor((minZ - 8.0) / 16.0);
		int z1 = (int) Math.floor((maxZ + 8.0) / 16.0);
		double tx = -nz;
		double tz = nx;
		// half extent of a chunk square seen along the area's axes
		double s = len == 0.0 ? 8.0 : 8.0 * (Math.abs(nx) + Math.abs(nz));
		// [distance squared, chunk]
		record Hit(double d2, long pos) {
		}
		java.util.ArrayList<Hit> hits = new java.util.ArrayList<>();
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				double dx = x * 16.0 + 8.0 - cx;
				double dz = z * 16.0 + 8.0 - cz;
				boolean inside;
				if (len == 0.0) {
					inside = Math.abs(dx) <= half + 32.0 + 8.0 && Math.abs(dz) <= half + 32.0 + 8.0;
				} else {
					double u = dx * nx + dz * nz;
					double v = dx * tx + dz * tz;
					inside = u >= -BACK_BLOCKS - s && u <= depth + s && Math.abs(v) <= half + s;
				}
				if (inside) {
					hits.add(new Hit(dx * dx + dz * dz, pack(x, z)));
				}
			}
		}
		hits.sort(java.util.Comparator.comparingDouble(Hit::d2));
		for (Hit h : hits) {
			out.add(h.pos);
		}
		return out;
	}

	/** A few chunks right in front of the exit plate: when they are all loaded, the view does not need a copy. */
	public static long[] nearest(double cx, double cz, double nx, double nz) {
		double len = Math.sqrt(nx * nx + nz * nz);
		double[][] at;
		if (len < 0.5) {
			at = new double[][] {{0, 0}, {NEAREST, 0}, {-NEAREST, 0}, {0, NEAREST}, {0, -NEAREST}};
		} else {
			nx /= len;
			nz /= len;
			double side = NEAREST / 3.0;
			at = new double[][] {{0, 0}, {nx * NEAREST * 0.5, nz * NEAREST * 0.5},
					{nx * NEAREST - nz * side, nz * NEAREST + nx * side}, {nx * NEAREST + nz * side, nz * NEAREST - nx * side}};
		}
		long[] out = new long[at.length];
		for (int i = 0; i < at.length; i++) {
			out[i] = pack(Math.floorDiv((int) Math.floor(cx + at[i][0]), 16), Math.floorDiv((int) Math.floor(cz + at[i][1]), 16));
		}
		return out;
	}

	public static long pack(int x, int z) {
		return (long) x & 0xFFFFFFFFL | ((long) z & 0xFFFFFFFFL) << 32;
	}

	public static int unpackX(long p) {
		return (int) p;
	}

	public static int unpackZ(long p) {
		return (int) (p >> 32);
	}
}
