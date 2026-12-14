package com.nqind.griefspy.core;

import com.nqind.griefspy.model.Materials;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Owner overrides of MODEL_SPEC §2: {@code shared-blocks} (breaking someone else's block of these types is natural) and
 * {@code terraformers} (terrain-category blocks they placed count as natural ground).
 */
public final class OwnerRules {
    private final Set<String> sharedBlocks = new HashSet<>();
    private final Set<String> terraformers = new HashSet<>();

    /** @param terraformers player names (case-insensitive) or UUIDs */
    public OwnerRules(Collection<String> sharedBlocks, Collection<String> terraformers) {
        for (String b : sharedBlocks) this.sharedBlocks.add(Materials.normalize(b));
        for (String t : terraformers) this.terraformers.add(t.trim().toLowerCase(Locale.ROOT));
    }

    public boolean isShared(String block) {
        return sharedBlocks.contains(block);
    }

    public boolean isTerraformer(UUID uuid, String name) {
        return (uuid != null && terraformers.contains(uuid.toString()))
                || (name != null && terraformers.contains(name.toLowerCase(Locale.ROOT)));
    }
}
