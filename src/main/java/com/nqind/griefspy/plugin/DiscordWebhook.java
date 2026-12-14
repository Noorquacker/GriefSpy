package com.nqind.griefspy.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.nqind.griefspy.core.Alert;
import com.nqind.griefspy.core.DirectEvent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Posts alerts to a Discord webhook with java.net.http, asynchronously. Failures are logged, never thrown. */
public final class DiscordWebhook {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private final String url, username, mention;
    private final int maxActions;
    private final Logger log;

    public DiscordWebhook(String url, String username, String mention, int maxActions, Logger log) {
        this.url = url;
        this.username = username;
        this.mention = mention;
        this.maxActions = maxActions;
        this.log = log;
    }

    public boolean configured() {
        return !url.isEmpty();
    }

    /** Sends the alert; the future completes with the HTTP status, or −1 on failure / no URL (never exceptionally). */
    public CompletableFuture<Integer> send(Alert a) {
        if (!configured()) return CompletableFuture.completedFuture(-1);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("User-Agent", "GriefSpy")
                .POST(HttpRequest.BodyPublishers.ofString(payload(a).toString()))
                .build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).handle((resp, err) -> {
            if (err != null) {
                log.log(Level.WARNING, "Discord webhook failed for " + a.name() + ": " + err);
                return -1;
            }
            if (resp.statusCode() / 100 != 2)
                log.warning("Discord webhook answered HTTP " + resp.statusCode() + " for " + a.name() + ": " + truncate(resp.body(), 300));
            return resp.statusCode();
        });
    }

    JsonObject payload(Alert a) {
        JsonObject o = new JsonObject();
        o.addProperty("username", username);
        if (!mention.isEmpty()) o.addProperty("content", mention);
        JsonObject embed = new JsonObject();
        embed.addProperty("title", title(a));
        embed.addProperty("color", a.type() == Alert.Type.BAN ? (a.dryRun() ? 0xE67E22 : 0xC0392B) : 0xF1C40F);
        embed.addProperty("description", description(a));
        embed.addProperty("timestamp", Instant.ofEpochSecond(a.wend()).toString());
        JsonArray fields = new JsonArray();
        field(fields, "Player", a.name() + "\n" + a.player(), true);
        field(fields, "World", a.world(), true);
        field(fields, "Score", String.format(Locale.ROOT, "%.3f %s (threshold %.3f)\nraw %.3f, 5-min mean %.3f", a.score(),
                a.mode(), a.threshold(), a.raw(), a.smoothed()), true);
        field(fields, "Model", a.model(), true);
        embed.add("fields", fields);
        JsonObject footer = new JsonObject();
        footer.addProperty("text", "GriefSpy" + (a.test() ? " - test message" : ""));
        embed.add("footer", footer);
        JsonArray embeds = new JsonArray();
        embeds.add(embed);
        o.add("embeds", embeds);
        JsonObject allowed = new JsonObject();
        JsonArray parse = new JsonArray();
        parse.add("roles");
        parse.add("users");
        allowed.add("parse", parse);
        o.add("allowed_mentions", allowed);
        return o;
    }

    static String title(Alert a) {
        String t = switch (a.type()) {
            case WARN -> a.name() + " is suspected of griefing";
            case BAN -> a.dryRun() ? a.name() + " would have been auto-banned (dry-run)" : a.name() + " was auto-banned for griefing";
        };
        return (a.test() ? "[TEST] " : "") + t;
    }

    String description(Alert a) {
        List<DirectEvent> ev = a.events();
        StringBuilder sb = new StringBuilder();
        if (!ev.isEmpty()) {
            int xMin = Integer.MAX_VALUE, xMax = Integer.MIN_VALUE, yMin = Integer.MAX_VALUE, yMax = Integer.MIN_VALUE,
                    zMin = Integer.MAX_VALUE, zMax = Integer.MIN_VALUE;
            long others = 0;
            for (DirectEvent e : ev) {
                xMin = Math.min(xMin, e.x); xMax = Math.max(xMax, e.x);
                yMin = Math.min(yMin, e.y); yMax = Math.max(yMax, e.y);
                zMin = Math.min(zMin, e.z); zMax = Math.max(zMax, e.z);
                if (e.isOtherBreak()) others++;
            }
            sb.append(String.format(Locale.ROOT, "%d actions in the last 10 min around **%d %d %d** (x %d..%d, y %d..%d, z %d..%d); %d broke other players' blocks.%n",
                    ev.size(), (xMin + xMax) / 2, (yMin + yMax) / 2, (zMin + zMax) / 2, xMin, xMax, yMin, yMax, zMin, zMax, others));
            sb.append("Most recent (UTC):\n```\n");
            for (int i = ev.size() - 1, shown = 0; i >= 0 && shown < maxActions; i--, shown++) sb.append(line(ev.get(i))).append('\n');
            sb.append("```\n");
        }
        sb.append("Check with `/co lookup u:").append(a.name()).append(" t:15m` or `/lb lookup player ").append(a.name()).append(" since 15m`.");
        return truncate(sb.toString(), 4000);
    }

    static String line(DirectEvent e) {
        String block = e.block.startsWith("minecraft:") ? e.block.substring(10) : e.block;
        String owner = !e.isBreak ? "" : switch (e.owner) {
            case OTHER -> " (" + e.victim + "'s)";
            case SELF -> " (own)";
            case ENV -> " (env)";
            case NATURAL -> "";
        };
        return String.format(Locale.ROOT, "%s %s %s%s @ %d %d %d", Instant.ofEpochSecond(e.ts).toString().substring(11, 19),
                e.isBreak ? "broke" : "placed", block, owner, e.x, e.y, e.z);
    }

    private static void field(JsonArray fields, String name, String value, boolean inline) {
        JsonObject f = new JsonObject();
        f.addProperty("name", name);
        f.addProperty("value", truncate(value, 1000));
        f.addProperty("inline", inline);
        fields.add(f);
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
