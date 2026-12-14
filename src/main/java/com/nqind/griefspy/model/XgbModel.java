package com.nqind.griefspy.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Gradient-boosted trees, split comparisons in float32 exactly like XGBoost: p = σ(base_margin + Σ leaves). */
public final class XgbModel implements Model {
    private record Tree(int[] left, int[] right, int[] feature, float[] threshold, float[] leaf) {}

    private final Tree[] trees;
    private final double baseMargin;

    XgbModel(JsonObject o, int nFeatures) {
        baseMargin = o.get("base_margin").getAsDouble();
        JsonArray ts = o.getAsJsonArray("trees");
        trees = new Tree[ts.size()];
        for (int i = 0; i < trees.length; i++) {
            JsonObject t = ts.get(i).getAsJsonObject();
            Tree tree = new Tree(ints(t.getAsJsonArray("left")), ints(t.getAsJsonArray("right")),
                    ints(t.getAsJsonArray("feature")), floats(t.getAsJsonArray("threshold")), floats(t.getAsJsonArray("leaf")));
            for (int n = 0; n < tree.left.length; n++)
                if (tree.left[n] != -1 && (tree.feature[n] < 0 || tree.feature[n] >= nFeatures))
                    throw new IllegalArgumentException("tree " + i + " node " + n + " uses feature " + tree.feature[n]);
            trees[i] = tree;
        }
    }

    @Override public String name() { return "xgb"; }

    @Override
    public double predict(double[] x) {
        float[] xf = new float[x.length];
        for (int i = 0; i < x.length; i++) xf[i] = (float) x[i];
        double margin = baseMargin;
        for (Tree t : trees) {
            int node = 0;
            while (t.left[node] != -1) node = xf[t.feature[node]] < t.threshold[node] ? t.left[node] : t.right[node];
            margin += t.leaf[node];
        }
        return Model.sigmoid(margin);
    }

    private static int[] ints(JsonArray a) {
        int[] out = new int[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsInt();
        return out;
    }

    private static float[] floats(JsonArray a) {
        float[] out = new float[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = (float) a.get(i).getAsDouble();
        return out;
    }
}
