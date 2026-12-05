package com.jerinex.animeabilities;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Malevolent Shrine implementation for Paper 1.21.11.
 * The domain temporarily clears a spherical interior, creates a black-concrete
 * shell, and places a barrier floor five blocks below the caster's feet.
 * All changed blocks are snapshotted and restored when the domain ends.
 */
public final class MalevolentShrineDomain implements Listener {

    private static final int RADIUS = 35;
    private static final double RADIUS_SQUARED = RADIUS * RADIUS;
    private static final int FLOOR_OFFSET = 5;

    private static final int INITIAL_SLOW_TICKS = 80;
    private static final int FREEZE_END_TICK = 120;
    private static final int BUILD_START_TICK = 120;
    private static final int BUILD_END_TICK = 280;
    private static final int DOMAIN_DURATION_TICKS = 20 * 60;

    // Spread the large block operation across ticks to avoid one enormous lag spike.
    private static final int BLOCKS_PER_TICK = 1200;
    private static final int RESTORE_BLOCKS_PER_TICK = 2200;

    private static final int SLASHES_PER_WAVE = 12;
    private static final int MIN_SLASH_INTERVAL_TICKS = 2;
    private static final int MAX_SLASH_INTERVAL_TICKS = 6;
    private static final int SLASH_COOLDOWN_TICKS = 4;
    private static final double SLASH_DAMAGE = 3.0;
    private static final double SLASH_WIDTH = 2.0;

    private final AnimeAbilitiesPlugin plugin;
    private final Random random = new Random();
    private Domain activeDomain;
    private boolean restoring;

