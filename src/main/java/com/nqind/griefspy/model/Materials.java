package com.nqind.griefspy.model;

import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Block name → (category, flammable) from {@code model/materials.json}. Unknown names are {@code building}, not flammable. */
public final class Materials {
    public record Info(String category, boolean flammable) {}

    public static final Info UNKNOWN = new Info("building", false);

    private final Map<String, Info> byName;

    Materials(JsonObject o) {
        byName = new HashMap<>(o.size() * 2);
        for (var e : o.entrySet()) {
            JsonObject v = e.getValue().getAsJsonObject();
            byName.put(normalize(e.getKey()), new Info(v.get("category").getAsString().intern(), v.get("flammable").getAsBoolean()));
        }
    }

    public Info info(String block) {
        return byName.getOrDefault(block, UNKNOWN);
    }

    /** Lower-case namespaced id ({@code oak_planks} → {@code minecraft:oak_planks}). */
    public static String normalize(String name) {
        String s = name.trim().toLowerCase(Locale.ROOT);
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }
}
