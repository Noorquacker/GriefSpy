package com.nqind.griefspy.store;

import com.nqind.griefspy.core.PlayerTimeline;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * {@link HistoryStore} on SQLite (the driver ships with Paper). One row per block coordinate that has ever been changed
 * while the plugin was running (the last change only), one row per (16³ cube, player) with their build-placement
 * count, and one row per player with the history counters. Reads go through LRU caches, writes are buffered and
 * written in one transaction by {@link #flush()}.
 */
public final class SqliteStore implements HistoryStore {
    private static final class Cube {
        int[] actors = new int[2];
        int[] counts = new int[2];
        int size, total;
        boolean dirty;

        int count(int actor) {
            for (int i = 0; i < size; i++) if (actors[i] == actor) return counts[i];
            return 0;
        }

        void add(int actor, int n) {
            total += n;
            for (int i = 0; i < size; i++)
                if (actors[i] == actor) {
                    counts[i] += n;
                    return;
                }
            if (size == actors.length) {
                actors = Arrays.copyOf(actors, size * 2);
                counts = Arrays.copyOf(counts, size * 2);
            }
            actors[size] = actor;
            counts[size++] = n;
        }
    }

    private record CubeRef(int world, long key, Cube cube) {}

    private static final class WorldCache {
        final Long2LongLinkedOpenHashMap blocks = new Long2LongLinkedOpenHashMap();
        final Long2LongOpenHashMap dirtyBlocks = new Long2LongOpenHashMap();
        final Long2ObjectLinkedOpenHashMap<Cube> cubes = new Long2ObjectLinkedOpenHashMap<>();

        WorldCache() {
            blocks.defaultReturnValue(-1);
            dirtyBlocks.defaultReturnValue(-1);
        }
    }

    private record Actor(UUID uuid, String name) {}

    private final Connection db;
    private final int blockCacheMax, cubeCacheMax;
    private final Map<String, Integer> worldIds = new HashMap<>();
    private final Map<Integer, WorldCache> worlds = new HashMap<>();
    private final Map<Integer, Actor> actors = new HashMap<>();
    private final Map<UUID, Integer> actorByUuid = new HashMap<>();
    private final Map<String, Integer> actorByName = new HashMap<>();
    private final List<CubeRef> dirtyCubes = new ArrayList<>();
    private final Map<Integer, PlayerTimeline> dirtyPlayers = new LinkedHashMap<>();
    private int dirtyBlockCount;
    private final PreparedStatement selBlock, putBlock, selCube, putCube, insPlayer, updName, selPlayer, selDays, putDay,
            updPlayer;

    public SqliteStore(Path file, int blockCacheMax, int cubeCacheMax) {
        this.blockCacheMax = blockCacheMax;
        this.cubeCacheMax = cubeCacheMax;
        try {
            Class.forName("org.sqlite.JDBC");
            db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
            try (Statement s = db.createStatement()) {
                s.execute("PRAGMA journal_mode=WAL");
                s.execute("PRAGMA synchronous=NORMAL");
                s.execute("CREATE TABLE IF NOT EXISTS world(id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS player(id INTEGER PRIMARY KEY, uuid TEXT UNIQUE NOT NULL, name TEXT NOT NULL,"
                        + " first_seen INTEGER NOT NULL DEFAULT -1, n_events INTEGER NOT NULL DEFAULT 0,"
                        + " n_break_other INTEGER NOT NULL DEFAULT 0, last_ts INTEGER, session_start INTEGER)");
                s.execute("CREATE TABLE IF NOT EXISTS player_day(id INTEGER NOT NULL, day INTEGER NOT NULL, PRIMARY KEY(id, day)) WITHOUT ROWID");
                // v = Keys.change(ts, actor) of the last change at block k = Keys.pos(x, y, z) in world w
                s.execute("CREATE TABLE IF NOT EXISTS block_change(w INTEGER NOT NULL, k INTEGER NOT NULL, v INTEGER NOT NULL, PRIMARY KEY(w, k)) WITHOUT ROWID");
                // n = build placements by actor a in 16³ cube k = Keys.pos(x//16, y//16, z//16)
                s.execute("CREATE TABLE IF NOT EXISTS cube_place(w INTEGER NOT NULL, k INTEGER NOT NULL, a INTEGER NOT NULL, n INTEGER NOT NULL, PRIMARY KEY(w, k, a)) WITHOUT ROWID");
                try (ResultSet r = s.executeQuery("SELECT id, name FROM world")) {
                    while (r.next()) worldIds.put(r.getString(2), r.getInt(1));
                }
                try (ResultSet r = s.executeQuery("SELECT id, uuid, name FROM player")) {
                    while (r.next()) remember(r.getInt(1), UUID.fromString(r.getString(2)), r.getString(3));
                }
            }
            selBlock = db.prepareStatement("SELECT v FROM block_change WHERE w = ? AND k = ?");
            putBlock = db.prepareStatement("INSERT OR REPLACE INTO block_change(w, k, v) VALUES (?, ?, ?)");
            selCube = db.prepareStatement("SELECT a, n FROM cube_place WHERE w = ? AND k = ?");
            putCube = db.prepareStatement("INSERT OR REPLACE INTO cube_place(w, k, a, n) VALUES (?, ?, ?, ?)");
            insPlayer = db.prepareStatement("INSERT INTO player(uuid, name) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS);
            updName = db.prepareStatement("UPDATE player SET name = ? WHERE id = ?");
            selPlayer = db.prepareStatement("SELECT first_seen, n_events, n_break_other, last_ts, session_start FROM player WHERE id = ?");
            selDays = db.prepareStatement("SELECT day FROM player_day WHERE id = ?");
            putDay = db.prepareStatement("INSERT OR IGNORE INTO player_day(id, day) VALUES (?, ?)");
            updPlayer = db.prepareStatement("UPDATE player SET name = ?, first_seen = ?, n_events = ?, n_break_other = ?,"
                    + " last_ts = ?, session_start = ? WHERE id = ?");
        } catch (SQLException | ClassNotFoundException e) {
            throw new IllegalStateException("cannot open " + file + ": " + e.getMessage(), e);
        }
    }

    private void remember(int id, UUID uuid, String name) {
        Actor old = actors.put(id, new Actor(uuid, name));
        if (old != null) actorByName.remove(old.name.toLowerCase(Locale.ROOT), id);
        actorByUuid.put(uuid, id);
        actorByName.put(name.toLowerCase(Locale.ROOT), id);
    }

    @Override
    public int worldId(String world) {
        Integer id = worldIds.get(world);
        if (id != null) return id;
        try (PreparedStatement p = db.prepareStatement("INSERT INTO world(name) VALUES (?)", Statement.RETURN_GENERATED_KEYS)) {
            p.setString(1, world);
            p.executeUpdate();
            try (ResultSet r = p.getGeneratedKeys()) {
                r.next();
                id = r.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        worldIds.put(world, id);
        return id;
    }

    private WorldCache cache(int world) {
        return worlds.computeIfAbsent(world, w -> new WorldCache());
    }

    @Override
    public long lastChange(int world, long pos) {
        WorldCache wc = cache(world);
        long v = wc.dirtyBlocks.get(pos);
        if (v >= 0) return v;
        v = wc.blocks.getAndMoveToLast(pos);
        if (v >= 0) return v;
        try {
            selBlock.setInt(1, world);
            selBlock.setLong(2, pos);
            try (ResultSet r = selBlock.executeQuery()) {
                if (!r.next()) return -1;
                v = r.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        cacheBlock(wc, pos, v);
        return v;
    }

    private void cacheBlock(WorldCache wc, long pos, long v) {
        wc.blocks.putAndMoveToLast(pos, v);
        while (wc.blocks.size() > blockCacheMax) wc.blocks.removeFirstLong();
    }

    @Override
    public void setLastChange(int world, long pos, long ts, int actor) {
        WorldCache wc = cache(world);
        wc.blocks.remove(pos);
        if (wc.dirtyBlocks.put(pos, Keys.change(ts, actor)) < 0) dirtyBlockCount++;
        // Bound memory during floods (e.g. huge water flows) between periodic flushes.
        if (dirtyBlockCount >= blockCacheMax) flush();
    }

    private Cube cube(int world, long key) {
        WorldCache wc = cache(world);
        Cube c = wc.cubes.getAndMoveToLast(key);
        if (c != null) return c;
        c = new Cube();
        try {
            selCube.setInt(1, world);
            selCube.setLong(2, key);
            try (ResultSet r = selCube.executeQuery()) {
                while (r.next()) c.add(r.getInt(1), r.getInt(2));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        wc.cubes.putAndMoveToLast(key, c);
        while (wc.cubes.size() > cubeCacheMax) {
            // never drop unsaved counts: a reload from disk would then miss them
            if (wc.cubes.get(wc.cubes.firstLongKey()).dirty) flush();
            wc.cubes.removeFirst();
        }
        return c;
    }

    @Override
    public int othersInCube(int world, long cube, int actor) {
        Cube c = cube(world, cube);
        return c.total - c.count(actor);
    }

    @Override
    public void addPlacement(int world, long cube, int actor) {
        Cube c = cube(world, cube);
        c.add(actor, 1);
        if (!c.dirty) {
            c.dirty = true;
            dirtyCubes.add(new CubeRef(world, cube, c));
        }
    }

    @Override
    public int actorId(UUID uuid, String name) {
        Integer id = actorByUuid.get(uuid);
        try {
            if (id == null) {
                insPlayer.setString(1, uuid.toString());
                insPlayer.setString(2, name);
                insPlayer.executeUpdate();
                try (ResultSet r = insPlayer.getGeneratedKeys()) {
                    r.next();
                    id = r.getInt(1);
                }
                remember(id, uuid, name);
            } else if (!actors.get(id).name.equals(name)) {
                updName.setString(1, name);
                updName.setInt(2, id);
                updName.executeUpdate();
                remember(id, uuid, name);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return id;
    }

    @Override
    public String actorName(int actor) {
        Actor a = actors.get(actor);
        return a == null ? null : a.name;
    }

    @Override
    public UUID actorUuid(int actor) {
        Actor a = actors.get(actor);
        return a == null ? null : a.uuid;
    }

    @Override
    public int actorByName(String name) {
        return actorByName.getOrDefault(name.toLowerCase(Locale.ROOT), -1);
    }

    @Override
    public void loadPlayer(PlayerTimeline t) {
        try {
            selPlayer.setInt(1, t.actorId);
            try (ResultSet r = selPlayer.executeQuery()) {
                if (r.next()) {
                    t.firstSeen = r.getLong(1);
                    t.totalEvents = r.getLong(2);
                    t.totalBreakOther = r.getLong(3);
                    long last = r.getLong(4);
                    if (!r.wasNull()) {
                        t.lastTs = last;
                        t.sessionStart = r.getLong(5);
                    }
                }
            }
            selDays.setInt(1, t.actorId);
            try (ResultSet r = selDays.executeQuery()) {
                while (r.next()) t.days.add(r.getLong(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void savePlayer(PlayerTimeline t) {
        dirtyPlayers.put(t.actorId, t);
    }

    @Override
    public void flush() {
        try {
            db.setAutoCommit(false);
            for (var en : worlds.entrySet()) {
                WorldCache wc = en.getValue();
                if (wc.dirtyBlocks.isEmpty()) continue;
                for (Long2LongMap.Entry b : wc.dirtyBlocks.long2LongEntrySet()) {
                    putBlock.setInt(1, en.getKey());
                    putBlock.setLong(2, b.getLongKey());
                    putBlock.setLong(3, b.getLongValue());
                    putBlock.addBatch();
                }
                putBlock.executeBatch();
                for (Long2LongMap.Entry b : wc.dirtyBlocks.long2LongEntrySet()) cacheBlock(wc, b.getLongKey(), b.getLongValue());
                wc.dirtyBlocks.clear();
            }
            dirtyBlockCount = 0;
            for (CubeRef r : dirtyCubes) {
                Cube c = r.cube();
                for (int i = 0; i < c.size; i++) {
                    putCube.setInt(1, r.world());
                    putCube.setLong(2, r.key());
                    putCube.setInt(3, c.actors[i]);
                    putCube.setInt(4, c.counts[i]);
                    putCube.addBatch();
                }
                c.dirty = false;
            }
            if (!dirtyCubes.isEmpty()) putCube.executeBatch();
            dirtyCubes.clear();
            for (PlayerTimeline t : dirtyPlayers.values()) {
                updPlayer.setString(1, t.name);
                updPlayer.setLong(2, t.firstSeen);
                updPlayer.setLong(3, t.totalEvents);
                updPlayer.setLong(4, t.totalBreakOther);
                if (t.lastTs == Long.MIN_VALUE) {
                    updPlayer.setNull(5, java.sql.Types.INTEGER);
                    updPlayer.setNull(6, java.sql.Types.INTEGER);
                } else {
                    updPlayer.setLong(5, t.lastTs);
                    updPlayer.setLong(6, t.sessionStart);
                }
                updPlayer.setInt(7, t.actorId);
                updPlayer.addBatch();
                for (long d : t.newDays) {
                    putDay.setInt(1, t.actorId);
                    putDay.setLong(2, d);
                    putDay.addBatch();
                }
                t.newDays.clear();
                t.dirty = false;
            }
            if (!dirtyPlayers.isEmpty()) {
                updPlayer.executeBatch();
                putDay.executeBatch();
            }
            dirtyPlayers.clear();
            db.commit();
        } catch (SQLException e) {
            try {
                db.rollback();
            } catch (SQLException ignored) {
                // the original error is the interesting one
            }
            throw new IllegalStateException("flush failed: " + e.getMessage(), e);
        } finally {
            try {
                db.setAutoCommit(true);
            } catch (SQLException ignored) {
                // connection is broken; the next call will report it
            }
        }
    }

    @Override
    public String stats() {
        long blocks = 0, dirty = 0, cubes = 0;
        for (WorldCache wc : worlds.values()) {
            blocks += wc.blocks.size();
            dirty += wc.dirtyBlocks.size();
            cubes += wc.cubes.size();
        }
        return "players=" + actors.size() + " worlds=" + worldIds.size() + " cachedBlocks=" + blocks + " pendingBlockWrites="
                + dirty + " cachedCubes=" + cubes;
    }

    @Override
    public void close() {
        try {
            flush();
        } finally {
            try {
                db.close();
            } catch (SQLException ignored) {
                // closing anyway
            }
        }
    }
}
