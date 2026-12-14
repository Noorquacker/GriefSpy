package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.PreInstallHistory;
import net.coreprotect.CoreProtect;
import net.coreprotect.CoreProtectAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.logging.Logger;

/**
 * "Who last changed this block" from CoreProtect's database, for blocks GriefSpy itself never saw change. Runs on the
 * GriefSpy worker thread (CoreProtect lookups are blocking database queries and must not run on the main thread).
 */
final class CoreProtectHistory implements PreInstallHistory {
    private final CoreProtectAPI api;
    private final int lookupS;
    private final Logger log;
    private boolean warned;

    private CoreProtectHistory(CoreProtectAPI api, long lookupS, Logger log) {
        this.api = api;
        this.lookupS = (int) Math.min(Integer.MAX_VALUE, lookupS);
        this.log = log;
    }

    /** The CoreProtect hook, or null if CoreProtect is missing, disabled or too old. */
    static CoreProtectHistory hook(long lookupS, Logger log) {
        Plugin p = Bukkit.getPluginManager().getPlugin("CoreProtect");
        if (!(p instanceof CoreProtect cp) || !p.isEnabled()) return null;
        CoreProtectAPI api = cp.getAPI();
        if (api == null || !api.isEnabled() || api.APIVersion() < 10) {
            log.warning("CoreProtect found but its API is disabled or older than v10; not using it");
            return null;
        }
        return new CoreProtectHistory(api, lookupS, log);
    }

    @Override
    public PastChange lookup(String world, int x, int y, int z, long beforeTs) {
        World w = Bukkit.getWorld(world);
        if (w == null) return null;
        List<String[]> rows;
        try {
            // getBlockAt only builds a position reference (no chunk access), so it is safe off the main thread.
            rows = api.blockLookup(w.getBlockAt(x, y, z), lookupS);
        } catch (RuntimeException e) {
            if (!warned) {
                warned = true;
                log.warning("CoreProtect lookup failed (further failures not logged): " + e);
            }
            return null;
        }
        if (rows == null) return null;
        PastChange best = null;
        for (String[] row : rows) {
            CoreProtectAPI.ParseResult r = api.parseResult(row);
            // 0 = break, 1 = place; 2 = interaction (doors, buttons) is not a change. Rolled-back rows were undone.
            if (r.getActionId() > 1 || r.isRolledBack()) continue;
            long ts = r.getTimestamp() / 1000;
            if (ts >= beforeTs || (best != null && ts <= best.ts())) continue;
            String user = r.getPlayer();
            // CoreProtect's non-player users start with '#': #water, #lava, #fire, #tnt, #creeper, #piston, ...
            best = new PastChange(user == null || user.startsWith("#") ? null : user, ts);
        }
        return best;
    }

    @Override
    public String name() {
        return "CoreProtect";
    }
}
