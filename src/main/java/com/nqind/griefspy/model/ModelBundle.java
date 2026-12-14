package com.nqind.griefspy.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything under {@code src/main/resources/model/}, loaded once from the plugin jar. */
public final class ModelBundle {
    public final Constants constants;
    public final List<String> features;
    public final Map<String, Double> priors;
    public final Materials materials;
    public final LogRegModel logreg;
    public final XgbModel xgb;

    private ModelBundle() {
        constants = Constants.fromJson(read("constants.json").getAsJsonObject());
        features = Constants.strings(read("features.json").getAsJsonArray());
        Map<String, Double> p = new LinkedHashMap<>();
        read("priors.json").getAsJsonObject().entrySet().forEach(e -> p.put(e.getKey(), e.getValue().getAsDouble()));
        priors = Map.copyOf(p);
        materials = new Materials(read("materials.json").getAsJsonObject());
        logreg = new LogRegModel(read("model_logreg.json").getAsJsonObject(), features.size());
        xgb = new XgbModel(read("model_xgb.json").getAsJsonObject(), features.size());
    }

    public static ModelBundle load() {
        return new ModelBundle();
    }

    /** {@code xgb} or {@code logreg}. */
    public Model model(String name) {
        return switch (name) {
            case "xgb" -> xgb;
            case "logreg" -> logreg;
            default -> throw new IllegalArgumentException("unknown model '" + name + "' (expected xgb or logreg)");
        };
    }

    private static JsonElement read(String file) {
        try (InputStream in = ModelBundle.class.getResourceAsStream("/model/" + file)) {
            if (in == null) throw new IllegalStateException("model/" + file + " missing from the jar");
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
