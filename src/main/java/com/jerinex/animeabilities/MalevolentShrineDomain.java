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
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Malevolent Shrine domain for AnimeAbilities.
 * The 70-block size is implemented as a 35-block radius.
 */
public final class MalevolentShrineDomain implements Listener {
    private static final double RADIUS = 35.0;
    private static final double RADIUS_SQUARED = RADIUS * RADIUS;

    private static final int SLOW_TICKS = 80;       // 0-4 seconds
    private static final int FREEZE_END_TICK = 120; // 4-6 seconds
    private static final int BUILD_START_TICK = 120;// 6 seconds
    private static final int BUILD_END_TICK = 280;  // 14 seconds
    private static final int DOMAIN_END_TICK = 1480;// 60 seconds after construction

    private final AnimeAbilitiesPlugin plugin;
    private final Random random = new Random();

    private Domain activeDomain;

    public MalevolentShrineDomain(AnimeAbilitiesPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean activate(Player caster) {
        if (activeDomain != null) {
            caster.sendMessage("§cA Malevolent Shrine is already active.");
            return false;
        }
        if (!caster.isOnline() || caster.isDead()) return false;

        Location origin = caster.getLocation().getBlock().getLocation().add(0.5, 0, 0.5);
        Domain domain = new Domain(caster, origin);
        buildPlan(domain);
        activeDomain = domain;

        caster.sendMessage("§4§lMALEVOLENT SHRINE");
        caster.getWorld().playSound(origin, org.bukkit.Sound.ENTITY_WITHER_SPAWN, 2.0f, 0.55f);
        Sound shrineSound = Sound.sound(
                Key.key("animeabilities", "shrine"),
                Sound.Source.PLAYER,
                2.0f,
                1.0f
        );
        for (Player viewer : domain.world.getPlayers()) {
            if (inside(domain, viewer.getLocation())) {
                viewer.playSound(shrineSound, origin.getX(), origin.getY(), origin.getZ());
            }
        }
        caster.getWorld().spawnParticle(Particle.SOUL, origin.clone().add(0, 1, 0), 100, 2, 1, 2, 0.08);

        domain.task = new BukkitRunnable() {
            @Override
            public void run() {
                if (activeDomain != domain) {
                    cancel();
                    return;
                }

                if (!caster.isOnline() || caster.isDead() || !caster.getWorld().equals(domain.world)) {
                    finish(domain);
                    cancel();
                    return;
                }

                int tick = domain.elapsedTicks;

                if (tick < FREEZE_END_TICK) {
                    applyMovementEffects(domain, tick < SLOW_TICKS ? 1 : 10);
                } else if (tick < DOMAIN_END_TICK) {
                    applyMovementEffects(domain, 1);
                }

                if (tick >= BUILD_START_TICK && tick < BUILD_END_TICK) {
                    placeQueuedBlocks(domain, 27);
                }

                if (tick >= BUILD_START_TICK && tick <= BUILD_END_TICK) {
                    drawSphere(domain, tick);
                }

                if (tick == BUILD_END_TICK) {
                    caster.sendMessage("§4§lDOMAIN COMPLETE §c— Malevolent Shrine!");
                    domain.world.playSound(domain.origin, org.bukkit.Sound.ENTITY_ENDER_DRAGON_GROWL, 2.0f, 0.65f);
                    domain.world.spawnParticle(Particle.EXPLOSION, domain.origin.clone().add(0, 3, 0), 8, 4, 2, 4, 0.05);
                }

                if (tick > BUILD_END_TICK && tick < DOMAIN_END_TICK && tick % 2 == 0) {
                    performSlashes(domain);
                }

                if (tick >= DOMAIN_END_TICK) {
                    finish(domain);
                    cancel();
                    return;
                }

                domain.elapsedTicks++;
            }
        };
        domain.task.runTaskTimer(plugin, 1L, 1L);
        return true;
    }

    private void buildPlan(Domain domain) {
        int floorY = domain.origin.getBlockY() - 1;
        int centerX = domain.origin.getBlockX();
        int centerZ = domain.origin.getBlockZ();

        // Flat circular barrier floor, 70 blocks across.
        for (int x = -35; x <= 35; x++) {
            for (int z = -35; z <= 35; z++) {
                if ((x * x) + (z * z) <= 35 * 35) {
                    addPlacement(domain, centerX + x, floorY, centerZ + z, Material.BARRIER);
                }
            }
        }

        // Malevolent Shrine: raised blackstone base, four pillars, layered roof and spire.
        int baseY = floorY + 1;
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                addPlacement(domain, centerX + x, baseY, centerZ + z, Material.POLISHED_BLACKSTONE_BRICKS);
            }
        }

