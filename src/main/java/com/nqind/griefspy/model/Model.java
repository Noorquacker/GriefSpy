package com.nqind.griefspy.model;

/** A trained classifier over the feature vector in {@code features.json} order. */
public interface Model {
    /** Model name as used in config.yml and constants.json ({@code xgb} or {@code logreg}). */
    String name();

    /** Grief probability for one window. */
    double predict(double[] x);

    static double sigmoid(double z) {
        return 1.0 / (1.0 + Math.exp(-z));
    }
}
