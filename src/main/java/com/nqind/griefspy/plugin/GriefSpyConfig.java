package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.OwnerRules;
import com.nqind.griefspy.core.Settings;
import com.nqind.griefspy.model.Constants;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** config.yml, parsed and validated. Problems become {@link #warnings} and fall back to defaults. */
public record GriefSpyConfig(
        Settings settings,
        OwnerRules rules,
        String banCommand,
        String webhookUrl,
        String webhookUsername,
        String webhookMention,
        int webhookMaxActions,
        boolean notifyInGame,
        boolean coreprotect,
        long coreprotectLookupS,
        String storageFile,
        int blockCache,
        int cubeCache,
        List<String> warnings) {

    public static GriefSpyConfig parse(ConfigurationSection cfg, Constants c) {
        List<String> warnings = new ArrayList<>();
        String model = cfg.getString("model", "logreg").trim().toLowerCase(Locale.ROOT);
        if (!model.equals("xgb") && !model.equals("logreg")) {
            warnings.add("model must be xgb or logreg, got '" + model + "'; using logreg");
            model = "logreg";
        }
        String mode = cfg.getString("score", "smoothed").trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("smoothed") && !mode.equals("raw")) {
            warnings.add("score must be smoothed or raw, got '" + mode + "'; using smoothed");
            mode = "smoothed";
        }
        boolean smoothed = mode.equals("smoothed");
        Constants.Thresholds def = c.thresholds(model, smoothed);
        double warn = threshold(cfg, "thresholds.warn", def.warn(), warnings);
        double ban = threshold(cfg, "thresholds.ban", def.ban(), warnings);
        if (ban < warn) warnings.add("thresholds.ban (" + ban + ") is below thresholds.warn (" + warn + "): every warning will be a ban");

        long cooldownMin = cfg.getLong("cooldown-minutes", 15);
        if (cooldownMin < 0) {
            warnings.add("cooldown-minutes must be >= 0; using 15");
            cooldownMin = 15;
        }
        Set<String> worlds = lower(cfg.getStringList("worlds"));
        if (!cfg.isSet("worlds")) worlds.add("*");
        if (worlds.isEmpty()) warnings.add("worlds is empty: GriefSpy is watching nothing (use \"*\" for all worlds)");

        Settings settings = new Settings(model, smoothed, warn, ban,
                cfg.getBoolean("warn.enabled", true), cfg.getBoolean("ban.enabled", true), cooldownMin * 60,
                cfg.getBoolean("dry-run", false), cfg.getBoolean("debug", false), Set.copyOf(worlds),
                Set.copyOf(lower(cfg.getStringList("bypass"))));
        List<String> shared = cfg.isSet("shared-blocks") ? cfg.getStringList("shared-blocks") : c.defaultSharedBlocks();
        List<String> terra = cfg.isSet("terraformers") ? cfg.getStringList("terraformers") : c.defaultTerraformers();

        String url = cfg.getString("webhook.url", "").trim();
        if (!url.isEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
            warnings.add("webhook.url is not an http(s) URL; webhook disabled");
            url = "";
        }
        int lookupDays = cfg.getInt("coreprotect.lookup-days", 0);
        return new GriefSpyConfig(settings, new OwnerRules(shared, terra),
                cfg.getString("ban.command", "ban {player} GriefSpy: automatic grief detection"),
                url, cfg.getString("webhook.username", "GriefSpy"), cfg.getString("webhook.mention", ""),
                Math.max(0, cfg.getInt("webhook.max-actions", 10)), cfg.getBoolean("notify-in-game", true),
                cfg.getBoolean("coreprotect.enabled", true), Math.max(0, lookupDays) * 86400L,
                cfg.getString("storage.file", "griefspy.db"), Math.max(1000, cfg.getInt("storage.block-cache", 500000)),
                Math.max(1000, cfg.getInt("storage.cube-cache", 100000)), List.copyOf(warnings));
    }

    private static double threshold(ConfigurationSection cfg, String path, double def, List<String> warnings) {
        Object v = cfg.get(path);
        if (v == null || (v instanceof String s && s.trim().equalsIgnoreCase("default"))) return def;
        if (v instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1) return n.doubleValue();
        warnings.add(path + " must be a number in [0, 1] or \"default\", got '" + v + "'; using " + def);
        return def;
    }

    private static Set<String> lower(List<String> in) {
        Set<String> out = new HashSet<>();
        for (String s : in) out.add(s.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    /** {@code ban.command} with placeholders filled in. */
    public String banCommandFor(String player, String uuid, String world, double score, String model) {
        String cmd = banCommand.replace("{player}", player).replace("{uuid}", uuid).replace("{world}", world)
                .replace("{score}", String.format(Locale.ROOT, "%.3f", score)).replace("{model}", model);
        return cmd.startsWith("/") ? cmd.substring(1) : cmd;
    }
}
