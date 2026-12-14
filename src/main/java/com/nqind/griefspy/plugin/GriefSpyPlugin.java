package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.Alert;
import com.nqind.griefspy.core.DirectEvent;
import com.nqind.griefspy.core.Engine;
import com.nqind.griefspy.core.PreInstallHistory;
import com.nqind.griefspy.core.Settings;
import com.nqind.griefspy.model.ModelBundle;
import com.nqind.griefspy.store.SqliteStore;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Wiring: config, model bundle, SQLite store, the engine and its single worker thread, listeners and /griefspy.
 * Threads: event listeners (main) only enqueue; the "GriefSpy-worker" thread annotates, scores (every 60 s on the
 * grid), flushes the store and talks to CoreProtect; ban commands and chat messages go back to the main thread.
 */
public final class GriefSpyPlugin extends JavaPlugin implements TabExecutor {
    /** Score a grid minute this many seconds after it ends, so actions from its last second are already queued. */
    private static final long GRACE_S = 2;

    private ModelBundle bundle;
    private volatile GriefSpyConfig config;
    private volatile DiscordWebhook webhook;
    private SqliteStore store;
    private Engine engine;
    private AlertHandler alerts;
    private ScheduledExecutorService worker;

    private static long now() {
        return System.currentTimeMillis() / 1000;
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        bundle = ModelBundle.load();
        config = loadConfig();
        webhook = newWebhook(config);
        store = new SqliteStore(getDataFolder().toPath().resolve(config.storageFile()), config.blockCache(), config.cubeCache());
        alerts = new AlertHandler(this, () -> config, () -> webhook);
        PreInstallHistory cp = coreProtect(config);
        engine = new Engine(bundle, store, config.settings(), config.rules(), cp, alerts::handle, getLogger(), now());
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "GriefSpy-worker");
            t.setDaemon(true);
            return t;
        });
        worker.scheduleWithFixedDelay(safe("scoring", () -> engine.tick(now(), GRACE_S)), 1, 1, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(safe("flush", engine::flush), 10, 10, TimeUnit.SECONDS);

        Supplier<GriefSpyConfig> cfg = () -> config;
        getServer().getPluginManager().registerEvents(new CaptureListener(engine, cfg), this);
        PluginCommand cmd = getCommand("griefspy");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        for (Player p : Bukkit.getOnlinePlayers()) engine.submit(new Engine.Seen(p.getUniqueId(), p.getName(), p.getFirstPlayed() / 1000));
        getLogger().info(describe(config) + (cp == null ? " coreprotect=off" : " coreprotect=on"));
    }

    @Override
    public void onDisable() {
        if (worker == null) return;
        worker.shutdown();
        try {
            if (!worker.awaitTermination(15, TimeUnit.SECONDS)) getLogger().warning("worker did not stop in time");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // The worker is gone, so this thread now owns the engine and store.
        try {
            engine.drain();
            store.close();
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "could not save GriefSpy history", e);
        }
        worker = null;
    }

    private Runnable safe(String what, Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (Throwable t) {
                getLogger().log(Level.SEVERE, "GriefSpy " + what + " task failed", t);
            }
        };
    }

    private GriefSpyConfig loadConfig() {
        GriefSpyConfig c = GriefSpyConfig.parse(getConfig(), bundle.constants);
        c.warnings().forEach(w -> getLogger().warning("config.yml: " + w));
        return c;
    }

    private DiscordWebhook newWebhook(GriefSpyConfig c) {
        return new DiscordWebhook(c.webhookUrl(), c.webhookUsername(), c.webhookMention(), c.webhookMaxActions(), getLogger());
    }

    private PreInstallHistory coreProtect(GriefSpyConfig c) {
        return c.coreprotect() ? CoreProtectHistory.hook(c.coreprotectLookupS(), getLogger()) : null;
    }

    private static String describe(GriefSpyConfig c) {
        Settings s = c.settings();
        return String.format(Locale.ROOT, "model=%s score=%s warn>=%.4f%s ban>=%.4f%s cooldown=%dmin worlds=%s webhook=%s%s%s",
                s.model(), s.scoreMode(), s.warnThreshold(), s.warnEnabled() ? "" : "(off)", s.banThreshold(),
                s.banEnabled() ? "" : "(off)", s.cooldownS() / 60, s.worlds(), c.webhookUrl().isEmpty() ? "none" : "set",
                s.dryRun() ? " DRY-RUN" : "", s.debug() ? " debug" : "");
    }

    // ------------------------------------------------------------------ /griefspy

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "score" -> {
                if (args.length < 2) {
                    sender.sendMessage("Usage: /" + label + " score <player>");
                    return true;
                }
                engine.report(args[1], now()).forEach(sender::sendMessage);
            }
            case "status" -> {
                sender.sendMessage("GriefSpy " + getPluginMeta().getVersion() + ": " + describe(config));
                sender.sendMessage(engine.status());
            }
            case "reload" -> {
                reloadConfig();
                GriefSpyConfig c = loadConfig();
                PreInstallHistory cp = coreProtect(c);
                config = c;
                webhook = newWebhook(c);
                try {
                    worker.execute(safe("reload", () -> engine.configure(c.settings(), c.rules(), cp)));
                } catch (RejectedExecutionException e) {
                    sender.sendMessage("GriefSpy is shutting down.");
                    return true;
                }
                sender.sendMessage("GriefSpy reloaded: " + describe(c) + (cp == null ? "" : " coreprotect=on")
                        + (c.warnings().isEmpty() ? "" : " (" + c.warnings().size() + " config warning(s), see console)"));
            }
            case "testwebhook" -> {
                Alert a = testAlert(args.length > 1 ? args[1] : "TestGriefer");
                if (!webhook.configured()) sender.sendMessage("webhook.url is empty: the test alert is only logged.");
                else sender.sendMessage("Sending a test warning to the webhook...");
                alerts.handle(a).thenAccept(code -> {
                    String msg = code > 0 ? "Test webhook answered HTTP " + code : "Test webhook not sent (see console)";
                    getLogger().info(msg);
                    if (sender instanceof Player) Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(msg));
                });
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private Alert testAlert(String name) {
        long t = now();
        List<DirectEvent> ev = new ArrayList<>();
        String world = Bukkit.getWorlds().isEmpty() ? "world" : Bukkit.getWorlds().getFirst().getName();
        for (int i = 0; i < 5; i++)
            ev.add(new DirectEvent(t - 50 + 10 * i, world, 100 + i, 64, -200, true, "minecraft:oak_planks", "building", true,
                    DirectEvent.Owner.OTHER, 86400, "SomeBuilder", 12));
        Settings s = config.settings();
        return new Alert(Alert.Type.WARN, UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes()), name, world, t, s.model(),
                s.scoreMode(), s.warnThreshold(), s.warnThreshold(), s.warnThreshold(), s.warnThreshold(), ev, false, true);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>();
            for (String s : List.of("score", "status", "reload", "testwebhook"))
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("score")) {
            List<String> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers())
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
            return out;
        }
        return List.of();
    }
}
