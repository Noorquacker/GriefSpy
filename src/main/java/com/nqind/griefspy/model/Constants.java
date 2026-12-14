package com.nqind.griefspy.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Numbers from {@code model/constants.json}; see docs/MODEL_SPEC.md. */
public record Constants(
        long windowS,
        long strideS,
        int minEvents,
        int cell,
        double shrinkK,
        long smoothS,
        long sessionGapS,
        int fluidCellSize,
        long fluidWindowS,
        Set<String> fluids,
        Set<String> fluidProducts,
        Set<String> washableCategories,
        List<String> categories,
        List<String> defaultSharedBlocks,
        List<String> defaultTerraformers,
        Map<String, Map<String, Thresholds>> thresholds) {

    /** constants.json {@code notify} (drives the warn action) and {@code action} (drives the ban action). */
    public record Thresholds(double warn, double ban) {}

    public Thresholds thresholds(String model, boolean smoothed) {
        Map<String, Thresholds> m = thresholds.get(model);
        if (m == null) throw new IllegalArgumentException("no thresholds for model " + model);
        return m.get(smoothed ? "smooth" : "raw");
    }

    static Constants fromJson(JsonObject o) {
        JsonObject fc = o.getAsJsonObject("fluid_collapse");
        Map<String, Map<String, Thresholds>> th = new TreeMap<>();
        for (var model : o.getAsJsonObject("thresholds").entrySet()) {
            Map<String, Thresholds> modes = new TreeMap<>();
            for (var mode : model.getValue().getAsJsonObject().entrySet()) {
                JsonObject t = mode.getValue().getAsJsonObject();
                modes.put(mode.getKey(), new Thresholds(t.get("notify").getAsDouble(), t.get("action").getAsDouble()));
            }
            th.put(model.getKey(), Map.copyOf(modes));
        }
        return new Constants(
                o.get("window_s").getAsLong(),
                o.get("stride_s").getAsLong(),
                o.get("min_events").getAsInt(),
                o.get("cell").getAsInt(),
                o.get("shrink_k").getAsDouble(),
                o.get("smooth_s").getAsLong(),
                o.get("session_gap_s").getAsLong(),
                fc.get("radius_cells").getAsInt(),
                fc.get("window_s").getAsLong(),
                namespaced(fc.getAsJsonArray("fluids")),
                namespaced(fc.getAsJsonArray("products")),
                Set.copyOf(strings(fc.getAsJsonArray("washable_categories"))),
                strings(o.getAsJsonArray("categories")),
                strings(o.getAsJsonArray("default_shared_blocks")),
                strings(o.getAsJsonArray("default_terraformers")),
                Map.copyOf(th));
    }

    static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>(a.size());
        a.forEach(e -> out.add(e.getAsString()));
        return List.copyOf(out);
    }

    private static Set<String> namespaced(JsonArray a) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : strings(a)) out.add(Materials.normalize(s));
        return Set.copyOf(out);
    }
}
