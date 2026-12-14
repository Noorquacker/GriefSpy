package com.nqind.griefspy.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Standardised logistic regression: p = σ(intercept + Σ coef_i (x_i − mean_i) / scale_i). */
public final class LogRegModel implements Model {
    private final double[] mean, scale, coef;
    private final double intercept;

    LogRegModel(JsonObject o, int nFeatures) {
        mean = doubles(o.getAsJsonArray("mean"));
        scale = doubles(o.getAsJsonArray("scale"));
        coef = doubles(o.getAsJsonArray("coef"));
        intercept = o.get("intercept").getAsDouble();
        if (mean.length != nFeatures || scale.length != nFeatures || coef.length != nFeatures)
            throw new IllegalArgumentException("logreg size mismatch with features.json");
    }

    @Override public String name() { return "logreg"; }

    @Override
    public double predict(double[] x) {
        double z = intercept;
        for (int i = 0; i < coef.length; i++) z += coef[i] * ((x[i] - mean[i]) / scale[i]);
        return Model.sigmoid(z);
    }

    static double[] doubles(JsonArray a) {
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsDouble();
        return out;
    }
}
