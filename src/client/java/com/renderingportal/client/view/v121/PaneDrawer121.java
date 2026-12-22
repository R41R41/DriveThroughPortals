package com.renderingportal.client.view.v121;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalPlane;
import com.renderingportal.viewmath.PaneGeometry;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Draws the see-through panes of 1.21.11: for every portal plate a quad that shows either the pre-rendered view of
 * the world behind it (sampled by screen position, so the view needs no texture coordinates) or a flat colour.
 */
final class PaneDrawer121 {
	private static final Identifier VIEW_SHADER = RenderingPortalMod.id("core/portal_pane_view121");
	private static final Identifier SOLID_SHADER = RenderingPortalMod.id("core/portal_pane_solid121");

	private static final RenderPipeline VIEW_PIPELINE = viewPipeline("portal_pane_view", DepthTestFunction.LEQUAL_DEPTH_TEST);
	/** Used when the camera is close to the plate: no depth test (see {@link #NEAR_NO_DEPTH}). */
	private static final RenderPipeline VIEW_PIPELINE_NEAR = viewPipeline("portal_pane_view_near", DepthTestFunction.NO_DEPTH_TEST);

	private static RenderPipeline viewPipeline(String name, DepthTestFunction depth) {
		return RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
										.withLocation(RenderingPortalMod.id("pipeline/" + name))
					.withVertexShader(VIEW_SHADER)
					.withFragmentShader(VIEW_SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withSampler("Sampler0")
										.withDepthTestFunction(depth)
					.withDepthWrite(true)
					.withCull(false)
					.withoutBlend()
										.build());
	}

	private static final RenderPipeline SOLID_PIPELINE = solidPipeline("portal_pane_solid", DepthTestFunction.LEQUAL_DEPTH_TEST);
	private static final RenderPipeline SOLID_PIPELINE_NEAR = solidPipeline("portal_pane_solid_near", DepthTestFunction.NO_DEPTH_TEST);

	private static RenderPipeline solidPipeline(String name, DepthTestFunction depth) {
		return RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
										.withLocation(RenderingPortalMod.id("pipeline/" + name))
					.withVertexShader(SOLID_SHADER)
					.withFragmentShader(SOLID_SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
										.withDepthTestFunction(depth)
					.withDepthWrite(true)
					.withCull(false)
					.withoutBlend()
										.build());
	}

	/** Closer to the plate plane than this (blocks), the pane ignores the depth buffer: in a race frame it is hidden by something in the main depth. */
	static final double NEAR_NO_DEPTH = 3.0;

	private PaneDrawer121() {
	}

	/** A pane to draw: {@code view} is the finished view of the world behind it, or null for the flat colour. */
	record Pane(PortalPlane plate, RenderTarget view, float[] fallbackColor, boolean fullscreen) {
		Pane(PortalPlane plate, RenderTarget view, float[] fallbackColor) {
			this(plate, view, fallbackColor, false);
		}
	}

	static void draw(RenderTarget target, Matrix4f viewRotation, Vec3 cameraPos, List<Pane> panes) {
		GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		for (Pane pane : panes) {
			drawOne(target, viewRotation, cameraPos, pane, sampler);
		}
	}

	private static void drawOne(RenderTarget target, Matrix4f viewRotation, Vec3 cameraPos, Pane pane, GpuSampler sampler) {
		ByteBufferBuilder allocator = new ByteBufferBuilder(DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 24);
		MeshData mesh = null;
		try {
			BufferBuilder builder = new BufferBuilder(allocator, VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			if (pane.fullscreen()) {
				// the camera has passed the plate but the server has not answered yet: fill the whole screen
				for (Vector3f v : PaneGeometry.fullScreenCover(viewRotation)) {
					vertex(builder, v);
				}
			} else {
				Vector3f[] c = PaneGeometry.corners(pane.plate(), cameraPos);
				vertex(builder, c[0]);
				vertex(builder, c[1]);
				vertex(builder, c[2]);
				vertex(builder, c[0]);
				vertex(builder, c[2]);
				vertex(builder, c[3]);
			}
			if (pane.view() != null && !pane.fullscreen()) {
				// Right before a crossing the plate is nearer than the near plane and gets a hole; cover it.
				for (Vector3f v : PaneGeometry.nearPlaneCover(pane.plate(), cameraPos, viewRotation)) {
					vertex(builder, v);
				}
			}
			mesh = builder.build();
			if (mesh == null) {
				return;
			}
			int indexCount = mesh.drawState().indexCount();
			GpuBuffer vertexBuffer = DefaultVertexFormat.POSITION_COLOR.uploadImmediateVertexBuffer(mesh.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(mesh.drawState().mode());
			GpuBuffer indexBuffer = indices.getBuffer(indexCount);
			float[] rgb = pane.fallbackColor();
			GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(
					viewRotation, new Vector4f(rgb[0], rgb[1], rgb[2], 1.0f), new Vector3f(0.0f, 0.0f, 0.0f), new Matrix4f());
			try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
					() -> "Portal pane", target.getColorTextureView(), OptionalInt.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
				boolean near = pane.fullscreen() || Math.abs(cameraPos.subtract(pane.plate().center()).dot(pane.plate().normal())) < NEAR_NO_DEPTH;
				pass.setPipeline(pane.view() != null ? (near ? VIEW_PIPELINE_NEAR : VIEW_PIPELINE) : (near ? SOLID_PIPELINE_NEAR : SOLID_PIPELINE));
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transform);
				if (pane.view() != null) {
					pass.bindTexture("Sampler0", pane.view().getColorTextureView(), sampler);
				}
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indices.type());
				pass.drawIndexed(0, 0, indexCount, 1);
			}
		} finally {
			if (mesh != null) {
				mesh.close();
			}
			allocator.close();
		}
	}

	private static void vertex(BufferBuilder builder, Vector3f v) {
		builder.addVertex(v.x, v.y, v.z).setColor(255, 255, 255, 255);
	}
}
