package com.nqind.griefspy.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.nqind.griefspy.core.Alert;
import com.nqind.griefspy.core.DirectEvent;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The webhook against a local HTTP listener. */
class DiscordWebhookTest {
    private static Alert alert(Alert.Type type, boolean dryRun) {
        List<DirectEvent> ev = List.of(
                new DirectEvent(1_800_000_000L, "freebuild", 120, 64, -45, true, "minecraft:white_wool", "colored", true,
                        DirectEvent.Owner.OTHER, 86400, "Builder", 7),
                new DirectEvent(1_800_000_030L, "freebuild", 121, 66, -44, false, "minecraft:lava", "fluid", false,
                        DirectEvent.Owner.NATURAL, -1, null, 7));
        return new Alert(type, UUID.randomUUID(), "Griefer", "freebuild", 1_800_000_060L, "xgb", "smoothed", 0.61, 0.7, 0.61,
                type == Alert.Type.BAN ? 0.50 : 0.15, ev, dryRun, false);
    }

    @Test
    void postsDiscordPayloadWithPlayerWorldCoordinatesScoreAndModel() throws Exception {
        BlockingQueue<String> bodies = new ArrayBlockingQueue<>(4);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            bodies.add(ex.getRequestMethod() + " " + ex.getRequestHeaders().getFirst("Content-Type") + "\n"
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.start();
        try {
            DiscordWebhook hook = new DiscordWebhook("http://127.0.0.1:" + server.getAddress().getPort() + "/hook", "GriefSpy",
                    "<@&42>", 10, Logger.getLogger("test"));
            assertEquals(204, hook.send(alert(Alert.Type.WARN, false)).get(10, TimeUnit.SECONDS));
            String req = bodies.poll(5, TimeUnit.SECONDS);
            assertNotNull(req);
            String[] parts = req.split("\n", 2);
            assertEquals("POST application/json", parts[0]);
            JsonObject body = JsonParser.parseString(parts[1]).getAsJsonObject();
            assertEquals("GriefSpy", body.get("username").getAsString());
            assertEquals("<@&42>", body.get("content").getAsString());
            JsonObject embed = body.getAsJsonArray("embeds").get(0).getAsJsonObject();
            assertEquals("Griefer is suspected of griefing", embed.get("title").getAsString());
            String text = embed.toString();
            assertTrue(text.contains("120 64 -45") && text.contains("121 66 -44"), text);
            assertTrue(text.contains("Builder's"), "victim shown: " + text);
            assertTrue(text.contains("freebuild") && text.contains("xgb") && text.contains("0.610"), text);

            hook.send(alert(Alert.Type.BAN, true)).get(10, TimeUnit.SECONDS);
            String ban = bodies.poll(5, TimeUnit.SECONDS);
            assertTrue(ban.contains("would have been auto-banned (dry-run)"), ban);
            hook.send(alert(Alert.Type.BAN, false)).get(10, TimeUnit.SECONDS);
            assertTrue(bodies.poll(5, TimeUnit.SECONDS).contains("was auto-banned for griefing"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void failuresAreReportedNotThrown() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/", ex -> {
            ex.sendResponseHeaders(429, -1);
            ex.close();
        });
        server.start();
        try {
            DiscordWebhook rateLimited = new DiscordWebhook("http://127.0.0.1:" + port + "/", "G", "", 10, Logger.getLogger("test"));
            assertEquals(429, rateLimited.send(alert(Alert.Type.WARN, false)).get(10, TimeUnit.SECONDS));
        } finally {
            server.stop(0);
        }
        DiscordWebhook down = new DiscordWebhook("http://127.0.0.1:" + port + "/", "G", "", 10, Logger.getLogger("test"));
        assertEquals(-1, down.send(alert(Alert.Type.WARN, false)).get(20, TimeUnit.SECONDS));
        DiscordWebhook none = new DiscordWebhook("", "G", "", 10, Logger.getLogger("test"));
        assertEquals(-1, none.send(alert(Alert.Type.WARN, false)).get(1, TimeUnit.SECONDS));
    }
}
