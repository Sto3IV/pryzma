package net.pryzma.shader.mixin.vertices.block_rendering;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.pryzma.shader.shaderpack.materialmap.WorldRenderingSettings;
import net.pryzma.shader.vertices.BlockContext;
import net.pryzma.shader.vertices.NormI8;
import net.pryzma.shader.vertices.NormalHelper;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Packs shader terrain attributes into the unused 8-byte alignment padding of MC 26.4's
 * vertex-pulling {@link SectionBufferBuilder} without altering face or baked-quad buffer sizes:
 * <ul>
 *   <li>Face record (32 bytes): bytes 24..27 store {@code mc_Entity} ({@code block | renderType << 16});
 *       bytes 28..31 store section-local block coords + light emission + active flag for {@code at_midBlock}.</li>
 *   <li>BakedQuad record (128 bytes = 4 x 32): corner 0 bytes 24..31 store {@code mc_midTexCoord} (midU, midV);
 *       corner 1 bytes 24..31 store packed face normal ({@code vaNormal}) and tangent ({@code at_tangent}).</li>
 * </ul>
 */
@Mixin(SectionBufferBuilder.class)
public class MixinSectionBufferBuilder {
	@Unique
	private final Vector3f pryzma$normal = new Vector3f();

	@WrapOperation(
		method = "addQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J")
	)
	private long pryzma$packFaceShaderData(ByteBufferBuilder buffer, int size, Operation<Long> original) {
		long pointer = original.call(buffer, size);
		if (size >= 32) {
			BlockContext.State s = BlockContext.current();
			if (s.active) {
				int entityPacked = (s.block & 0xFFFF) | ((s.renderType & 0xFFFF) << 16);
				int midBlockPacked = (s.localX & 0xFF)
					| ((s.localY & 0xFF) << 8)
					| ((s.localZ & 0xFF) << 16)
					| (((s.emission & 0x7F) | 0x80) << 24);
				MemoryUtil.memPutInt(pointer + 24L, entityPacked);
				MemoryUtil.memPutInt(pointer + 28L, midBlockPacked);
			} else {
				MemoryUtil.memPutInt(pointer + 24L, -1);
				MemoryUtil.memPutInt(pointer + 28L, 0);
			}
		}
		return pointer;
	}

	@WrapOperation(
		method = "writeBakedQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J")
	)
	private long pryzma$packBakedQuadShaderData(ByteBufferBuilder buffer, int size, Operation<Long> original, @Local(argsOnly = true) BakedQuad bakedQuad) {
		long pointer = original.call(buffer, size);
		int cornerSize = size / 4;
		if (cornerSize >= 32 && WorldRenderingSettings.INSTANCE.shouldUseExtendedVertexFormat()) {
			Vector3fc p0 = bakedQuad.position(0);
			Vector3fc p1 = bakedQuad.position(1);
			Vector3fc p2 = bakedQuad.position(2);
			Vector3fc p3 = bakedQuad.position(3);

			long uv0 = bakedQuad.packedUV(0);
			long uv1 = bakedQuad.packedUV(1);
			long uv2 = bakedQuad.packedUV(2);
			long uv3 = bakedQuad.packedUV(3);

			float u0 = UVPair.unpackU(uv0), v0 = UVPair.unpackV(uv0);
			float u1 = UVPair.unpackU(uv1), v1 = UVPair.unpackV(uv1);
			float u2 = UVPair.unpackU(uv2), v2 = UVPair.unpackV(uv2);
			float u3 = UVPair.unpackU(uv3), v3 = UVPair.unpackV(uv3);

			float midU = (u0 + u1 + u2 + u3) * 0.25f;
			float midV = (v0 + v1 + v2 + v3) * 0.25f;

			Vector3f n = this.pryzma$normal;
			NormalHelper.computeFaceNormalManual(
				n,
				p0.x(), p0.y(), p0.z(),
				p1.x(), p1.y(), p1.z(),
				p2.x(), p2.y(), p2.z(),
				p3.x(), p3.y(), p3.z()
			);
			int packedNormal = NormI8.pack(n.x, n.y, n.z, 0.0f);
			int packedTangent = NormalHelper.computeTangent(
				n.x, n.y, n.z,
				p0.x(), p0.y(), p0.z(), u0, v0,
				p1.x(), p1.y(), p1.z(), u1, v1,
				p2.x(), p2.y(), p2.z(), u2, v2
			);

			// Corner 0 padding: full-precision midTexCoord
			MemoryUtil.memPutFloat(pointer + 24L, midU);
			MemoryUtil.memPutFloat(pointer + 28L, midV);
			// Corner 1 padding: packed face normal + tangent
			MemoryUtil.memPutInt(pointer + cornerSize + 24L, packedNormal);
			MemoryUtil.memPutInt(pointer + cornerSize + 28L, packedTangent);
		}
		return pointer;
	}
}
