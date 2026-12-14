package com.nqind.griefspy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nqind.griefspy.core.DirectEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** Readers for src/test/resources/golden. */
public final class Golden {
    private Golden() {}

    public static final List<String> PLAYERS = List.of("player_08", "player_14", "player_09", "player_02", "player_16");

    public static BufferedReader open(String file) {
        InputStream in = Golden.class.getResourceAsStream("/golden/" + file);
        if (in == null) throw new IllegalStateException("missing golden/" + file);
        try {
            return new BufferedReader(new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static List<JsonObject> windows() {
        List<JsonObject> out = new ArrayList<>();
        try (BufferedReader r = open("windows.jsonl.gz")) {
            for (String line; (line = r.readLine()) != null; ) if (!line.isBlank()) out.add(JsonParser.parseString(line).getAsJsonObject());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    public static JsonObject events(String player) {
        try (BufferedReader r = open("events_" + player + ".json.gz")) {
            return JsonParser.parseReader(r).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static double[] doubles(JsonElement a) {
        var arr = a.getAsJsonArray();
        double[] out = new double[arr.size()];
        for (int i = 0; i < out.length; i++) out[i] = arr.get(i).getAsDouble();
        return out;
    }

    /** An annotated golden event as the plugin's DirectEvent. */
    public static DirectEvent event(JsonObject e) {
        long victim = e.get("victim").getAsLong();
        DirectEvent d = new DirectEvent(e.get("ts").getAsLong(), e.get("world").getAsString(), e.get("x").getAsInt(),
                e.get("y").getAsInt(), e.get("z").getAsInt(), e.get("action").getAsString().equals("break"),
                e.get("block").getAsString(), e.get("category").getAsString(), e.get("flammable").getAsBoolean(),
                DirectEvent.Owner.valueOf(e.get("owner").getAsString().toUpperCase(Locale.ROOT)), e.get("owner_age_s").getAsLong(),
                victim < 0 ? null : Long.toString(victim), e.get("others_here").getAsInt());
        d.rebuiltAt = e.get("rebuilt_at").getAsLong();
        return d;
    }
}
