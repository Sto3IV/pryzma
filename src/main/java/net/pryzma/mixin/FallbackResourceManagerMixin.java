package net.pryzma.mixin;

import java.io.InputStream;
import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.pryzma.PryzmaConfig;
import net.pryzma.render.PrCustomGuis;

/**
 * Filters external resource-pack GUI assets across single lookups, resource stacks, metadata
 * probes, and atlas sprite listings whenever {@code Custom GUIs} is turned OFF.
 */
@Mixin(FallbackResourceManager.class)
public abstract class FallbackResourceManagerMixin {
    @Shadow
    @Final
    private PackType type;

    @Shadow
    public abstract java.util.stream.Stream<PackResources> listPacks();

    @WrapOperation(
        method = {
            "getResource",
            "getResourceStack"
        },
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/packs/PackResources;getResource(Lnet/minecraft/server/packs/PackType;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/server/packs/resources/IoSupplier;"
        )
    )
    private IoSupplier<InputStream> prFilterCustomGuiGet(
        PackResources pack,
        PackType packType,
        Identifier location,
        Operation<IoSupplier<InputStream>> original
    ) {
        if (PrCustomGuis.shouldSkip(packType, pack, location)) {
            return null;
        }
        return original.call(pack, packType, location);
    }

    @Inject(method = "createStackMetadataFinder", at = @At("HEAD"), cancellable = true)
    private void prFilterCustomGuiMetadata(
        Identifier location,
        int finalPackIndex,
        CallbackInfoReturnable<IoSupplier<ResourceMetadata>> cir
    ) {
        if (PryzmaConfig.prCustomGuis || this.type != PackType.CLIENT_RESOURCES || !PrCustomGuis.isGuiResource(location)) {
            return;
        }
        // Without this, a disabled user pack's .mcmeta (like custom 9-slice borders) would still cling onto the vanilla sprite underneath.
        Identifier metaLoc = location.withPath(location.getPath() + ".mcmeta");
        List<PackResources> allowedPacks = this.listPacks().filter(PrCustomGuis::isBuiltInOrModPack).toList();
        PackType packType = this.type;
        cir.setReturnValue(() -> {
            for (int i = allowedPacks.size() - 1; i >= 0; i--) {
                IoSupplier<InputStream> meta = allowedPacks.get(i).getResource(packType, metaLoc);
                if (meta != null) {
                    try (InputStream in = meta.get()) {
                        return ResourceMetadata.fromJsonStream(in);
                    }
                }
            }
            return ResourceMetadata.EMPTY;
        });
    }

    @WrapOperation(
        method = {
            "listResources",
            "listPackResources"
        },
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/packs/PackResources;listResources(Lnet/minecraft/server/packs/PackType;Ljava/lang/String;Ljava/lang/String;Lnet/minecraft/server/packs/PackResources$ResourceOutput;)V"
        )
    )
    private void prFilterCustomGuiList(
        PackResources pack,
        PackType packType,
        String namespace,
        String directory,
        PackResources.ResourceOutput output,
        Operation<Void> original
    ) {
        if (PrCustomGuis.shouldFilterPack(packType, pack)) {
            PackResources.ResourceOutput filtered = (id, supplier) -> {
                if (!PrCustomGuis.isGuiResource(id)) {
                    output.accept(id, supplier);
                }
            };
            original.call(pack, packType, namespace, directory, filtered);
            return;
        }
        original.call(pack, packType, namespace, directory, output);
    }
}