        for (int y = 1; y <= 8; y++) {
            for (int sx : new int[]{-4, 4}) {
                for (int sz : new int[]{-4, 4}) {
                    addPlacement(domain, centerX + sx, baseY + y, centerZ + sz, Material.NETHER_BRICKS);
                }
            }
        }

        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                if (Math.abs(x) == 6 || Math.abs(z) == 6 || (Math.abs(x) <= 3 && Math.abs(z) <= 3)) {
                    addPlacement(domain, centerX + x, baseY + 9, centerZ + z, Material.RED_NETHER_BRICKS);
                }
            }
        }
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                if (Math.abs(x) == 4 || Math.abs(z) == 4) {
                    addPlacement(domain, centerX + x, baseY + 10, centerZ + z, Material.RED_NETHER_BRICKS);
                }
            }
        }
        for (int y = 10; y <= 14; y++) {
            addPlacement(domain, centerX, baseY + y, centerZ, Material.GOLD_BLOCK);
            if (y <= 12) {
                addPlacement(domain, centerX + 1, baseY + y, centerZ, Material.NETHER_BRICKS);
                addPlacement(domain, centerX - 1, baseY + y, centerZ, Material.NETHER_BRICKS);
            }
        }
    }

    private void addPlacement(Domain domain, int x, int y, int z, Material material) {
        domain.placements.add(new BlockPlacement(new Location(domain.world, x, y, z), material));
    }

    private void placeQueuedBlocks(Domain domain, int amount) {
        int placed = 0;
        while (placed < amount && domain.nextPlacement < domain.placements.size()) {
            BlockPlacement placement = domain.placements.get(domain.nextPlacement++);
            Block block = placement.location.getBlock();

            if (!domain.originalBlocks.containsKey(placement.location)) {
                domain.originalBlocks.put(placement.location.clone(), block.getState());
            }
            block.setType(placement.material, false);
            placed++;
        }
    }

    private void drawSphere(Domain domain, int tick) {
        double progress = Math.min(1.0, (tick - BUILD_START_TICK) / (double) (BUILD_END_TICK - BUILD_START_TICK));
        double radius = RADIUS * progress;
        Location sphereCenter = domain.origin.clone().add(0, 34.5, 0);

        // A sparse expanding spherical shell; no permanent blocks are used for the shell.
        for (int i = 0; i < 96; i++) {
            double y = 1.0 - 2.0 * ((i + 0.5) / 96.0);
            double ring = Math.sqrt(Math.max(0, 1.0 - y * y));
            double angle = i * Math.PI * (3.0 - Math.sqrt(5.0));
            double x = Math.cos(angle) * ring;
            double z = Math.sin(angle) * ring;
            Location point = sphereCenter.clone().add(x * radius, y * radius, z * radius);
            domain.world.spawnParticle(Particle.DUST, point, 1, 0, 0, 0, 0,
                    new Particle.DustOptions(org.bukkit.Color.fromRGB(105, 8, 20), 1.5f));
        }
    }

    private void applyMovementEffects(Domain domain, int amplifier) {
        for (Player player : domain.world.getPlayers()) {
            if (!inside(domain, player.getLocation())) continue;
            if (player.getUniqueId().equals(domain.casterId)) continue;

            PlayerState state = domain.playerStates.computeIfAbsent(player.getUniqueId(), id -> new PlayerState(player));
            int duration = 30;
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, duration, amplifier, false, false, false), true);
            if (amplifier >= 10) {
                player.setWalkSpeed(0.0f);
                player.setFlySpeed(0.0f);
                player.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, duration, 250, false, false, false), true);
                player.setVelocity(new Vector(0, 0, 0));
            } else {
                player.setWalkSpeed(state.walkSpeed);
                player.setFlySpeed(state.flySpeed);
            }
        }
    }

    private void performSlashes(Domain domain) {
        Player caster = Bukkit.getPlayer(domain.casterId);
        for (int slash = 0; slash < 3; slash++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double offset = (random.nextDouble() - 0.5) * 38.0;
            double y = domain.origin.getY() + 1.0 + random.nextDouble() * 9.0;

            Vector direction = new Vector(Math.cos(angle), 0, Math.sin(angle));
            Vector perpendicular = new Vector(-direction.getZ(), 0, direction.getX());
            Location start = domain.origin.clone().add(perpendicular.clone().multiply(offset))
                    .add(direction.clone().multiply(-RADIUS));
            Location end = domain.origin.clone().add(perpendicular.clone().multiply(offset))
                    .add(direction.clone().multiply(RADIUS));
            start.setY(y);
            end.setY(y);

            Vector segment = end.toVector().subtract(start.toVector());
            double length = segment.length();
            Vector step = segment.clone().normalize().multiply(2.0);
            for (double distance = 0; distance <= length; distance += 2.0) {
                Location particleLoc = start.clone().add(step.clone().multiply(distance / 2.0));
                domain.world.spawnParticle(Particle.SWEEP_ATTACK, particleLoc, 1, 0, 0, 0, 0);
                domain.world.spawnParticle(Particle.CRIT, particleLoc, 2, 0.15, 0.12, 0.15, 0.02);
            }

            for (Player target : domain.world.getPlayers()) {
                if (target.getUniqueId().equals(domain.casterId) || !inside(domain, target.getLocation())) continue;
                if (distanceToSegmentSquared(target.getLocation().toVector().add(new Vector(0, 0.9, 0)),
                        start.toVector(), end.toVector()) <= 2.0) {
                    if (caster != null && caster.isOnline()) {
                        target.damage(0.75, caster);
                    } else {
                        target.damage(0.75);
                    }
                    domain.world.spawnParticle(Particle.DAMAGE_INDICATOR,
                            target.getLocation().add(0, 1, 0), 4, 0.25, 0.35, 0.25, 0.02);
                }
            }
        }
        if (domain.elapsedTicks % 10 == 0) {
            domain.world.playSound(domain.origin, org.bukkit.Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.2f,
                    0.65f + random.nextFloat() * 0.55f);
        }
    }

    private double distanceToSegmentSquared(Vector point, Vector start, Vector end) {
        Vector segment = end.clone().subtract(start);
        double lengthSquared = segment.lengthSquared();
        if (lengthSquared == 0) return point.distanceSquared(start);
        double t = Math.max(0, Math.min(1, point.clone().subtract(start).dot(segment) / lengthSquared));
        Vector projection = start.clone().add(segment.multiply(t));
        return point.distanceSquared(projection);
    }

    private boolean inside(Domain domain, Location location) {
        return location.getWorld().equals(domain.world)
                && location.distanceSquared(domain.origin) <= RADIUS_SQUARED;
    }

    private void finish(Domain domain) {
        if (domain.finished) return;
        domain.finished = true;

        if (domain.task != null) domain.task.cancel();

        // Restore every block changed by the domain, including the barrier floor and shrine.
        for (BlockState original : domain.originalBlocks.values()) {
            original.update(true, false);
        }

        // Restore potion effects and movement settings for everyone affected.
        for (Map.Entry<UUID, PlayerState> entry : domain.playerStates.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) {
                entry.getValue().restore(player);
                player.sendMessage("§7Malevolent Shrine has ended.");
            }
        }

        domain.world.spawnParticle(Particle.REVERSE_PORTAL, domain.origin.clone().add(0, 2, 0),
                180, 8, 5, 8, 0.12);
        domain.world.playSound(domain.origin, org.bukkit.Sound.BLOCK_BEACON_DEACTIVATE, 2.0f, 0.6f);

        if (activeDomain == domain) activeDomain = null;
    }

    public void shutdown() {
        if (activeDomain != null) finish(activeDomain);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDomainBlockBreak(BlockBreakEvent event) {
        if (activeDomain != null && isModifiedArea(activeDomain, event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDomainBlockPlace(BlockPlaceEvent event) {
        if (activeDomain != null && isModifiedArea(activeDomain, event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    private boolean isModifiedArea(Domain domain, Location location) {
        return location.getWorld().equals(domain.world)
                && location.distanceSquared(domain.origin) <= RADIUS_SQUARED;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (activeDomain != null) {
            PlayerState state = activeDomain.playerStates.remove(event.getPlayer().getUniqueId());
            if (state != null) state.restore(event.getPlayer());
        }
    }

    private static final class Domain {
        final UUID casterId;
        final Location origin;
        final World world;
        final List<BlockPlacement> placements = new ArrayList<>();
        final Map<Location, BlockState> originalBlocks = new HashMap<>();
        final Map<UUID, PlayerState> playerStates = new HashMap<>();
        int nextPlacement;
        int elapsedTicks;
        boolean finished;
        BukkitRunnable task;

        Domain(Player caster, Location origin) {
            this.casterId = caster.getUniqueId();
            this.origin = origin.clone();
            this.world = origin.getWorld();
        }
    }

    private static final class PlayerState {
        final float walkSpeed;
        final float flySpeed;
        final List<PotionEffect> effects = new ArrayList<>();

        PlayerState(Player player) {
            this.walkSpeed = player.getWalkSpeed();
            this.flySpeed = player.getFlySpeed();
            this.effects.addAll(player.getActivePotionEffects());
        }

        void restore(Player player) {
            player.setWalkSpeed(walkSpeed);
            player.setFlySpeed(flySpeed);
            for (PotionEffect current : player.getActivePotionEffects()) {
                player.removePotionEffect(current.getType());
            }
            for (PotionEffect effect : effects) {
                player.addPotionEffect(effect, true);
            }
        }
    }

    private record BlockPlacement(Location location, Material material) {}
}
