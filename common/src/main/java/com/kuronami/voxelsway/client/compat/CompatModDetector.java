package com.kuronami.voxelsway.client.compat;

import com.kuronami.voxelsway.VoxelSwayConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Resolves known compatibility mod presence once during client setup.
 */
public final class CompatModDetector {

    private static final String[] KNOWN_MOD_IDS = {
        "iris",
        "oculus",
        "sodium",
        "embeddium",
        "immediatelyfast",
        "physicsmod",
        "bannerphysics",
        "waveycapes",
        "cloth_cloaks",
        "create",
        "flywheel"
    };

    private static final Object RESOLVE_LOCK = new Object();
    private static final Map<String, Boolean> LOADED_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean resolved;
    private static volatile Predicate<String> loaderPredicate;
    private static volatile boolean iris;
    private static volatile boolean oculus;
    private static volatile boolean sodium;
    private static volatile boolean embeddium;
    private static volatile boolean immediatelyFast;
    private static volatile boolean physicsMod;
    private static volatile boolean bannerPhysics;
    private static volatile boolean waveyCapes;
    private static volatile boolean clothCloaks;
    private static volatile boolean create;
    private static volatile boolean flywheel;

    private CompatModDetector() {
    }

    /**
     * Resolves compatibility mod flags once using the loader's mod-loaded predicate.
     */
    public static void resolve(Predicate<String> isModLoaded) {
        if (isModLoaded == null) {
            return;
        }
        synchronized (RESOLVE_LOCK) {
            if (resolved) {
                return;
            }
            loaderPredicate = isModLoaded;
            LOADED_CACHE.clear();
            List<String> active = new ArrayList<>();
            for (String modId : KNOWN_MOD_IDS) {
                boolean present = false;
                try {
                    present = isModLoaded.test(modId);
                } catch (Throwable ignored) {
                    present = false;
                }
                LOADED_CACHE.put(modId, present);
                if (present) {
                    active.add(modId);
                }
            }
            iris = Boolean.TRUE.equals(LOADED_CACHE.get("iris"));
            oculus = Boolean.TRUE.equals(LOADED_CACHE.get("oculus"));
            sodium = Boolean.TRUE.equals(LOADED_CACHE.get("sodium"));
            embeddium = Boolean.TRUE.equals(LOADED_CACHE.get("embeddium"));
            immediatelyFast = Boolean.TRUE.equals(LOADED_CACHE.get("immediatelyfast"));
            physicsMod = Boolean.TRUE.equals(LOADED_CACHE.get("physicsmod"));
            bannerPhysics = Boolean.TRUE.equals(LOADED_CACHE.get("bannerphysics"));
            waveyCapes = Boolean.TRUE.equals(LOADED_CACHE.get("waveycapes"));
            clothCloaks = Boolean.TRUE.equals(LOADED_CACHE.get("cloth_cloaks"));
            create = Boolean.TRUE.equals(LOADED_CACHE.get("create"));
            flywheel = Boolean.TRUE.equals(LOADED_CACHE.get("flywheel"));
            resolved = true;

            String summary = active.isEmpty() ? "none" : String.join(", ", active);
            VoxelSwayConstants.LOGGER.info("Compat mods detected: {}", summary);
        }
    }

    public static boolean isModLoaded(String modId) {
        if (modId == null || modId.isEmpty()) {
            return false;
        }
        Boolean cached = LOADED_CACHE.get(modId);
        if (cached != null) {
            return cached;
        }
        Predicate<String> predicate = loaderPredicate;
        if (predicate == null) {
            return false;
        }
        boolean loaded;
        try {
            loaded = predicate.test(modId);
        } catch (Throwable ignored) {
            loaded = false;
        }
        LOADED_CACHE.put(modId, loaded);
        return loaded;
    }

    public static boolean hasIris() {
        return iris;
    }

    public static boolean hasOculus() {
        return oculus;
    }

    public static boolean hasSodium() {
        return sodium;
    }

    public static boolean hasEmbeddium() {
        return embeddium;
    }

    public static boolean hasImmediatelyFast() {
        return immediatelyFast;
    }

    public static boolean hasPhysicsMod() {
        return physicsMod;
    }

    public static boolean hasBannerPhysics() {
        return bannerPhysics;
    }

    public static boolean hasWaveyCapes() {
        return waveyCapes;
    }

    public static boolean hasClothCloaks() {
        return clothCloaks;
    }

    public static boolean hasCreate() {
        return create;
    }

    public static boolean hasFlywheel() {
        return flywheel;
    }
}
