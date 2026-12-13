package net.pryzma.farlands.gen;

import net.pryzma.farlands.Farlands;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;

public final class EffectiveDensity {
   private static final ThreadLocal<DensityFunction[]> CAPTURE = new ThreadLocal<>();

   private EffectiveDensity() {
   }

   public static void seen(DensityFunction density) {
      DensityFunction[] slot = CAPTURE.get();
      if (slot != null && slot[0] == null) {
         slot[0] = density;
      }
   }

   public static DensityFunction of(NoiseBasedChunkGenerator generator, GenWorld world, DensityFunction fallback) {
      DensityFunction[] slot = new DensityFunction[1];
      CAPTURE.set(slot);

      try {
         generator.getBaseColumn(0, 0, world.level, world.randomState);
      } catch (RuntimeException | LinkageError e) {
         Farlands.LOG.warn("Generator density capture failed", e);
         return fallback;
      } finally {
         CAPTURE.remove();
      }

      DensityFunction found = slot[0];
      if (found == null) {
         return fallback;
      }

      if (found != fallback) {
         Farlands.LOG.info("Distant terrain uses the generator's modified final density {}", found.getClass().getName());
      }

      return found;
   }
}
