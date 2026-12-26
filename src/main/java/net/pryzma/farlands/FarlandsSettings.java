package net.pryzma.farlands;

public final class FarlandsSettings {
   public static volatile boolean enabled = false;
   public static volatile int lodChunks = 0;
   public static volatile int requestedLodChunks = 0;
   public static volatile int serverLodLimit = Integer.MAX_VALUE;
   public static volatile FarlandsSettings.Quality quality = FarlandsSettings.Quality.HIGH;
   public static volatile int threads = defaultThreads();
   public static volatile boolean generate = true;
   public static volatile boolean vegetation = true;
   public static volatile boolean textures = true;
   public static volatile boolean fog = true;
   public static volatile int fogMode = 2;
   public static volatile boolean scaleModFog;
   public static volatile int plantDistance = -1;
   public static volatile String serverSeed = "";
   private static volatile int version;

   private FarlandsSettings() {
   }

   public static int defaultThreads() {
      return syncThreadsFor(net.pryzma.PryzmaConfig.prChunkUpdates);
   }

   public static int syncThreadsFor(int chunkUpdates) {
      int cores = Runtime.getRuntime().availableProcessors();
      int chunkThreads = net.pryzma.perf.PrChunkWorkers.threadsFor(chunkUpdates);
      int max = maxThreads();
      int available = Math.max(1, cores - chunkThreads - 2);
      int target = switch (Math.clamp(chunkUpdates, 1, 5)) {
         case 1 -> 1;
         case 2 -> Math.min(2, available);
         case 3 -> Math.min(Math.max(2, cores / 4), available);
         case 4 -> Math.min(Math.max(3, cores / 3), available);
         case 5 -> Math.min(Math.max(2, cores / 4), Math.max(1, available));
         default -> Math.min(6, available);
      };
      return Math.clamp(target, 1, max);
   }

   // Letting players drag manual LOD threads to (cores - 1) on top of Maximum chunk workers spawned
   // 45+ background threads on a 24-thread CPU and thrashed L3 cache right under the render thread.
   // Half the logical threads (= physical core count on SMT CPUs, capped at 12) is the sane ceiling.
   public static int maxThreads() {
      return maxThreadsForCores(Runtime.getRuntime().availableProcessors());
   }

   public static int maxThreadsForCores(int cores) {
      if (cores <= 4) {
         return 1;
      }
      return Math.clamp(cores / 2, 1, 12);
   }

   /** Total concurrent background worker budget across near-chunk meshing and Farlands LOD tasks. */
   public static int sharedCpuBudget() {
      int cores = Runtime.getRuntime().availableProcessors();
      return Math.max(2, cores > 4 ? cores - 2 : Math.max(1, cores / 2));
   }

   public static void limitLod(int limit) {
      serverLodLimit = limit;
      int effective = Math.min(requestedLodChunks, limit);
      if (effective != lodChunks) {
         lodChunks = effective;
         changed();
      }
   }

   public static void changed() {
      version++;
   }

   public static int version() {
      return version;
   }

   public enum Quality {
      LOW(6.0F),
      MEDIUM(4.0F),
      HIGH(3.0F),
      ULTRA(2.0F);

      public final float pixelsPerCell;

      Quality(final float pixelsPerCell) {
         this.pixelsPerCell = pixelsPerCell;
      }

      public int cellsPerLevel(int screenHeight, double fovDegrees) {
         double focal = Math.max(1, screenHeight) / (2.0 * Math.tan(Math.toRadians(Math.max(30.0, Math.min(110.0, fovDegrees))) / 2.0));
         return (int)Math.max(48L, Math.min(768L, Math.round(focal / this.pixelsPerCell)));
      }
   }
}
