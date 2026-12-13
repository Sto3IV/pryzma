package net.pryzma.farlands.gen;

import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions.HolderHolder;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;

final class StripInterpolation implements DfRewriteRule {
   int cellXz;
   int cellY;
   boolean consistent = true;
   boolean found;

   public DensityFunction rewrite(DensityFunction function) {
      DensityFunction current = function;

      while (current instanceof HolderHolder) {
         HolderHolder holder = (HolderHolder)current;
         current = (DensityFunction)holder.function().value();
      }

      if (current instanceof UpscaleFunction upscale) {
         this.record(Math.max(upscale.x().cellSize(), upscale.z().cellSize()), upscale.y().cellSize());
         return this.rewrite(upscale.input());
      } else {
         return current.rewriteChildren(this);
      }
   }

   private void record(int xz, int y) {
      if (!this.found) {
         this.found = true;
         this.cellXz = xz;
         this.cellY = y;
      } else {
         if (xz != this.cellXz || y != this.cellY) {
            this.consistent = false;
         }

         this.cellXz = Math.max(this.cellXz, xz);
         this.cellY = Math.max(this.cellY, y);
      }
   }
}
