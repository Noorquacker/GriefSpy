package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.Alert;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Acts on engine decisions. Called on the worker thread: logging and the webhook run right there (the webhook is
 * asynchronous anyway); chat notifications and the ban command are handed to the main thread.
 */
final class AlertHandler {
    private final Plugin plugin;
    private final Supplier<GriefSpyConfig> config;
    private final Supplier<DiscordWebhook> webhook;

    AlertHandler(Plugin plugin, Supplier<GriefSpyConfig> config, Supplier<DiscordWebhook> webhook) {
        this.plugin = plugin;
        this.config = config;
        this.webhook = webhook;
    }

    /** @return the webhook's HTTP status (−1: not configured or failed) */
    CompletableFuture<Integer> handle(Alert a) {
        GriefSpyConfig cfg = config.get();
        String summary = summary(a);
        plugin.getLogger().warning(summary);
        DiscordWebhook hook = webhook.get();
        CompletableFuture<Integer> sent = hook.send(a);
        if (!hook.configured()) plugin.getLogger().info("(no webhook.url configured; alert only logged)");

        if (!plugin.isEnabled()) return sent;
        String banCmd = a.type() == Alert.Type.BAN && !a.dryRun() && !a.test()
                ? cfg.banCommandFor(a.name(), a.player().toString(), a.world(), a.score(), a.model()) : null;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (cfg.notifyInGame()) {
                Component msg = Component.text("[GriefSpy] ", NamedTextColor.RED)
                        .append(Component.text(summary, a.type() == Alert.Type.BAN ? NamedTextColor.RED : NamedTextColor.YELLOW));
                for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission("griefspy.notify")) p.sendMessage(msg);
            }
            if (banCmd != null) {
                plugin.getLogger().warning("Running: /" + banCmd);
                boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), banCmd);
                if (!ok) plugin.getLogger().severe("Ban command failed or unknown: /" + banCmd);
            }
        });
        return sent;
    }

    static String summary(Alert a) {
        String what = switch (a.type()) {
            case WARN -> "suspected of griefing";
            case BAN -> a.dryRun() ? "would be auto-banned (dry-run)" : "auto-banned for griefing";
        };
        String where = "";
        if (!a.events().isEmpty()) {
            var e = a.events().getLast();
            where = String.format(Locale.ROOT, " near %d %d %d", e.x, e.y, e.z);
        }
        return String.format(Locale.ROOT, "%s%s %s in %s%s: %s %s score %.3f >= %.3f (raw %.3f, 5-min mean %.3f, %d actions)",
                a.test() ? "[TEST] " : "", a.name(), what, a.world(), where, a.model(), a.mode(), a.score(), a.threshold(),
                a.raw(), a.smoothed(), a.events().size());
    }
}
