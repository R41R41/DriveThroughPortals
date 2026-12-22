package com.renderingportal.client.view.v26;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalPlane;
import com.renderingportal.client.view.PortalViewContext;
import com.renderingportal.viewmath.PaneGeometry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Draws the see-through panes: for every portal plate a quad that shows either the pre-rendered view of the world
 * behind it (sampled by screen position, so the view needs no texture coordinates) or a flat colour.
 *
 * <p>Only the abstract render pass API is used ({@code RenderPass}, {@code RenderPipeline}), so the same code runs
 * on the Vulkan and on the OpenGL backend.
 */
final class PaneDrawer26 {
	private static final RenderPipeline VIEW_PIPELINE = viewPipeline("portal_pane_view", CompareOp.GREATER_THAN_OR_EQUAL);
	/** Used when the camera is close to the plate: no depth test (see {@link #NEAR_NO_DEPTH}). */
	private static final RenderPipeline VIEW_PIPELINE_NEAR = viewPipeline("portal_pane_view_near", CompareOp.ALWAYS_PASS);

	private static RenderPipeline viewPipeline(String name, CompareOp compare) {
		return RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
			.withLocation(RenderingPortalMod.id("pipeline/" + name))
			.withVertexShader(RenderingPortalMod.id("core/portal_pane_view"))
			.withFragmentShader(RenderingPortalMod.id("core/portal_pane_view"))
			.withColorTargetState(ColorTargetState.DEFAULT)
			.withCull(false)
			.withVertexBinding(0, DefaultVertexFormat.POSITION)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withDepthStencilState(new DepthStencilState(compare, true))
			.build();
	}

	private static final RenderPipeline SOLID_PIPELINE = solidPipeline("portal_pane_solid", CompareOp.GREATER_THAN_OR_EQUAL);
	private static final RenderPipeline SOLID_PIPELINE_NEAR = solidPipeline("portal_pane_solid_near", CompareOp.ALWAYS_PASS);

	private static RenderPipeline solidPipeline(String name, CompareOp compare) {
		return RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
			.withLocation(RenderingPortalMod.id("pipeline/" + name))
			.withVertexShader(RenderingPortalMod.id("core/portal_pane_solid"))
			.withFragmentShader(RenderingPortalMod.id("core/portal_pane_solid"))
			.withColorTargetState(ColorTargetState.DEFAULT)
			.withCull(false)
			.withVertexBinding(0, DefaultVertexFormat.POSITION)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withDepthStencilState(new DepthStencilState(compare, true))
			.build();
	}

	/** Closer to the plate plane than this (blocks), the pane ignores the depth buffer: in a race frame it is hidden by something in the main depth. */
	static final double NEAR_NO_DEPTH = 3.0;
	private static final String DEBUG_SHOTS = System.getProperty("renderingportal.debugShots", "");
	private static int debugShotCounter;

	private static ByteBufferBuilder meshBuffer;
	private static final List<GpuBuffer> BUFFERS_IN_FLIGHT = new ArrayList<>();

	private PaneDrawer26() {
	}

	/** A pane to draw: {@code view} is the finished view of the world behind it, or null for the flat colour. */
	record Pane(PortalPlane plate, RenderTarget view, float[] fallbackColor, boolean fullscreen) {
		Pane(PortalPlane plate, RenderTarget view, float[] fallbackColor) {
			this(plate, view, fallbackColor, false);
		}
	}

	/** Frees the vertex buffers of the previous frame. */
	static void endFrame() {
		for (GpuBuffer buffer : BUFFERS_IN_FLIGHT) {
			buffer.close();
		}
		BUFFERS_IN_FLIGHT.clear();
	}

	static void close() {
		endFrame();
		if (meshBuffer != null) {
			meshBuffer.close();
			meshBuffer = null;
		}
	}

