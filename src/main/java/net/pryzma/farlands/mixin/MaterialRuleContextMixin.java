package net.pryzma.farlands.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.pryzma.farlands.gen.PrefillBuffers;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.world.level.levelgen.material.MaterialRuleContext$PrefillableDensityGetter")
public abstract class MaterialRuleContextMixin {
   @WrapOperation(
      method = "prefillIfNeeded",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;createUnpooled(I)Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;"
      ),
      require = 0
   )
   private DensityBuffer prFarlands$prefill(int size, Operation<DensityBuffer> original) {
      DensityBuffer pooled = PrefillBuffers.take(size);
      return pooled != null ? pooled : original.call(size);
   }
}
