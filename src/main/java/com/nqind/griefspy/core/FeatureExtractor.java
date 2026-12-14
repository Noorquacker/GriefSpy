package com.nqind.griefspy.core;

import com.nqind.griefspy.model.ModelBundle;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Window + history features of MODEL_SPEC §3, returned in {@code features.json} order. */
public final class FeatureExtractor {
    /** Player history as of the window start ws = wend − window_s (MODEL_SPEC §3, "History features"). */
    public record History(long firstSeen, long priorEvents, long priorActiveDays, long priorBreakOther, long sessionStart) {}

    private final List<String> order;
    private final Map<String, Double> priors;
    private final List<String> categories;
    private final double k;
    private final long windowS;

    public FeatureExtractor(ModelBundle bundle) {
        this.order = bundle.features;
        this.priors = bundle.priors;
        this.categories = bundle.constants.categories();
        this.k = bundle.constants.shrinkK();
        this.windowS = bundle.constants.windowS();
    }

    public List<String> names() {
        return order;
    }

    /**
     * @param w    the player's direct events in one world with ts in [wend − window_s, wend), any order
     * @param wend window end (exclusive)
     */
    public double[] compute(List<DirectEvent> w, long wend, History h) {
        Map<String, Double> f = new HashMap<>(order.size() * 2);
        int n = w.size();
        int nBreak = 0, nPlace = 0, brNatural = 0, brSelf = 0, brOther = 0, brEnv = 0, othRebuilt = 0, othFlammable = 0,
                othColored = 0, brNear = 0, plNear = 0, lava = 0, water = 0, fluidNear = 0, fire = 0, fireNear = 0, explosive = 0;
        double logAgeOther = 0;
        Map<String, Integer> placeCat = new HashMap<>(), breakCat = new HashMap<>(), placedBlocks = new HashMap<>();
        Set<String> victims = new HashSet<>(), mats = new HashSet<>();
        long tMin = Long.MAX_VALUE, tMax = Long.MIN_VALUE;
        int xMin = Integer.MAX_VALUE, xMax = Integer.MIN_VALUE, yMin = Integer.MAX_VALUE, yMax = Integer.MIN_VALUE,
                zMin = Integer.MAX_VALUE, zMax = Integer.MIN_VALUE;
        double sx = 0, sz = 0;
        for (DirectEvent e : w) {
            tMin = Math.min(tMin, e.ts);
            tMax = Math.max(tMax, e.ts);
            xMin = Math.min(xMin, e.x); xMax = Math.max(xMax, e.x);
            yMin = Math.min(yMin, e.y); yMax = Math.max(yMax, e.y);
            zMin = Math.min(zMin, e.z); zMax = Math.max(zMax, e.z);
            sx += e.x;
            sz += e.z;
            mats.add(e.block);
            boolean near = e.othersHere > 0;
            if (e.isBreak) {
                nBreak++;
                breakCat.merge(e.category, 1, Integer::sum);
                if (near) brNear++;
                switch (e.owner) {
                    case NATURAL -> brNatural++;
                    case SELF -> brSelf++;
                    case ENV -> brEnv++;
                    case OTHER -> {
                        brOther++;
                        if (e.rebuiltAt < wend) othRebuilt++;
                        if (e.flammable) othFlammable++;
                        if (e.category.equals("colored")) othColored++;
                        logAgeOther += Math.log1p(Math.max(e.ownerAgeS, 0) / 3600.0);
                        victims.add(e.victim);
                    }
                }
            } else {
                nPlace++;
                placeCat.merge(e.category, 1, Integer::sum);
                placedBlocks.merge(e.block, 1, Integer::sum);
                if (near) plNear++;
                if (e.block.equals("minecraft:lava")) lava++;
                if (e.block.equals("minecraft:water")) water++;
                switch (e.category) {
                    case "fluid" -> { if (near) fluidNear++; }
                    case "fire" -> { fire++; if (near) fireNear++; }
                    case "explosive" -> explosive++;
                    default -> {}
                }
            }
        }

        frac(f, "frac_break", nBreak, n);
        frac(f, "frac_break_natural", brNatural, nBreak);
        frac(f, "frac_break_self", brSelf, nBreak);
        frac(f, "frac_break_other", brOther, nBreak);
        frac(f, "frac_break_env", brEnv, nBreak);
        frac(f, "frac_other_rebuilt", othRebuilt, brOther);
        frac(f, "frac_other_flammable", othFlammable, brOther);
        frac(f, "frac_other_colored", othColored, brOther);
        frac(f, "frac_break_near_others", brNear, nBreak);
        frac(f, "frac_place_near_others", plNear, nPlace);
        for (String c : categories) {
            frac(f, "place_frac_" + c, placeCat.getOrDefault(c, 0), nPlace);
            frac(f, "break_frac_" + c, breakCat.getOrDefault(c, 0), nBreak);
        }

        double activeMin = n == 0 ? 0 : (tMax - tMin) / 60.0;
        f.put("log_n", Math.log1p(n));
        f.put("active_min", activeMin);
        f.put("rate_per_min", n / (activeMin + 1));
        f.put("log_break_other", Math.log1p(brOther));
        f.put("mean_log_age_other_h", logAgeOther / Math.max(brOther, 1));
        f.put("n_victims", (double) victims.size());
        f.put("log_lava_src", Math.log1p(lava));
        f.put("log_water_src", Math.log1p(water));
        f.put("log_fluid_near_others", Math.log1p(fluidNear));
        f.put("log_fire_place", Math.log1p(fire));
        f.put("log_fire_near_others", Math.log1p(fireNear));
        f.put("log_explosive_place", Math.log1p(explosive));
        double entropy = 0;
        for (int c : placedBlocks.values()) {
            double p = (double) c / nPlace;
            entropy -= p * Math.log(p);
        }
        f.put("place_entropy", entropy);
        f.put("n_mats", (double) mats.size());
        f.put("log_extent_xz", n == 0 ? 0 : Math.log1p(Math.max(xMax - xMin, zMax - zMin)));
        f.put("log_extent_y", n == 0 ? 0 : Math.log1p(yMax - yMin));
        double vx = 0, vz = 0;
        if (n > 1) {
            double mx = sx / n, mz = sz / n;
            for (DirectEvent e : w) {
                vx += (e.x - mx) * (e.x - mx);
                vz += (e.z - mz) * (e.z - mz);
            }
            vx /= n - 1;
            vz /= n - 1;
        }
        f.put("log_spread_xz", Math.log1p(Math.sqrt(vx + vz)));

        long ws = wend - windowS;
        f.put("log_account_age_h", Math.log1p(Math.max(ws - h.firstSeen(), 0) / 3600.0));
        f.put("log_prior_events", Math.log1p(h.priorEvents()));
        f.put("prior_active_days", (double) h.priorActiveDays());
        f.put("prior_frac_break_other", (double) h.priorBreakOther() / Math.max(h.priorEvents(), 1));
        f.put("session_min", (wend - h.sessionStart()) / 60.0);

        double[] out = new double[order.size()];
        for (int i = 0; i < out.length; i++) {
            Double v = f.get(order.get(i));
            if (v == null) throw new IllegalStateException("feature " + order.get(i) + " not computed");
            out[i] = v;
        }
        return out;
    }

    /** Shrunk fraction (num + K·prior) / (den + K). */
    private void frac(Map<String, Double> f, String name, int num, int den) {
        Double prior = priors.get(name);
        if (prior == null) throw new IllegalStateException("no prior for fraction " + name);
        f.put(name, (num + k * prior) / (den + k));
    }
}