	/**
	 * @param target       the target the panes are drawn into (the main target, or a view's target for nested panes)
	 * @param viewRotation world-to-eye rotation of the camera that draws
	 * @param cameraPos    its position
	 */
	static void draw(RenderTarget target, Matrix4f viewRotation, Vec3 cameraPos, List<Pane> panes) {
		if (panes.isEmpty()) {
			return;
		}
		if (meshBuffer == null) {
			meshBuffer = new ByteBufferBuilder(2048);
		}
		GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		for (Pane pane : panes) {
			drawOne(target, viewRotation, cameraPos, pane, sampler);
		}
		if (PortalViewContext.DEBUG_PANES && !DEBUG_SHOTS.isEmpty() && com.renderingportal.client.view.v26.PortalViews26.activeTarget() == null) {
			double d = Math.abs(cameraPos.subtract(panes.get(0).plate().center()).dot(panes.get(0).plate().normal()));
			if (d < 2.0) {
				final String name = String.format("after_draw_%05d_%.2f.png", debugShotCounter++, d);
				net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
					try (image) {
						image.writeToFile(java.nio.file.Path.of(DEBUG_SHOTS).resolve(name));
					} catch (java.io.IOException e) {
						// dev only
					}
				});
			}
		}
	}

	private static void drawOne(RenderTarget target, Matrix4f viewRotation, Vec3 cameraPos, Pane pane, GpuSampler sampler) {
		try {
			BufferBuilder builder = new BufferBuilder(meshBuffer, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION);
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
			if (PortalViewContext.DEBUG_PANES) {
				RenderingPortalMod.LOGGER.info("[pane-debug] draw view={} cover={}", pane.view() != null, PaneGeometry.nearPlaneCover(pane.plate(), cameraPos, viewRotation).size());
			}
			if (pane.view() != null && !pane.fullscreen()) {
				// Right before a crossing the plate is nearer than the near plane and gets a hole; cover it.
				for (Vector3f v : PaneGeometry.nearPlaneCover(pane.plate(), cameraPos, viewRotation)) {
					vertex(builder, v);
				}
			}
			MeshData mesh = builder.build();
			if (mesh == null) {
				return;
			}
			try (mesh) {
				int vertexCount = mesh.drawState().vertexCount();
				GpuBuffer vertexBuffer = RenderSystem.getDevice().createBuffer(() -> "Portal pane mesh", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
				BUFFERS_IN_FLIGHT.add(vertexBuffer);
				RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.TRIANGLES);
				GpuBuffer indexBuffer = indices.getBuffer(vertexCount);

				float[] rgb = pane.fallbackColor();
				Vector4f modulator = new Vector4f(rgb[0], rgb[1], rgb[2], 1.0f);
				GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(viewRotation), modulator);

				try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
						() -> "Portal pane", RenderPassLayouts.COLOR_DEPTH, target.getColorTextureView(), Optional.empty(),
						target.getDepthTextureView(), OptionalDouble.empty())) {
					boolean near = pane.fullscreen() || Math.abs(cameraPos.subtract(pane.plate().center()).dot(pane.plate().normal())) < NEAR_NO_DEPTH;
					RenderPipeline pipeline = pane.view() != null ? (near ? VIEW_PIPELINE_NEAR : VIEW_PIPELINE) : (near ? SOLID_PIPELINE_NEAR : SOLID_PIPELINE);
					pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
					RenderSystem.bindDefaultUniforms(pass);
					pass.setUniform("DynamicTransforms", transform);
					if (pane.view() != null) {
						pass.setUniform("Sampler0", pane.view().getColorTextureView(), sampler);
					}
					pass.setVertexBuffer(0, vertexBuffer.slice());
					pass.setIndexBuffer(indexBuffer, indices.type());
					pass.drawIndexed(vertexCount, 1, 0, 0, 0);
				}
			}
		} finally {
			meshBuffer.clear();
		}
	}

	private static void vertex(BufferBuilder builder, Vector3f v) {
		builder.addVertex(v.x, v.y, v.z);
	}
}