    public MalevolentShrineDomain(AnimeAbilitiesPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean activate(Player caster) {
        if (activeDomain != null || restoring) {
            caster.sendMessage("§cA Malevolent Shrine is already active or restoring.");
            return false;
        }
        if (!caster.isOnline() || caster.isDead()) return false;

        Location casterLocation = caster.getLocation();
        World world = caster.getWorld();
        Location origin = new Location(
                world,
                casterLocation.getBlockX() + 0.5,
                casterLocation.getBlockY(),
                casterLocation.getBlockZ() + 0.5
        );

        Domain domain = new Domain(caster.getUniqueId(), world, origin);
        createBlockPlan(domain);
        activeDomain = domain;

        caster.sendMessage("§4§lDOMAIN EXPANSION: MALEVOLENT SHRINE");
        world.playSound(origin, org.bukkit.Sound.ENTITY_WITHER_SPAWN, 2.0f, 0.55f);
        world.playSound(origin, org.bukkit.Sound.ENTITY_ENDER_DRAGON_GROWL, 1.5f, 0.65f);

        Sound customSound = Sound.sound(
                Key.key("animeabilities", "shrine"),
                Sound.Source.PLAYER,
                2.0f,
                1.0f
        );
        for (Player viewer : world.getPlayers()) {
            if (inside(domain, viewer.getLocation())) {
                viewer.playSound(customSound, origin.getX(), origin.getY(), origin.getZ());
            }
        }

        domain.task = new BukkitRunnable() {
            @Override
            public void run() {
                if (activeDomain != domain || domain.finishing) {
                    cancel();
                    return;
                }

                Player casterPlayer = Bukkit.getPlayer(domain.casterId);
                if (casterPlayer == null || !casterPlayer.isOnline() || casterPlayer.isDead()
                        || !casterPlayer.getWorld().equals(domain.world)) {
                    finish(domain);
                    cancel();
                    return;
                }

                int tick = domain.elapsedTicks;

                if (tick < INITIAL_SLOW_TICKS) {
                    applySlow(domain, 1, 0.12f);
                } else if (!domain.completed) {
                    // Freeze everyone except the caster for the ENTIRE sphere-building phase.
                    // This begins before construction and continues until every domain block is placed.
                    freezePlayers(domain);
                }

                if (tick >= BUILD_START_TICK && domain.nextBlock < domain.blockPlan.size()) {
                    processBlockPlan(domain, BLOCKS_PER_TICK);
                }
                if (tick >= BUILD_START_TICK && tick <= BUILD_END_TICK) {
                    drawSphere(domain, tick);
                }

                // Do not start the one-minute combat phase until every block is in place.
                if (tick >= BUILD_END_TICK && domain.nextBlock >= domain.blockPlan.size()) {
                    if (!domain.completed) {
                        domain.completed = true;
                        casterPlayer.sendMessage("§4§lMALEVOLENT SHRINE COMPLETE!");
                        domain.world.playSound(domain.origin,
                                org.bukkit.Sound.ENTITY_ENDER_DRAGON_GROWL, 2.0f, 0.7f);
                        domain.world.spawnParticle(Particle.EXPLOSION,
                                domain.origin.clone().add(0, 2, 0), 12, 5, 3, 5, 0.04);
                    }
                    applyCompletedDomainEffects(domain);

                    // A full-domain slash wave fires at a randomized 2-6 tick interval.
                    if (domain.elapsedTicks >= domain.nextSlashTick) {
                        performSlashes(domain);
                        int interval = MIN_SLASH_INTERVAL_TICKS
                                + random.nextInt(MAX_SLASH_INTERVAL_TICKS - MIN_SLASH_INTERVAL_TICKS + 1);
                        domain.nextSlashTick = domain.elapsedTicks + interval;
                    }

                    if (domain.completedTicks++ >= DOMAIN_DURATION_TICKS) {
                        finish(domain);
                        cancel();
                        return;
                    }
                }

                domain.elapsedTicks++;
            }
        };
        domain.task.runTaskTimer(plugin, 1L, 1L);
        return true;
    }

    /** Creates an air-clearing plan for the sphere, a black-concrete shell, and the barrier floor. */
    private void createBlockPlan(Domain domain) {
        int centerX = domain.origin.getBlockX();
        int centerY = domain.origin.getBlockY() + 30;
        int centerZ = domain.origin.getBlockZ();
        int floorY = domain.origin.getBlockY() - FLOOR_OFFSET;

        // Include every block position inside the 35-block sphere. Interior becomes air;
        // the outer 1.5-block band becomes black concrete. The bottom opening is the barrier floor.
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int y = -RADIUS; y <= RADIUS; y++) {
                int worldY = centerY + y;
                if (worldY < domain.world.getMinHeight() || worldY >= domain.world.getMaxHeight()) continue;
                for (int z = -RADIUS; z <= RADIUS; z++) {
                    double distanceSquared = (double) x * x + (double) y * y + (double) z * z;
                    if (distanceSquared > RADIUS_SQUARED) continue;

                    int worldX = centerX + x;
                    int worldZ = centerZ + z;
                    Material target;

                    // Leave the bottom-most plane open for the barrier floor.
                    if (worldY == floorY && distanceSquared >= (RADIUS - 1.5) * (RADIUS - 1.5)) {
                        continue;
                    }

                    if (distanceSquared >= (RADIUS - 1.5) * (RADIUS - 1.5)) {
                        target = Material.BLACK_CONCRETE;
                    } else {
                        target = Material.AIR;
                    }
                    domain.blockPlan.add(new BlockChange(worldX, worldY, worldZ, target));
                }
            }
        }

