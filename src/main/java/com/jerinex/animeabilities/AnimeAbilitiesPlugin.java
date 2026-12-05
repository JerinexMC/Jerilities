
package com.jerinex.animeabilities;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.Item;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerChatEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AnimeAbilitiesPlugin extends JavaPlugin implements Listener, TabCompleter {

    private static final double REWIND_RADIUS = 20.0;
    private static final double REWIND_RADIUS_SQ = REWIND_RADIUS * REWIND_RADIUS;
    private static final long LOOP_DURATION_SECONDS = 25L;
    private static final long COOLDOWN_SECONDS = 40L;

    private static final long GENJUTSU_DURATION_SECONDS = 30L;
    private static final long GENJUTSU_WAIT_TICKS = 100L;
    private static final double BEHIND_ENEMY_DISTANCE = 10.0;

    private static final double BOOGIE_MAX_DISTANCE = 15.0;
    private static final double BOOGIE_MAX_DISTANCE_SQ =
            BOOGIE_MAX_DISTANCE * BOOGIE_MAX_DISTANCE;

    private static final int BAL_ORB_COUNT = 10;
    private static final int BAL_BARRAGE_TICKS = 200;
    private static final double BAL_HIT_DAMAGE = 0.5;

    private static final int MAX_SUMMON_BOTS = 5;

    private final Map<UUID, TimeAnchor> activeAnchors = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, GenjutsuState> activeGenjutsu = new HashMap<>();
    private final Map<UUID, UUID> boogieTargets = new HashMap<>();
    private final Map<UUID, List<LargeFireball>> activeBalHalos = new HashMap<>();
    private final Map<UUID, BukkitRunnable> activeBalBarrages = new HashMap<>();
    private final Map<UUID, List<String>> lastSummonedBots = new HashMap<>();

    private MalevolentShrineDomain malevolentShrineDomain;
    private DemonBotAbilities demonBotAbilities;

    private final NamespacedKey ghostItemKey =
            new NamespacedKey(this, "genjutsu_ghost_item");

    private final NamespacedKey balFireballKey =
            new NamespacedKey(this, "bal_barrage_fireball");

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);

        malevolentShrineDomain = new MalevolentShrineDomain(this);
        Bukkit.getPluginManager().registerEvents(malevolentShrineDomain, this);

        demonBotAbilities = new DemonBotAbilities(this);
        demonBotAbilities.start();

        registerTabCompleter("timereverse");
        registerTabCompleter("boogiewoogie");
        registerTabCompleter("forcechat");
        registerTabCompleter("forcecmd");
        registerTabCompleter("forcegen");
        registerTabCompleter("demonify");

        startAuraTask();
        startBalHaloTask();

        getLogger().info("AnimeAbilities enabled for Paper 1.21.11.");
    }

    private void registerTabCompleter(String cmdName) {
        if (getCommand(cmdName) != null) {
            getCommand(cmdName).setTabCompleter(this);
        }
    }

    @Override
    public void onDisable() {
        if (malevolentShrineDomain != null) {
            malevolentShrineDomain.shutdown();
        }

        if (demonBotAbilities != null) {
            demonBotAbilities.shutdown();
        }

        activeAnchors.clear();
        cooldowns.clear();
        activeGenjutsu.clear();
        boogieTargets.clear();
        lastSummonedBots.clear();

        for (UUID uuid : List.copyOf(activeBalHalos.keySet())) {
            clearBalHalo(uuid);
        }

        for (BukkitRunnable task : activeBalBarrages.values()) {
            task.cancel();
        }

        activeBalBarrages.clear();
    }

    // =========================================================================
    // SUMMONING AND STRONG UPGRADE
    // =========================================================================

    private void triggerSummoning(Player summoner, int count) {
        int clamped = Math.max(1, Math.min(MAX_SUMMON_BOTS, count));

        List<String> botNames = new ArrayList<>(clamped);

        for (int i = 1; i <= clamped; i++) {
            botNames.add("Jerinex" + i);
        }

        lastSummonedBots.put(summoner.getUniqueId(), botNames);

        Location summonLoc = summoner.getLocation();

        summoner.getWorld().playSound(
                summonLoc,
                org.bukkit.Sound.BLOCK_END_PORTAL_SPAWN,
                1.2f,
                0.9f
        );

        summoner.getWorld().spawnParticle(
                Particle.PORTAL,
                summonLoc.clone().add(0, 1.0, 0),
                60,
                1.2,
                1.0,
                1.2,
                0.08
        );

        summoner.sendMessage(
                "§5Summoning " + clamped + " bot" +
                        (clamped == 1 ? "" : "s") + "."
        );

        long delay = 0L;

        for (String botName : botNames) {
            final long taskDelay = delay;

            Bukkit.getScheduler().runTaskLater(
                    this,
                    () -> Bukkit.dispatchCommand(
                            Bukkit.getConsoleSender(),
                            "pvpbot spawn " + botName
                    ),
                    taskDelay
            );

            delay += 6L;
        }

        final long kitDelay = delay;

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "pvpbot kit give lsmp all"
                ),
                kitDelay
        );

        delay += 8L;

        final long teleportDelay = delay;

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "pvpbot tp all " + summoner.getName()
                ),
                teleportDelay
        );

        delay += 8L;

        final long factionDelay = delay;

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "pvpbot faction join bot all"
                ),
                factionDelay
        );

        delay += 6L;

        final long summonerFactionDelay = delay;

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "pvpbot faction join bot " + summoner.getName()
                ),
                summonerFactionDelay
        );
    }

    private void triggerStrongUpgrade(Player user) {
        Location loc = user.getLocation();

        user.getWorld().playSound(
                loc,
                org.bukkit.Sound.ENTITY_WITHER_SPAWN,
                1.0f,
                1.2f
        );

        user.getWorld().spawnParticle(
                Particle.ELECTRIC_SPARK,
                loc.clone().add(0, 1.0, 0),
                45,
                1.0,
                1.0,
                1.0,
                0.06
        );

        user.sendMessage("§6Upgraded summoned bots with kit nn.");

        Bukkit.dispatchCommand(
                Bukkit.getConsoleSender(),
                "pvpbot kit give nn all"
        );

        List<String> bots = lastSummonedBots.get(user.getUniqueId());

        if (bots != null) {
            long delay = 5L;

            for (String botName : bots) {
                final long taskDelay = delay;

                Bukkit.getScheduler().runTaskLater(
                        this,
                        () -> Bukkit.dispatchCommand(
                                Bukkit.getConsoleSender(),
                                "pvpbot kit give nn " + botName
                        ),
                        taskDelay
                );

                delay += 4L;
            }
        }
    }

    // =========================================================================
    // BAL
    // =========================================================================

    private void spawnBalHalo(Player player) {
        UUID uuid = player.getUniqueId();

        clearBalHalo(uuid);

        BukkitRunnable existingBarrage = activeBalBarrages.remove(uuid);

        if (existingBarrage != null) {
            existingBarrage.cancel();
        }

        World world = player.getWorld();

        List<LargeFireball> orbs = new ArrayList<>(BAL_ORB_COUNT);
        Location[] slots = computeHaloPositions(player);

        for (int i = 0; i < BAL_ORB_COUNT; i++) {
            LargeFireball orb = world.spawn(
                    slots[i],
                    LargeFireball.class,
                    fb -> {
                        fb.setShooter(player);
                        fb.setGravity(false);
                        fb.setDirection(new Vector(0, 0, 0));
                        fb.setVelocity(new Vector(0, 0, 0));
                        fb.setYield(0.0f);
                        fb.setIsIncendiary(false);
                        fb.setInvulnerable(true);

                        fb.getPersistentDataContainer().set(
                                balFireballKey,
                                PersistentDataType.STRING,
                                uuid.toString()
                        );
                    }
            );

            orbs.add(orb);
        }

        activeBalHalos.put(uuid, orbs);

        Location loc = player.getLocation();

        world.playSound(
                loc,
                org.bukkit.Sound.ENTITY_WITHER_SPAWN,
                1.1f,
                0.65f
        );

        world.playSound(
                loc,
                org.bukkit.Sound.ENTITY_BLAZE_AMBIENT,
                1.4f,
                0.55f
        );

        world.spawnParticle(
                Particle.LARGE_SMOKE,
                loc.clone().add(0, 1.3, 0),
                35,
                0.9,
                0.7,
                0.9,
                0.03
        );

        player.sendMessage(
                "§6§l[BAL] §e10 orbs formed behind you. Right-click to unleash barrage."
        );
    }

    private void clearBalHalo(UUID uuid) {
        List<LargeFireball> orbs = activeBalHalos.remove(uuid);

        if (orbs != null) {
            for (LargeFireball orb : orbs) {
                if (orb != null && orb.isValid()) {
                    orb.remove();
                }
            }
        }
    }

    private Location[] computeHaloPositions(Player player) {
        Location base = player.getLocation();
        World world = base.getWorld();

        Vector forward = base.getDirection().clone().setY(0);

        if (forward.lengthSquared() < 0.0001) {
            forward = new Vector(0, 0, 1);
        } else {
            forward.normalize();
        }

        Vector right = new Vector(
                -forward.getZ(),
                0,
                forward.getX()
        ).normalize();

        Vector back = forward.clone().multiply(-1.0);

        Location center = base.clone()
                .add(0, 1.85, 0)
                .add(back.multiply(1.15));

        Location[] positions = new Location[BAL_ORB_COUNT];

        double radius = 1.45;

        for (int i = 0; i < BAL_ORB_COUNT; i++) {
            double t = (double) i / (BAL_ORB_COUNT - 1);
            double angle = Math.toRadians(-115.0 + (230.0 * t));

            double sideOffset = Math.sin(angle) * radius;
            double heightOffset = Math.cos(angle) * radius * 0.85;
            double depthOffset = Math.abs(Math.sin(angle)) * 0.35;

            Location slot = center.clone()
                    .add(right.clone().multiply(sideOffset))
                    .add(0, heightOffset, 0)
                    .add(forward.clone().multiply(depthOffset));

            slot.setWorld(world);
            positions[i] = slot;
        }

        return positions;
    }

    private void startBalHaloTask() {
        Particle.DustOptions darkChakraDust =
                new Particle.DustOptions(Color.fromRGB(25, 10, 10), 1.35f);

        new BukkitRunnable() {
            @Override
            public void run() {
                activeBalHalos.entrySet().removeIf(entry -> {
                    Player player = Bukkit.getPlayer(entry.getKey());

                    if (player == null || !player.isOnline() || player.isDead()) {
                        for (LargeFireball orb : entry.getValue()) {
                            if (orb != null && orb.isValid()) {
                                orb.remove();
                            }
                        }

                        return true;
                    }

                    List<LargeFireball> orbs = entry.getValue();

                    orbs.removeIf(orb -> orb == null || !orb.isValid());

                    if (orbs.isEmpty()) {
                        return true;
                    }

                    Location[] slots = computeHaloPositions(player);
                    World world = player.getWorld();

                    for (int i = 0; i < orbs.size() && i < slots.length; i++) {
                        LargeFireball orb = orbs.get(i);

                        orb.teleport(slots[i]);
                        orb.setVelocity(new Vector(0, 0, 0));
                        orb.setDirection(new Vector(0, 0, 0));

                        world.spawnParticle(
                                Particle.DUST,
                                slots[i],
                                2,
                                0.12,
                                0.12,
                                0.12,
                                0.0,
                                darkChakraDust
                        );

                        world.spawnParticle(
                                Particle.FLAME,
                                slots[i],
                                1,
                                0.08,
                                0.08,
                                0.08,
                                0.01
                        );
                    }

                    return false;
                });
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRightClickBarrage(PlayerInteractEvent event) {
        Action action = event.getAction();

        if (action != Action.RIGHT_CLICK_AIR
                && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        List<LargeFireball> haloOrbs = activeBalHalos.get(uuid);

        if (haloOrbs == null || haloOrbs.isEmpty()) {
            return;
        }

        clearBalHalo(uuid);

        Bukkit.getScheduler().runTask(
                this,
                () -> launchBalBarrage(player)
        );
    }

    private void launchBalBarrage(Player player) {
        UUID uuid = player.getUniqueId();

        BukkitRunnable previous = activeBalBarrages.remove(uuid);

        if (previous != null) {
            previous.cancel();
        }

        World world = player.getWorld();

        world.playSound(
                player.getLocation(),
                org.bukkit.Sound.ENTITY_ENDER_DRAGON_GROWL,
                1.4f,
                0.7f
        );

        world.playSound(
                player.getLocation(),
                org.bukkit.Sound.ENTITY_WITHER_SHOOT,
                1.5f,
                0.55f
        );

        player.sendMessage("§4§l[BAL] §c10s Fireball Barrage unleashed!");

        BukkitRunnable barrageTask = new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                if (ticks >= BAL_BARRAGE_TICKS
                        || !player.isOnline()
                        || player.isDead()) {

                    activeBalBarrages.remove(uuid);
                    cancel();
                    return;
                }

                World currentWorld = player.getWorld();

                Location eyeLoc = player.getEyeLocation();
                Vector aimDir = eyeLoc.getDirection().normalize();

                for (int i = 0; i < 3; i++) {
                    Vector spread = new Vector(
                            (Math.random() - 0.5) * 0.22,
                            (Math.random() - 0.5) * 0.16,
                            (Math.random() - 0.5) * 0.22
                    );

                    Vector shotDir = aimDir.clone()
                            .add(spread)
                            .normalize();

                    Location spawnLoc = eyeLoc.clone()
                            .add(shotDir.clone().multiply(1.5))
                            .add(
                                    (Math.random() - 0.5) * 1.4,
                                    (Math.random() - 0.5) * 0.9,
                                    (Math.random() - 0.5) * 1.4
                            );

                    currentWorld.spawn(
                            spawnLoc,
                            LargeFireball.class,
                            fb -> {
                                fb.setShooter(player);
                                fb.setGravity(false);
                                fb.setYield(2.0f);
                                fb.setIsIncendiary(true);
                                fb.setDirection(shotDir);
                                fb.setVelocity(shotDir.clone().multiply(2.2));

                                fb.getPersistentDataContainer().set(
                                        balFireballKey,
                                        PersistentDataType.STRING,
                                        uuid.toString()
                                );
                            }
                    );

                    currentWorld.spawnParticle(
                            Particle.FLAME,
                            spawnLoc,
                            8,
                            0.2,
                            0.2,
                            0.2,
                            0.04
                    );

                    currentWorld.spawnParticle(
                            Particle.LARGE_SMOKE,
                            spawnLoc,
                            4,
                            0.15,
                            0.15,
                            0.15,
                            0.02
                    );
                }

                currentWorld.playSound(
                        player.getLocation(),
                        org.bukkit.Sound.ENTITY_GHAST_SHOOT,
                        1.2f,
                        0.65f + (float) (Math.random() * 0.35)
                );

                if (ticks % 8 == 0) {
                    currentWorld.playSound(
                            player.getLocation(),
                            org.bukkit.Sound.ENTITY_BLAZE_SHOOT,
                            1.3f,
                            0.55f
                    );
                }

                ticks += 4;
            }
        };

        activeBalBarrages.put(uuid, barrageTask);
        barrageTask.runTaskTimer(this, 0L, 4L);
    }

    // =========================================================================
    // BAL FIREBALL DAMAGE
    // =========================================================================

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBalFireballDirectHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Fireball fireball)) {
            return;
        }

        if (!fireball.getPersistentDataContainer().has(
                balFireballKey,
                PersistentDataType.STRING
        )) {
            return;
        }

        if (event.getHitEntity() instanceof LivingEntity target) {
            if (fireball.getShooter() instanceof Player shooter
                    && target.getUniqueId().equals(shooter.getUniqueId())) {

                event.setCancelled(true);
                return;
            }

            target.setNoDamageTicks(0);

            if (fireball.getShooter() instanceof LivingEntity shooter) {
                target.damage(BAL_HIT_DAMAGE, shooter);
            } else {
                target.damage(BAL_HIT_DAMAGE);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBalFireballDamageScale(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Fireball fireball)) {
            return;
        }

        if (!fireball.getPersistentDataContainer().has(
                balFireballKey,
                PersistentDataType.STRING
        )) {
            return;
        }

        if (fireball.getShooter() instanceof Player shooter
                && event.getEntity().getUniqueId().equals(shooter.getUniqueId())) {

            event.setCancelled(true);
            return;
        }

        event.setDamage(BAL_HIT_DAMAGE);
    }

    // =========================================================================
    // GENJUTSU
    // =========================================================================

    private void activateGenjutsuFor(Player player) {
        UUID uuid = player.getUniqueId();

        GenjutsuState state = new GenjutsuState(
                uuid,
                player.getLocation().clone()
        );

        activeGenjutsu.put(uuid, state);

        player.sendMessage("§5Genjutsu active (30s).");

        player.playSound(
                player.getLocation(),
                org.bukkit.Sound.ENTITY_ILLUSIONER_CAST_SPELL,
                1.2f,
                0.85f
        );

        player.getWorld().spawnParticle(
                Particle.WITCH,
                player.getLocation().add(0, 1.0, 0),
                35,
                0.6,
                0.9,
                0.6,
                0.04
        );

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> {
                    if (activeGenjutsu.get(uuid) == state) {
                        activeGenjutsu.remove(uuid);
                    }
                },
                GENJUTSU_DURATION_SECONDS * 20L
        );
    }

    public void activateBotGenjutsu(Player bot) {
        activateGenjutsuFor(bot);
    }

    private void triggerGenjutsuStructureAndBehindWarp(
            Player player,
            GenjutsuState genjutsu,
            EntityDamageEvent damageEvent
    ) {
        Location deathSpot = player.getLocation().clone();
        World world = deathSpot.getWorld();

        if (world == null) {
            return;
        }

        List<Item> ghostDrops = spawnRealStackGhostDrops(player, deathSpot);

        LivingEntity attacker = null;

        if (damageEvent instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();

            if (damager instanceof LivingEntity living) {
                attacker = living;
            } else if (damager instanceof Projectile proj
                    && proj.getShooter() instanceof LivingEntity shooter) {

                attacker = shooter;
            }
        }

        final LivingEntity targetAttacker = attacker;

        player.setFireTicks(0);
        player.setFallDistance(0);
        player.setVelocity(new Vector(0, 0, 0));

        double maxHp = resolveMaxHealth(player);

        player.setHealth(
                Math.min(maxHp, Math.max(12.0, maxHp * 0.85))
        );

        player.updateInventory();

        Location structureSpot = new Location(
                world,
                0.5,
                100.0,
                0.5,
                player.getLocation().getYaw(),
                player.getLocation().getPitch()
        );

        player.teleport(structureSpot);

        world.spawnParticle(
                Particle.SMOKE,
                deathSpot.clone().add(0, 1, 0),
                40,
                0.5,
                0.7,
                0.5,
                0.03
        );

        world.playSound(
                deathSpot,
                org.bukkit.Sound.ENTITY_ILLUSIONER_MIRROR_MOVE,
                1.4f,
                0.9f
        );

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> {
                    cleanupGhostItems(ghostDrops);

                    if (!player.isOnline() || player.isDead()) {
                        return;
                    }

                    Location finalDestination;

                    if (targetAttacker != null
                            && targetAttacker.isValid()
                            && targetAttacker.getWorld().equals(world)) {

                        Vector backDir = targetAttacker.getLocation()
                                .getDirection()
                                .clone();

                        backDir.setY(0);

                        if (backDir.lengthSquared() < 0.0001) {
                            backDir = new Vector(0, 0, -1);
                        } else {
                            backDir.normalize();
                        }

                        Location candidate = targetAttacker.getLocation()
                                .clone()
                                .subtract(backDir.multiply(BEHIND_ENEMY_DISTANCE));

                        candidate.setY(targetAttacker.getLocation().getY());

                        if (candidate.getBlock().getType().isSolid()
                                || candidate.clone().add(0, 1, 0)
                                .getBlock().getType().isSolid()) {

                            int highestY = world.getHighestBlockYAt(candidate) + 1;
                            candidate.setY(Math.max(candidate.getY(), highestY));
                        }

                        Vector lookAtTarget = targetAttacker.getLocation()
                                .toVector()
                                .subtract(candidate.toVector());

                        candidate.setDirection(lookAtTarget);
                        finalDestination = candidate;

                        if (targetAttacker instanceof Player killerPlayer
                                && killerPlayer.isOnline()) {

                            killerPlayer.addPotionEffect(
                                    new PotionEffect(
                                            PotionEffectType.BLINDNESS,
                                            20,
                                            0,
                                            false,
                                            false,
                                            false
                                    )
                            );
                        }
                    } else {
                        finalDestination = genjutsu.origin.clone();
                    }

                    player.setFallDistance(0);
                    player.setVelocity(new Vector(0, 0, 0));
                    player.teleport(finalDestination);

                    world.spawnParticle(
                            Particle.PORTAL,
                            finalDestination.clone().add(0, 1, 0),
                            70,
                            0.7,
                            1.0,
                            0.7,
                            0.09
                    );

                    player.playSound(
                            finalDestination,
                            org.bukkit.Sound.ENTITY_ENDERMAN_TELEPORT,
                            1.3f,
                            0.8f
                    );
                },
                GENJUTSU_WAIT_TICKS
        );
    }

    // =========================================================================
    // BOOGIE WOOGIE
    // =========================================================================

    private void triggerBoogieWoogieSwap(Player user) {
        UUID targetId = boogieTargets.get(user.getUniqueId());

        if (targetId == null) {
            user.sendMessage(
                    "§cNo Boogie Woogie target set. Use /boogiewoogie <player>."
            );
            return;
        }

        Player target = Bukkit.getPlayer(targetId);

        if (target == null || !target.isOnline() || target.isDead()) {
            user.sendMessage("§cTarget unavailable.");
            return;
        }

        if (!user.getWorld().equals(target.getWorld())) {
            user.sendMessage("§cTarget is in another dimension.");
            return;
        }

        double distSq = user.getLocation().distanceSquared(target.getLocation());

        if (distSq > BOOGIE_MAX_DISTANCE_SQ) {
            user.sendMessage("§cTarget must be within 15 blocks.");
            return;
        }

        Location userLoc = user.getLocation().clone();
        Location targetLoc = target.getLocation().clone();

        Vector userVel = user.getVelocity().clone();
        Vector targetVel = target.getVelocity().clone();

        user.teleport(targetLoc);
        target.teleport(userLoc);

        user.setVelocity(targetVel);
        target.setVelocity(userVel);

        Sound clapSound = Sound.sound(
                Key.key("animeabilities", "boogie_woogie"),
                Sound.Source.PLAYER,
                1.5f,
                1.0f
        );

        World world = user.getWorld();

        for (Player viewer : world.getPlayers()) {
            if (viewer.getLocation().distanceSquared(userLoc) <= 900.0
                    || viewer.getLocation().distanceSquared(targetLoc) <= 900.0) {

                viewer.playSound(
                        clapSound,
                        userLoc.getX(),
                        userLoc.getY(),
                        userLoc.getZ()
                );

                viewer.playSound(
                        userLoc,
                        org.bukkit.Sound.ENTITY_PLAYER_ATTACK_STRONG,
                        1.2f,
                        1.3f
                );

                viewer.playSound(
                        targetLoc,
                        org.bukkit.Sound.ENTITY_ENDERMAN_TELEPORT,
                        1.1f,
                        1.2f
                );
            }
        }

        world.spawnParticle(
                Particle.PORTAL,
                userLoc.clone().add(0, 1, 0),
                40,
                0.5,
                0.8,
                0.5,
                0.06
        );

        world.spawnParticle(
                Particle.PORTAL,
                targetLoc.clone().add(0, 1, 0),
                40,
                0.5,
                0.8,
                0.5,
                0.06
        );

        world.spawnParticle(
                Particle.END_ROD,
                userLoc.clone().add(0, 1, 0),
                18,
                0.4,
                0.6,
                0.4,
                0.03
        );

        world.spawnParticle(
                Particle.END_ROD,
                targetLoc.clone().add(0, 1, 0),
                18,
                0.4,
                0.6,
                0.4,
                0.03
        );
    }

    // =========================================================================
    // CHAT HANDLER
    // =========================================================================

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerChat(PlayerChatEvent event) {
        String msg = event.getMessage().trim();
        Player player = event.getPlayer();

        String upper = msg.toUpperCase();

        // Demonified bot ability triggers are handled first.
        if (demonBotAbilities != null
                && demonBotAbilities.handleAbilityChat(player, msg)) {

            event.setCancelled(true);
            return;
        }

        if (msg.equalsIgnoreCase("Ryomen")) {
            event.setCancelled(true);

            Bukkit.getScheduler().runTask(
                    this,
                    () -> {
                        if (malevolentShrineDomain != null) {
                            malevolentShrineDomain.activate(player);
                        }
                    }
            );

            return;
        }

        if (upper.startsWith("SUMMONING")) {
            if (!player.isOp()
                    && !player.getName().equalsIgnoreCase("Jerinex")) {
                return;
            }

            String[] parts = msg.trim().split("\\s+");

            if (parts.length >= 2) {
                try {
                    int count = Integer.parseInt(parts[1]);

                    if (count >= 1 && count <= MAX_SUMMON_BOTS) {
                        event.setCancelled(true);

                        Bukkit.getScheduler().runTask(
                                this,
                                () -> triggerSummoning(player, count)
                        );
                    }
                } catch (NumberFormatException ignored) {
                }
            }

            return;
        }

        if (msg.equalsIgnoreCase("STRONG")) {
            if (!player.isOp()
                    && !player.getName().equalsIgnoreCase("Jerinex")) {
                return;
            }

            event.setCancelled(true);

            Bukkit.getScheduler().runTask(
                    this,
                    () -> triggerStrongUpgrade(player)
            );

            return;
        }

        if (msg.equalsIgnoreCase("BAL")) {
            event.setCancelled(true);

            Bukkit.getScheduler().runTask(
                    this,
                    () -> spawnBalHalo(player)
            );

            return;
        }

        if (msg.equalsIgnoreCase("A")) {
            if (boogieTargets.containsKey(player.getUniqueId())) {
                event.setCancelled(true);

                Bukkit.getScheduler().runTask(
                        this,
                        () -> triggerBoogieWoogieSwap(player)
                );
            }

            return;
        }

        if (msg.equalsIgnoreCase("GEN")) {
            if (!player.isOp()) {
                return;
            }

            event.setCancelled(true);

            Bukkit.getScheduler().runTask(
                    this,
                    () -> activateGenjutsuFor(player)
            );
        }
    }

    // =========================================================================
    // COMMAND HANDLER
    // =========================================================================

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        String cmd = command.getName().toLowerCase();

        if (cmd.equals("demonify")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cOP required.");
                return true;
            }

            if (args.length != 1) {
                sender.sendMessage("§cUsage: /demonify <player>");
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[0]);

            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }

            if (demonBotAbilities == null) {
                sender.sendMessage("§cDemon bot system is not enabled.");
                return true;
            }

            if (!demonBotAbilities.demonify(target)) {
                sender.sendMessage("§eThat player is already demonified.");
                return true;
            }

            sender.sendMessage(
                    "§4§lDEMONIFIED §c" + target.getName()
                            + " is now an automatic ability user."
            );

            return true;
        }

        if (cmd.equals("boogiewoogie")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("Only players can use /boogiewoogie.");
                return true;
            }

            if (args.length < 1) {
                player.sendMessage("§cUsage: /boogiewoogie <player>");
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[0]);

            if (target == null || !target.isOnline()) {
                player.sendMessage("§cPlayer not found.");
                return true;
            }

            boogieTargets.put(
                    player.getUniqueId(),
                    target.getUniqueId()
            );

            player.sendMessage(
                    "§dBoogie Woogie target set to §f"
                            + target.getName()
                            + " §d(type A within 15 blocks)."
            );

            return true;
        }

        if (cmd.equals("forcechat")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cOP required.");
                return true;
            }

            if (args.length < 2) {
                sender.sendMessage(
                        "§cUsage: /forcechat <player> <message>"
                );
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[0]);

            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }

            String message = String.join(
                    " ",
                    Arrays.copyOfRange(args, 1, args.length)
            );

            target.chat(message);
            return true;
        }

        if (cmd.equals("forcecmd")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cOP required.");
                return true;
            }

            if (args.length < 2) {
                sender.sendMessage(
                        "§cUsage: /forcecmd <player> <command>"
                );
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[0]);

            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }

            String rawCommand = String.join(
                    " ",
                    Arrays.copyOfRange(args, 1, args.length)
            );

            if (rawCommand.startsWith("/")) {
                rawCommand = rawCommand.substring(1);
            }

            target.performCommand(rawCommand);
            return true;
        }

        if (cmd.equals("forcegen")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cOP required.");
                return true;
            }

            if (args.length < 1) {
                sender.sendMessage("§cUsage: /forcegen <player>");
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[0]);

            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }

            activateGenjutsuFor(target);
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use Time Reverse.");
            return true;
        }

        if (!cmd.equals("timereverse")) {
            return false;
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("cancel")) {
            activeAnchors.remove(player.getUniqueId());
            player.sendMessage("§7Anchor cancelled.");
            return true;
        }

        UUID uuid = player.getUniqueId();

        if (activeAnchors.containsKey(uuid)) {
            player.sendMessage("§dAnchor already active.");
            return true;
        }

        long now = System.currentTimeMillis();

        Long cooldownEnd = cooldowns.get(uuid);

        if (cooldownEnd != null && now < cooldownEnd) {
            long remaining = Math.max(
                    1L,
                    (cooldownEnd - now + 999L) / 1000L
            );

            player.sendMessage("§cCooldown: " + remaining + "s.");
            return true;
        }

        TimeAnchor anchor = createAnchor(player);

        activeAnchors.put(uuid, anchor);

        cooldowns.put(
                uuid,
                now + (COOLDOWN_SECONDS * 1000L)
        );

        player.sendMessage(
                "§5Time anchor locked (" + LOOP_DURATION_SECONDS + "s)."
        );

        player.playSound(
                player.getLocation(),
                org.bukkit.Sound.BLOCK_RESPAWN_ANCHOR_CHARGE,
                1.0f,
                1.25f
        );

        Bukkit.getScheduler().runTaskLater(
                this,
                () -> {
                    if (activeAnchors.get(uuid) == anchor) {
                        activeAnchors.remove(uuid);
                    }
                },
                LOOP_DURATION_SECONDS * 20L
        );

        return true;
    }

    public void activateBotBal(Player bot) {
        // Create the usual ten-orb halo first.
        spawnBalHalo(bot);

        // Bots cannot right-click, so automatically launch it.
        Bukkit.getScheduler().runTaskLater(
                this,
                () -> {
                    if (!bot.isOnline() || bot.isDead()) {
                        clearBalHalo(bot.getUniqueId());
                        return;
                    }

                    clearBalHalo(bot.getUniqueId());
                    launchBalBarrage(bot);
                },
                1L
        );
    }

    private boolean hasAdminAccess(CommandSender sender) {
        return sender.isOp()
                || sender.hasPermission("animeabilities.admin");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        String cmd = command.getName().toLowerCase();

        if (cmd.equals("timereverse") && args.length == 1) {
            return List.of("cancel");
        }

        if ((cmd.equals("boogiewoogie")
                || cmd.equals("forcechat")
                || cmd.equals("forcecmd")
                || cmd.equals("forcegen")
                || cmd.equals("demonify"))
                && args.length == 1) {

            return Bukkit.getOnlinePlayers()
                    .stream()
                    .map(Player::getName)
                    .toList();
        }

        return List.of();
    }

    // =========================================================================
    // TIME REVERSE
    // =========================================================================

    private TimeAnchor createAnchor(Player owner) {
        Location origin = owner.getLocation().clone();
        World world = origin.getWorld();

        ItemStack[] contents =
                cloneSlots(owner.getInventory().getContents());

        ItemStack[] armor =
                cloneSlots(owner.getInventory().getArmorContents());

        ItemStack offhand =
                cloneSingle(owner.getInventory().getItemInOffHand());

        List<PotionEffect> effects = owner.getActivePotionEffects()
                .stream()
                .map(pe -> new PotionEffect(
                        pe.getType(),
                        pe.getDuration(),
                        pe.getAmplifier(),
                        pe.isAmbient(),
                        pe.hasParticles(),
                        pe.hasIcon()
                ))
                .toList();

        Map<UUID, NearbyPlayerState> nearbyStates = new HashMap<>();

        if (world != null) {
            for (Player other : world.getPlayers()) {
                if (other.getUniqueId().equals(owner.getUniqueId())) {
                    continue;
                }

                if (other.getLocation().distanceSquared(origin)
                        <= REWIND_RADIUS_SQ) {

                    nearbyStates.put(
                            other.getUniqueId(),
                            new NearbyPlayerState(
                                    other.getLocation().clone(),
                                    other.getHealth(),
                                    other.getVelocity().clone()
                            )
                    );
                }
            }
        }

        return new TimeAnchor(
                owner.getUniqueId(),
                origin,
                owner.getHealth(),
                owner.getFoodLevel(),
                owner.getSaturation(),
                owner.getExp(),
                owner.getLevel(),
                contents,
                armor,
                offhand,
                effects,
                nearbyStates
        );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        captureBlockIfInsideAnchor(event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        captureBlockIfInsideAnchor(event.getBlock());
    }

    private void captureBlockIfInsideAnchor(Block block) {
        Location loc = block.getLocation();

        for (TimeAnchor anchor : activeAnchors.values()) {
            if (!anchor.origin.getWorld().equals(loc.getWorld())) {
                continue;
            }

            if (loc.distanceSquared(anchor.origin) <= REWIND_RADIUS_SQ) {
                anchor.modifiedBlocks.putIfAbsent(
                        loc,
                        block.getBlockData().clone()
                );
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickupGhostItem(EntityPickupItemEvent event) {
        if (event.getItem().getPersistentDataContainer().has(
                ghostItemKey,
                PersistentDataType.BYTE
        )) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFatalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }

        if (player.getHealth() - event.getFinalDamage() > 0.0) {
            return;
        }

        UUID uuid = player.getUniqueId();

        GenjutsuState genjutsu = activeGenjutsu.get(uuid);

        if (genjutsu != null) {
            event.setCancelled(true);
            activeGenjutsu.remove(uuid);

            triggerGenjutsuStructureAndBehindWarp(
                    player,
                    genjutsu,
                    event
            );

            return;
        }

        TimeAnchor anchor = activeAnchors.get(uuid);

        if (anchor != null) {
            event.setCancelled(true);
            activeAnchors.remove(uuid);
            rewindTime(player, anchor);
        }
    }

    private void cleanupGhostItems(List<Item> ghostDrops) {
        for (Item ghost : ghostDrops) {
            if (ghost.isValid()) {
                ghost.remove();
            }
        }
    }

    private List<Item> spawnRealStackGhostDrops(
            Player player,
            Location spot
    ) {
        List<Item> spawned = new ArrayList<>();
        World world = spot.getWorld();

        if (world == null) {
            return spawned;
        }

        for (ItemStack armorPiece : player.getInventory().getArmorContents()) {
            if (armorPiece != null
                    && armorPiece.getType() != Material.AIR) {

                spawned.add(
                        dropGhostEntity(world, spot, armorPiece)
                );
            }
        }

        ItemStack offhand = player.getInventory().getItemInOffHand();

        if (offhand.getType() != Material.AIR) {
            spawned.add(
                    dropGhostEntity(world, spot, offhand)
            );
        }

        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() != Material.AIR) {
                spawned.add(
                        dropGhostEntity(world, spot, item)
                );
            }
        }

        return spawned;
    }

    private Item dropGhostEntity(
            World world,
            Location spot,
            ItemStack stack
    ) {
        Item ghost = world.dropItem(
                spot.clone().add(0, 0.35, 0),
                stack
        );

        ghost.setVelocity(new Vector(0, 0.08, 0));
        ghost.setCanPlayerPickup(false);
        ghost.setCanMobPickup(false);
        ghost.setPickupDelay(Short.MAX_VALUE);

        ghost.getPersistentDataContainer().set(
                ghostItemKey,
                PersistentDataType.BYTE,
                (byte) 1
        );

        return ghost;
    }

    private void rewindTime(Player player, TimeAnchor anchor) {
        World world = anchor.origin.getWorld();

        if (world == null) {
            return;
        }

        for (Entity entity : world.getEntities()) {
            if (entity instanceof Item
                    && entity.getLocation().distanceSquared(anchor.origin)
                    <= REWIND_RADIUS_SQ) {

                entity.remove();
            }
        }

        for (Map.Entry<Location, BlockData> entry
                : anchor.modifiedBlocks.entrySet()) {

            entry.getKey().getBlock().setBlockData(
                    entry.getValue(),
                    false
            );
        }

        for (Map.Entry<UUID, NearbyPlayerState> entry
                : anchor.nearbyPlayers.entrySet()) {

            Player other = Bukkit.getPlayer(entry.getKey());

            if (other != null
                    && other.isOnline()
                    && other.getWorld().equals(world)) {

                NearbyPlayerState state = entry.getValue();

                other.teleport(state.location);
                other.setVelocity(state.velocity);

                double maxHp = resolveMaxHealth(other);

                other.setHealth(
                        Math.min(maxHp, Math.max(1.0, state.health))
                );

                other.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.BLINDNESS,
                                20,
                                0,
                                false,
                                false,
                                false
                        )
                );
            }
        }

        player.setFireTicks(0);
        player.setFallDistance(0);
        player.setVelocity(new Vector(0, 0, 0));
        player.teleport(anchor.origin);

        player.getInventory().setContents(
                cloneSlots(anchor.contents)
        );

        player.getInventory().setArmorContents(
                cloneSlots(anchor.armor)
        );

        player.getInventory().setItemInOffHand(
                cloneSingle(anchor.offhand)
        );

        player.updateInventory();

        double maxHp = resolveMaxHealth(player);

        player.setHealth(
                Math.min(maxHp, Math.max(2.0, anchor.health))
        );

        player.setFoodLevel(anchor.foodLevel);
        player.setSaturation(anchor.saturation);
        player.setExp(anchor.exp);
        player.setLevel(anchor.level);

        for (PotionEffect active
                : List.copyOf(player.getActivePotionEffects())) {

            player.removePotionEffect(active.getType());
        }

        for (PotionEffect saved : anchor.effects) {
            player.addPotionEffect(saved);
        }

        for (Player viewer : world.getPlayers()) {
            if (viewer.getLocation().distanceSquared(anchor.origin)
                    <= (REWIND_RADIUS + 14.0) * (REWIND_RADIUS + 14.0)) {

                viewer.playSound(
                        anchor.origin,
                        org.bukkit.Sound.BLOCK_RESPAWN_ANCHOR_DEPLETE,
                        1.2f,
                        0.7f
                );

                viewer.playSound(
                        anchor.origin,
                        org.bukkit.Sound.ENTITY_ENDERMAN_TELEPORT,
                        1.0f,
                        0.6f
                );
            }
        }

        Location burstLoc = anchor.origin.clone().add(0.0, 1.0, 0.0);

        world.spawnParticle(
                Particle.REVERSE_PORTAL,
                burstLoc,
                180,
                4.5,
                2.0,
                4.5,
                0.08
        );

        world.spawnParticle(
                Particle.END_ROD,
                burstLoc,
                55,
                2.5,
                1.5,
                2.5,
                0.05
        );

        player.sendMessage("§5Time rewound.");
    }

    // =========================================================================
    // PLAYER QUIT AND AURA TASKS
    // =========================================================================

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();

        activeAnchors.remove(uuid);
        activeGenjutsu.remove(uuid);
        boogieTargets.remove(uuid);
        lastSummonedBots.remove(uuid);

        clearBalHalo(uuid);

        BukkitRunnable barrage = activeBalBarrages.remove(uuid);

        if (barrage != null) {
            barrage.cancel();
        }

        // Demonification intentionally remains registered by UUID.
        // The bot can resume its automation when it reconnects.
    }

    private void startAuraTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                activeAnchors.entrySet().removeIf(entry -> {
                    Player player = Bukkit.getPlayer(entry.getKey());

                    if (player == null || !player.isOnline()) {
                        return true;
                    }

                    Location auraLoc = player.getLocation()
                            .add(0.0, 1.0, 0.0);

                    player.getWorld().spawnParticle(
                            Particle.REVERSE_PORTAL,
                            auraLoc,
                            8,
                            0.45,
                            0.5,
                            0.45,
                            0.02
                    );

                    return false;
                });

                activeGenjutsu.entrySet().removeIf(entry -> {
                    Player player = Bukkit.getPlayer(entry.getKey());

                    if (player == null || !player.isOnline()) {
                        return true;
                    }

                    Location auraLoc = player.getLocation()
                            .add(0.0, 1.0, 0.0);

                    player.getWorld().spawnParticle(
                            Particle.WITCH,
                            auraLoc,
                            5,
                            0.45,
                            0.5,
                            0.45,
                            0.02
                    );

                    return false;
                });
            }
        }.runTaskTimer(this, 10L, 10L);
    }

    // =========================================================================
    // HELPERS AND DATA CLASSES
    // =========================================================================

    private double resolveMaxHealth(LivingEntity entity) {
        AttributeInstance attr = entity.getAttribute(Attribute.MAX_HEALTH);

        return attr != null ? attr.getValue() : 20.0;
    }

    private ItemStack[] cloneSlots(ItemStack[] slots) {
        ItemStack[] copy = new ItemStack[slots.length];

        for (int i = 0; i < slots.length; i++) {
            copy[i] = cloneSingle(slots[i]);
        }

        return copy;
    }

    private ItemStack cloneSingle(ItemStack item) {
        return item != null
                ? item.clone()
                : new ItemStack(Material.AIR);
    }

    private record GenjutsuState(UUID ownerId, Location origin) {
    }

    private record NearbyPlayerState(
            Location location,
            double health,
            Vector velocity
    ) {
    }

    private static final class TimeAnchor {
        final UUID ownerId;
        final Location origin;
        final double health;
        final int foodLevel;
        final float saturation;
        final float exp;
        final int level;
        final ItemStack[] contents;
        final ItemStack[] armor;
        final ItemStack offhand;
        final List<PotionEffect> effects;
        final Map<UUID, NearbyPlayerState> nearbyPlayers;
        final Map<Location, BlockData> modifiedBlocks = new HashMap<>();

        TimeAnchor(
                UUID ownerId,
                Location origin,
                double health,
                int foodLevel,
                float saturation,
                float exp,
                int level,
                ItemStack[] contents,
                ItemStack[] armor,
                ItemStack offhand,
                List<PotionEffect> effects,
                Map<UUID, NearbyPlayerState> nearbyPlayers
        ) {
            this.ownerId = ownerId;
            this.origin = origin;
            this.health = health;
            this.foodLevel = foodLevel;
            this.saturation = saturation;
            this.exp = exp;
            this.level = level;
            this.contents = contents;
            this.armor = armor;
            this.offhand = offhand;
            this.effects = effects;
            this.nearbyPlayers = nearbyPlayers;
        }
    }
}
