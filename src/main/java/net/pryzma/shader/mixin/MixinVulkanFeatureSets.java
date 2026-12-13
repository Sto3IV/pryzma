package net.pryzma.shader.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Requests optional Vulkan 1.0/1.2 device features required by advanced shaderpacks
 * (vertex/fragment storage image writes such as Photon LPV voxelization and writeonly images
 * without explicit format qualifiers) when supported by the GPU.
 */
@Mixin(VulkanFeatureSets.class)
public class MixinVulkanFeatureSets {
	@Unique
	private static final FeatureSet PRYZMA_VERTEX_STORES = new FeatureSet(
		"Pryzma Vertex Pipeline Stores",
		Set.of(),
		Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "vertexPipelineStoresAndAtomics"))
	);

	@Unique
	private static final FeatureSet PRYZMA_FRAGMENT_STORES = new FeatureSet(
		"Pryzma Fragment Stores",
		Set.of(),
		Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "fragmentStoresAndAtomics"))
	);

	@Unique
	private static final FeatureSet PRYZMA_IMAGE_WRITE_NO_FORMAT = new FeatureSet(
		"Pryzma Storage Image Write Without Format",
		Set.of(),
		Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageWriteWithoutFormat"))
	);

	@Unique
	private static final FeatureSet PRYZMA_IMAGE_EXTENDED_FORMATS = new FeatureSet(
		"Pryzma Storage Image Extended Formats",
		Set.of(),
		Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageExtendedFormats"))
	);

	@Inject(method = "optionalFeatureSets", at = @At("RETURN"), cancellable = true, remap = false)
	private static void pryzma$addShaderpackOptionalFeatures(CallbackInfoReturnable<Set<FeatureSet>> cir) {
		Set<FeatureSet> merged = new ObjectOpenHashSet<>(cir.getReturnValue());
		merged.add(PRYZMA_VERTEX_STORES);
		merged.add(PRYZMA_FRAGMENT_STORES);
		merged.add(PRYZMA_IMAGE_WRITE_NO_FORMAT);
		merged.add(PRYZMA_IMAGE_EXTENDED_FORMATS);
		cir.setReturnValue(merged);
	}
}