        // Barrier floor is a full circular disk five blocks below the caster's feet.
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                if (x * x + z * z <= RADIUS_SQUARED) {
                    int y = floorY;
                    if (y >= domain.world.getMinHeight() && y < domain.world.getMaxHeight()) {
                        domain.blockPlan.add(new BlockChange(centerX + x, y, centerZ + z, Material.BARRIER));
                    }
                }
            }
        }
    }

    private void processBlockPlan(Domain domain, int limit) {
        int processed = 0;
        while (processed < limit && domain.nextBlock < domain.blockPlan.size()) {
            BlockChange change = domain.blockPlan.get(domain.nextBlock++);
            Block block = domain.world.getBlockAt(change.x, change.y, change.z);
            if (block.getType() != change.material) {
                domain.originalBlocks.putIfAbsent(block, block.getState());
                block.setType(change.material, false);
            }
            processed++;
        }
    }

    private void drawSphere(Domain domain, int tick) {
        double progress = Math.min(1.0, (tick - BUILD_START_TICK)
                / (double) (BUILD_END_TICK - BUILD_START_TICK));
        double radius = RADIUS * progress;
        Location center = domain.origin.clone().add(0, 30, 0);

        // Sparse particle outline while the actual black-concrete shell is being built.
        for (int i = 0; i < 72; i++) {
            double yy = 1.0 - 2.0 * ((i + 0.5) / 72.0);
            double ring = Math.sqrt(Math.max(0.0, 1.0 - yy * yy));
            double angle = i * Math.PI * (3.0 - Math.sqrt(5.0));
            Location point = center.clone().add(
                    Math.cos(angle) * ring * radius,
                    yy * radius,
                    Math.sin(angle) * ring * radius
            );
            domain.world.spawnParticle(Particle.DUST, point, 1, 0, 0, 0, 0,
                    new Particle.DustOptions(org.bukkit.Color.fromRGB(20, 20, 20), 1.8f));
        }
    }

    private void applySlow(Domain domain, int amplifier, float walkSpeed) {
        for (Player player : domain.world.getPlayers()) {
            if (!inside(domain, player.getLocation()) || isCaster(domain, player)) continue;
            savePlayer(domain, player);
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30,
                    amplifier, false, false, false), true);
            player.setWalkSpeed(walkSpeed);
        }
    }

    private void freezePlayers(Domain domain) {
        for (Player player : domain.world.getPlayers()) {
            if (!inside(domain, player.getLocation()) || isCaster(domain, player)) continue;
            savePlayer(domain, player);
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30,
                    10, false, false, false), true);
            player.setWalkSpeed(0.0f);
            player.setFlySpeed(0.0f);
            player.setVelocity(new Vector(0, 0, 0));
            player.setFallDistance(0.0f);
        }
    }

    private void applyCompletedDomainEffects(Domain domain) {
        for (Player player : domain.world.getPlayers()) {
            if (!inside(domain, player.getLocation()) || isCaster(domain, player)) continue;
            savePlayer(domain, player);
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30,
                    8, false, false, false), true);
            player.setWalkSpeed(0.025f);

            // A solid block at the eye or head is treated as suffocation. Move the player
            // to a clear point close to the caster, still well inside the 35-block radius.
            if (isSuffocating(player)) {
                Location safe = domain.world.getHighestBlockAt(
                        domain.origin.getBlockX() + 2,
                        domain.origin.getBlockZ() + 2
                ).getLocation().add(0.5, 1.0, 0.5);
                safe.setY(domain.origin.getY());
                if (safe.distanceSquared(domain.origin) > 20 * 20) {
                    safe = domain.origin.clone().add(2, 0, 2);
                }
                player.teleport(safe);
                player.setFallDistance(0);
            }

            Vector velocity = player.getVelocity();
            if (velocity.getY() > 0) {
                velocity.setY(0);
                player.setVelocity(velocity);
            }
        }
    }

    private boolean isSuffocating(Player player) {
        Location eye = player.getEyeLocation();
        Location head = player.getLocation().clone().add(0, 1.0, 0);
        return !eye.getBlock().isPassable() || !head.getBlock().isPassable();
    }

    private void savePlayer(Domain domain, Player player) {
        domain.playerStates.computeIfAbsent(player.getUniqueId(), id -> new PlayerState(player));
    }

    private void performSlashes(Domain domain) {
        Player caster = Bukkit.getPlayer(domain.casterId);

        for (int i = 0; i < SLASHES_PER_WAVE; i++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double offset = (random.nextDouble() * 2.0 - 1.0) * (RADIUS - 2.0);
            double halfLength = Math.sqrt(Math.max(0.0, RADIUS_SQUARED - offset * offset));
            double y = domain.origin.getY() + random.nextDouble() * 25.0;

            Vector direction = new Vector(Math.cos(angle), 0, Math.sin(angle));
            Vector perpendicular = new Vector(-direction.getZ(), 0, direction.getX());
            Location center = domain.origin.clone().add(perpendicular.multiply(offset));
            Location start = center.clone().subtract(direction.clone().multiply(halfLength));
            Location end = center.clone().add(direction.clone().multiply(halfLength));
            start.setY(y);
            end.setY(y);

            Vector segment = end.toVector().subtract(start.toVector());
            double length = segment.length();
            Vector unit = segment.clone().normalize();

            // Draw a full-length sweep, sampled sparsely enough to keep particle load reasonable.
            for (double distance = 0; distance <= length; distance += 5.0) {
                Location point = start.clone().add(unit.clone().multiply(distance));
                domain.world.spawnParticle(Particle.SWEEP_ATTACK, point, 1, 0.15, 0.15, 0.15, 0);
                domain.world.spawnParticle(Particle.CRIT, point, 2, 0.2, 0.2, 0.2, 0.02);
            }

            for (Player target : domain.world.getPlayers()) {
                if (isCaster(domain, target) || !inside(domain, target.getLocation())) continue;
                Vector targetPoint = target.getLocation().toVector().add(new Vector(0, 0.9, 0));
                if (distanceToSegmentSquared(targetPoint, start.toVector(), end.toVector())
                        > SLASH_WIDTH * SLASH_WIDTH) continue;

                int allowedAt = domain.slashCooldowns.getOrDefault(target.getUniqueId(), 0);
                if (domain.elapsedTicks < allowedAt) continue;
                domain.slashCooldowns.put(target.getUniqueId(),
                        domain.elapsedTicks + SLASH_COOLDOWN_TICKS);
                target.setNoDamageTicks(0);
                if (caster != null && caster.isOnline()) target.damage(SLASH_DAMAGE, caster);
                else target.damage(SLASH_DAMAGE);
                domain.world.spawnParticle(Particle.DAMAGE_INDICATOR,
                        target.getLocation().add(0, 1, 0), 6, 0.25, 0.3, 0.25, 0.03);
            }
        }

        if (domain.completedTicks % 10 == 0) {
            domain.world.playSound(domain.origin,
                    org.bukkit.Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.5f,
                    0.65f + random.nextFloat() * 0.45f);
        }
    }

    private double distanceToSegmentSquared(Vector point, Vector start, Vector end) {
        Vector segment = end.clone().subtract(start);
        double lengthSquared = segment.lengthSquared();
        if (lengthSquared == 0) return point.distanceSquared(start);
        double t = point.clone().subtract(start).dot(segment) / lengthSquared;
        t = Math.max(0.0, Math.min(1.0, t));
        Vector projection = start.clone().add(segment.multiply(t));
        return point.distanceSquared(projection);
    }

    private boolean inside(Domain domain, Location location) {
        if (location.getWorld() == null || !location.getWorld().equals(domain.world)) return false;
        double dx = location.getX() - domain.origin.getX();
        double dz = location.getZ() - domain.origin.getZ();
        return dx * dx + dz * dz <= RADIUS_SQUARED
                && location.getY() >= domain.origin.getY() - 7
                && location.getY() <= domain.origin.getY() + 67;
    }

    private boolean isCaster(Domain domain, Player player) {
        return player.getUniqueId().equals(domain.casterId);
    }

    private void finish(Domain domain) {
        if (domain.finishing) return;
        domain.finishing = true;
        if (domain.task != null) domain.task.cancel();

        // Restore player movement and the slowness effect that existed before the domain.
        for (Map.Entry<UUID, PlayerState> entry : domain.playerStates.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) entry.getValue().restore(player);
        }

        // Restore blocks gradually instead of causing a single massive rollback spike.
        restoring = true;
        List<BlockState> states = new ArrayList<>(domain.originalBlocks.values());
        new BukkitRunnable() {
            private int index;
            @Override
            public void run() {
                int count = 0;
                while (count < RESTORE_BLOCKS_PER_TICK && index < states.size()) {
                    states.get(index++).update(true, false);
                    count++;
                }
                if (index >= states.size()) {
                    cancel();
                    if (activeDomain == domain) activeDomain = null;
                    restoring = false;
                    Player caster = Bukkit.getPlayer(domain.casterId);
                    if (caster != null && caster.isOnline()) {
                        caster.sendMessage("§7Malevolent Shrine has ended. The terrain has been restored.");
                    }
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    public void shutdown() {
        Domain domain = activeDomain;
        if (domain == null) return;
        if (domain.task != null) domain.task.cancel();
        for (Map.Entry<UUID, PlayerState> entry : domain.playerStates.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) entry.getValue().restore(player);
        }
        for (BlockState state : domain.originalBlocks.values()) {
            state.update(true, false);
        }
        activeDomain = null;
        restoring = false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (activeDomain != null && isDomainBlock(activeDomain, event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (activeDomain != null && isDomainBlock(activeDomain, event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (activeDomain == null || !event.getLocation().getWorld().equals(activeDomain.world)) return;
        event.blockList().removeIf(block -> isDomainBlock(activeDomain, block));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (activeDomain == null || !event.getBlock().getWorld().equals(activeDomain.world)) return;
        event.blockList().removeIf(block -> isDomainBlock(activeDomain, block));
    }

    private boolean isDomainBlock(Domain domain, Block block) {
        if (!block.getWorld().equals(domain.world)) return false;
        int dx = block.getX() - domain.origin.getBlockX();
        int dz = block.getZ() - domain.origin.getBlockZ();
        int dy = block.getY() - (domain.origin.getBlockY() + 30);
        return dx * dx + dy * dy + dz * dz <= RADIUS_SQUARED
                || block.getY() == domain.origin.getBlockY() - FLOOR_OFFSET
                && dx * dx + dz * dz <= RADIUS_SQUARED;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (activeDomain == null) return;
        // The saved state remains until the domain ends; if they rejoin during it,
        // the normal effect loop will continue applying the domain restrictions.
    }

    private static final class Domain {
        private final UUID casterId;
        private final World world;
        private final Location origin;
        private final List<BlockChange> blockPlan = new ArrayList<>();
        private final Map<Block, BlockState> originalBlocks = new HashMap<>();
        private final Map<UUID, PlayerState> playerStates = new HashMap<>();
        private final Map<UUID, Integer> slashCooldowns = new HashMap<>();
        private int nextBlock;
        private int elapsedTicks;
        private int completedTicks;
        private int nextSlashTick;
        private boolean completed;
        private boolean finishing;
        private BukkitRunnable task;

        private Domain(UUID casterId, World world, Location origin) {
            this.casterId = casterId;
            this.world = world;
            this.origin = origin;
        }
    }

    private static final class BlockChange {
        private final int x;
        private final int y;
        private final int z;
        private final Material material;

        private BlockChange(int x, int y, int z, Material material) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.material = material;
        }
    }

    private static final class PlayerState {
        private final float walkSpeed;
        private final float flySpeed;
        private final PotionEffect oldSlowness;

        private PlayerState(Player player) {
            this.walkSpeed = player.getWalkSpeed();
            this.flySpeed = player.getFlySpeed();
            this.oldSlowness = player.getPotionEffect(PotionEffectType.SLOWNESS);
        }

        private void restore(Player player) {
            player.setWalkSpeed(walkSpeed);
            player.setFlySpeed(flySpeed);
            player.removePotionEffect(PotionEffectType.SLOWNESS);
            if (oldSlowness != null) player.addPotionEffect(oldSlowness, true);
        }
    }
}
