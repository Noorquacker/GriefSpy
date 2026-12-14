package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.Engine;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.StructureGrowEvent;

import java.util.List;
import java.util.function.Supplier;

/**
 * Captures block changes on the main thread and queues them for the engine. Handlers only read event data and
 * allocate one small record; all lookups, annotation and scoring happen on the worker thread.
 * Everything listens at MONITOR priority and ignores cancelled events, so only changes that really happen count.
 */
final class CaptureListener implements Listener {
    static final String BYPASS_PERMISSION = "griefspy.bypass";

    private final Engine engine;
    private final Supplier<GriefSpyConfig> config;

    CaptureListener(Engine engine, Supplier<GriefSpyConfig> config) {
        this.engine = engine;
        this.config = config;
    }

    private boolean active(World w) {
        return config.get().settings().worldActive(w.getName());
    }

    private static long now() {
        return System.currentTimeMillis() / 1000;
    }

    private static String key(Material m) {
        return m.getKey().toString();
    }

    private void action(Player p, Block b, boolean isBreak, String block) {
        engine.submit(new Engine.Action(now(), b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), isBreak, block,
                p.getUniqueId(), p.getName(), p.hasPermission(BYPASS_PERMISSION)));
    }

    private void env(Block b) {
        engine.submit(new Engine.Env(now(), b.getWorld().getName(), b.getX(), b.getY(), b.getZ()));
    }

    private void env(World w, Location l) {
        engine.submit(new Engine.Env(now(), w.getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ()));
    }

    // ------------------------------------------------------------------ direct player actions

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!active(b.getWorld())) return;
        Material type = b.getType();
        // Fire from flint and steel / fire charges is captured by onIgnite (with the player), never twice.
        if (type == Material.FIRE || type == Material.SOUL_FIRE) return;
        Player p = e.getPlayer();
        action(p, b, false, key(type));
        if (e instanceof BlockMultiPlaceEvent multi) {
            long ts = now();
            for (BlockState s : multi.getReplacedBlockStates())
                if (s.getX() != b.getX() || s.getY() != b.getY() || s.getZ() != b.getZ())
                    engine.submit(new Engine.Indirect(ts, s.getWorld().getName(), s.getX(), s.getY(), s.getZ(), p.getUniqueId(), p.getName()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld())) return;
        action(e.getPlayer(), b, true, key(b.getType()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld())) return;
        String fluid = switch (e.getBucket()) {
            case LAVA_BUCKET -> "minecraft:lava";
            case POWDER_SNOW_BUCKET -> "minecraft:powder_snow";
            case WATER_BUCKET, PUFFERFISH_BUCKET, SALMON_BUCKET, COD_BUCKET, TROPICAL_FISH_BUCKET, AXOLOTL_BUCKET,
                 TADPOLE_BUCKET -> "minecraft:water";
            default -> null;
        };
        if (fluid != null) action(e.getPlayer(), b, false, fluid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld()) || e.getItemStack() == null) return;
        String fluid = switch (e.getItemStack().getType()) {
            case LAVA_BUCKET -> "minecraft:lava";
            case POWDER_SNOW_BUCKET -> "minecraft:powder_snow";
            case WATER_BUCKET -> "minecraft:water";
            default -> null;
        };
        if (fluid != null) action(e.getPlayer(), b, true, fluid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld())) return;
        Player p = e.getPlayer();
        boolean byPlayer = p != null && (e.getCause() == BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL
                || e.getCause() == BlockIgniteEvent.IgniteCause.FIREBALL);
        if (!byPlayer) {
            env(b);
            return;
        }
        // Lighting a campfire/candle (block stays) is not a placement; fire goes into air or a replaceable block.
        if (!b.getType().isAir() && !b.isReplaceable()) return;
        Material below = b.getRelative(BlockFace.DOWN).getType();
        boolean soul = below == Material.SOUL_SAND || below == Material.SOUL_SOIL;
        action(p, b, false, soul ? "minecraft:soul_fire" : "minecraft:fire");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        engine.submit(new Engine.Seen(p.getUniqueId(), p.getName(), p.getFirstPlayed() / 1000));
    }

    // ------------------------------------------------------------------ non-player changes ("env")

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        Block to = e.getToBlock();
        if (active(to.getWorld())) env(to);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (active(e.getBlock().getWorld())) env(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld())) return;
        // Grass/mycelium/nylium creeping over dirt is not logged by LogBlock/CoreProtect either; the model never saw it.
        switch (e.getNewState().getType()) {
            case GRASS_BLOCK, MYCELIUM, CRIMSON_NYLIUM, WARPED_NYLIUM -> {}
            default -> env(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) {
        if (active(e.getBlock().getWorld())) env(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        Block b = e.getBlock();
        if (!active(b.getWorld())) return;
        // Only what lava + water make (the fluid collapse "products"); snow, ice, concrete are left alone.
        switch (e.getNewState().getType()) {
            case COBBLESTONE, STONE, OBSIDIAN, BASALT -> env(b);
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        if (!active(e.getEntity().getWorld())) return;
        for (Block b : e.blockList()) env(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        if (!active(e.getBlock().getWorld())) return;
        for (Block b : e.blockList()) env(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (active(e.getBlock().getWorld())) piston(e.getBlock(), e.getBlocks(), e.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (active(e.getBlock().getWorld())) piston(e.getBlock(), e.getBlocks(), e.getDirection());
    }

    private void piston(Block piston, List<Block> moved, BlockFace direction) {
        env(piston.getRelative(direction));
        for (Block b : moved) {
            env(b);
            env(b.getRelative(direction));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        // Endermen, falling sand/gravel, ravagers, silverfish, withers, ... Players do not cause this event's block changes directly.
        if (!(e.getEntity() instanceof Player) && active(e.getBlock().getWorld())) env(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent e) {
        World w = e.getWorld();
        if (!active(w)) return;
        Player p = e.getPlayer();
        long ts = now();
        for (BlockState s : e.getBlocks()) {
            // Bone-mealed trees belong to the player (as in CoreProtect), natural growth is env.
            if (p != null) engine.submit(new Engine.Indirect(ts, w.getName(), s.getX(), s.getY(), s.getZ(), p.getUniqueId(), p.getName()));
            else env(w, s.getLocation());
        }
    }
}
