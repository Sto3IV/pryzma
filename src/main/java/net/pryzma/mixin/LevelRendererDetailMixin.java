package net.pryzma.mixin;

import java.util.List;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.pryzma.PryzmaConfig;
import net.pryzma.render.IPrCompiledMesh;

/**
 * Phase B4: Truncates decorator draws beyond {@link PryzmaConfig#prDetailDistance} inside
 * {@code LevelRenderer.extractSectionDrawGroups}, serving main terrain (indirect/separate) and shadows uniformly.
 */
@Mixin(LevelRenderer.class)
abstract class LevelRendererDetailMixin {
    @Unique private double pryzma$detailDistSq;
    @Unique private double pryzma$camX;
    @Unique private double pryzma$camY;
    @Unique private double pryzma$camZ;
    @Unique private boolean pryzma$hideAllDetails;
    @Unique private boolean pryzma$sectionFar;
    @Unique private int pryzma$truncatedIndexCount = -1;

    @Inject(method = "extractSectionDrawGroups", at = @At("HEAD"))
    private void prSnapshotDetailCamera(boolean translucent, List<?> sectionInfos, Map<?, ?> drawGroups,
            CallbackInfoReturnable<Integer> cir) {
        this.pryzma$truncatedIndexCount = -1;
        int dist = PryzmaConfig.prDetailDistance;
        if (dist == 0) {
            this.pryzma$detailDistSq = 0.0;
            this.pryzma$hideAllDetails = false;
            this.pryzma$sectionFar = false;
            return;
        }
        if (dist < 0) {
            this.pryzma$detailDistSq = 0.0;
            this.pryzma$hideAllDetails = true;
            this.pryzma$sectionFar = true;
            return;
        }
        this.pryzma$hideAllDetails = false;
        this.pryzma$detailDistSq = (double) dist * dist;
        Vec3 cam = Minecraft.getInstance().gameRenderer.mainCamera().position();
        this.pryzma$camX = cam.x;
        this.pryzma$camY = cam.y;
        this.pryzma$camZ = cam.z;
    }

    @WrapOperation(method = "extractSectionDrawGroups", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getSectionMesh()Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh prComputeSectionFar(SectionRenderDispatcher.RenderSection section, Operation<SectionMesh> original) {
        if (this.pryzma$hideAllDetails) {
            this.pryzma$sectionFar = true;
        } else if (this.pryzma$detailDistSq > 0.0) {
            BlockPos origin = section.getRenderOrigin();
            double dx = (origin.getX() + 8.0) - this.pryzma$camX;
            double dy = (origin.getY() + 8.0) - this.pryzma$camY;
            double dz = (origin.getZ() + 8.0) - this.pryzma$camZ;
            this.pryzma$sectionFar = dx * dx + dy * dy + dz * dz > this.pryzma$detailDistSq;
        } else {
            this.pryzma$sectionFar = false;
        }
        return original.call(section);
    }

    @WrapOperation(method = "extractSectionDrawGroups", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionMesh;getSectionDraw(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)Lnet/minecraft/client/renderer/chunk/SectionMesh$SectionDraw;"))
    private SectionMesh.SectionDraw prTruncateFarDetails(SectionMesh mesh, ChunkSectionLayer layer,
            Operation<SectionMesh.SectionDraw> original) {
        this.pryzma$truncatedIndexCount = -1;
        SectionMesh.SectionDraw draw = original.call(mesh, layer);
        if (draw != null && this.pryzma$sectionFar && !draw.hasCustomIndexBuffer() && mesh instanceof IPrCompiledMesh compiled) {
            SectionMesh.SectionDraw coreDraw = compiled.pryzma$getCoreDraw(layer);
            if (coreDraw != null) {
                if (coreDraw == IPrCompiledMesh.EMPTY_DRAW) {
                    return null;
                }
                // MC 26.4 derives bakedQuadsOffset from draw.indexCount() / 6 * vertexBufferFaceSize;
                // keep the full SectionDraw for offset calculation and truncate only the submitted IndexedDraw.
                this.pryzma$truncatedIndexCount = coreDraw.indexCount();
            }
        }
        return draw;
    }

    @ModifyArg(method = "extractSectionDrawGroups", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/DynamicGpuData$IndexedDraw;<init>(IIIII)V"), index = 0)
    private int prTruncateIndexedDrawCount(int indexCount) {
        int truncated = this.pryzma$truncatedIndexCount;
        this.pryzma$truncatedIndexCount = -1;
        return truncated >= 0 ? truncated : indexCount;
    }
}
