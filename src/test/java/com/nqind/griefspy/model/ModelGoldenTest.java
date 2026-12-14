package com.nqind.griefspy.model;

import com.google.gson.JsonObject;
import com.nqind.griefspy.Golden;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Acceptance (a): both models reproduce p_logreg / p_xgb of all golden windows within 1e-5. */
class ModelGoldenTest {
    private static final ModelBundle B = ModelBundle.load();

    @Test
    void bothModelsReproduceGoldenProbabilities() {
        List<JsonObject> rows = Golden.windows();
        assertEquals(852, rows.size());
        double maxLog = 0, maxXgb = 0;
        for (JsonObject r : rows) {
            double[] x = Golden.doubles(r.get("x"));
            assertEquals(B.features.size(), x.length);
            double el = Math.abs(B.logreg.predict(x) - r.get("p_logreg").getAsDouble());
            double ex = Math.abs(B.xgb.predict(x) - r.get("p_xgb").getAsDouble());
            maxLog = Math.max(maxLog, el);
            maxXgb = Math.max(maxXgb, ex);
            assertTrue(el < 1e-5, () -> "logreg mismatch for " + r.get("player") + " " + r.get("wend") + ": " + el);
            assertTrue(ex < 1e-5, () -> "xgb mismatch for " + r.get("player") + " " + r.get("wend") + ": " + ex);
        }
        System.out.printf("[golden models] %d windows, max |dp| logreg=%.3e xgb=%.3e%n", rows.size(), maxLog, maxXgb);
    }

    @Test
    void modelSwitchByName() {
        assertEquals("xgb", B.model("xgb").name());
        assertEquals("logreg", B.model("logreg").name());
    }

    @Test
    void materialsDefaultToBuilding() {
        assertEquals("fluid", B.materials.info("minecraft:lava").category());
        assertEquals("explosive", B.materials.info("minecraft:tnt").category());
        assertEquals(Materials.UNKNOWN, B.materials.info("minecraft:definitely_not_a_block"));
    }
}
