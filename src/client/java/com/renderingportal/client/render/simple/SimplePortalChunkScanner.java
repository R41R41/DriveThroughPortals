package com.renderingportal.client.render.simple;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * 仮想カメラ周辺の可視チャンクを列挙するヘルパー。
 *
 * <p>V1 では portal の cone 内に厳密に入っているかではなく、
 * **カメラ位置を中心とする半径 N チャンクの正方形**を返す素朴な実装。
 *
 * <p>後の最適化候補:
 * <ul>
 *   <li>portal 平面を near plane として frustum culling</li>
 *   <li>chunk visibility graph（vanilla の {@code SectionedView} 相当）</li>
 *   <li>occluded chunk skip</li>
 * </ul>
 */
public final class SimplePortalChunkScanner {
	/** デフォルト走査半径（チャンク単位）。 */
	public static final int DEFAULT_RADIUS = 6;

	private SimplePortalChunkScanner() {
	}

	/**
	 * カメラ位置から半径 {@code radius} チャンクの正方形範囲を返す。
	 *
	 * @param cameraPos カメラのワールド座標
	 * @param radius    チャンク半径（中心を含む奇数化される）
	 * @return chunk 座標のリスト
	 */
	public static List<ChunkPos> scan(Vec3 cameraPos, int radius) {
		int cx = (int) Math.floor(cameraPos.x) >> 4;
		int cz = (int) Math.floor(cameraPos.z) >> 4;
		int r = Math.max(1, radius);
		List<ChunkPos> out = new ArrayList<>((2 * r + 1) * (2 * r + 1));
		for (int dz = -r; dz <= r; dz++) {
			for (int dx = -r; dx <= r; dx++) {
				out.add(new ChunkPos(cx + dx, cz + dz));
			}
		}
		return out;
	}
}
