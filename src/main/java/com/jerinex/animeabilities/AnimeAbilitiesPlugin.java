package com.jerinex.animeabilities;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerChatEvent;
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
    private static final double SKY_HEIGHT_OFFSET = 45.0;
    private static final long SKY_HOLD_TICKS = 100L; // 5 seconds
    private static final double BEHIND_ENEMY_DISTANCE = 10.0;

    private final Map<UUID, TimeAnchor> activeAnchors = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, GenjutsuState> activeGenjutsu = new HashMap<>();
    private final Map<UUID, BukkitRunnable> activeSkyHolds = new HashMap<>();
    private final NamespacedKey ghostItemKey = new NamespacedKey(this, "genjutsu_ghost_item");

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        registerTabCompleter("timereverse");
        registerTabCompleter("forcechat");
        registerTabCompleter("forcecmd");
        registerTabCompleter("forcegen");
        startAuraTask();
        getLogger().info("AnimeAbilities enabled for Paper 1.21.11.");
    }

    private void registerTabCompleter(String cmdName) {
        if (getCommand(cmdName) != null) {
            getCommand(cmdName).setTabCompleter(this);
        }
    }

    @Override
    public void onDisable() {
        activeAnchors.clear();
        cooldowns.clear();
        activeGenjutsu.clear();
        for (BukkitRunnable task : activeSkyHolds.values()) {
            task.cancel();
        }
        activeSkyHolds.clear();
    }

    private void activateGenjutsuFor(Player player) {
        UUID uuid = player.getUniqueId();
        GenjutsuState state = new GenjutsuState(uuid, player.getLocation().clone());
        activeGenjutsu.put(uuid, state);

        player.sendMessage("§5§l[GENJUTSU] §dIllusion active for §e" + GENJUTSU_DURATION_SECONDS
                + "s§d! §fFatal hits spawn ghost items, lift you to the sky for §e5s§f, then drop you §e10 blocks §fbehind your killer.");
        player.playSound(player.getLocation(), Sound.ENTITY_ILLUSIONER_CAST_SPELL, 1.3f, 0.85f);
        player.playSound(player.getLocation(), Sound.ENTITY_PHANTOM_AMBIENT, 1.0f, 0.7f);
        player.getWorld().spawnParticle(Particle.WITCH, player.getLocation().add(0, 1.0, 0), 45, 0.7, 1.0, 0.7, 0.05);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (activeGenjutsu.get(uuid) == state) {
                activeGenjutsu.remove(uuid);
                Player online = Bukkit.getPlayer(uuid);
                if (online != null && online.isOnline()) {
                    online.sendMessage("§7[GENJUTSU] Your illusion faded.");
                }
            }
        }, GENJUTSU_DURATION_SECONDS * 20L);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerChat(PlayerChatEvent event) {
        if (!event.getMessage().trim().equalsIgnoreCase("GEN")) {
            return;
        }

        Player player = event.getPlayer();
        if (!player.isOp()) {
            return;
        }

        event.setCancelled(true);
        activateGenjutsuFor(player);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase();

        if (cmd.equals("forcechat")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cYou must be OP to use /forcechat.");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("§cUsage: /forcechat <player> <message>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer or bot '" + args[0] + "' is not online.");
                return true;
            }
            String message = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            target.chat(message);
            sender.sendMessage("§aForced §e" + target.getName() + " §ato chat: §f" + message);
            return true;
        }

        if (cmd.equals("forcecmd")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cYou must be OP to use /forcecmd.");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("§cUsage: /forcecmd <player> <command without slash>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer or bot '" + args[0] + "' is not online.");
                return true;
            }
            String rawCommand = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            if (rawCommand.startsWith("/")) {
                rawCommand = rawCommand.substring(1);
            }
            boolean ran = target.performCommand(rawCommand);
            sender.sendMessage("§aForced §e" + target.getName() + " §ato run command: §f/" + rawCommand
                    + (ran ? " §7(executed)" : " §c(command returned false)"));
            return true;
        }

        if (cmd.equals("forcegen")) {
            if (!hasAdminAccess(sender)) {
                sender.sendMessage("§cYou must be OP to use /forcegen.");
                return true;
            }
            if (args.length < 1) {
                sender.sendMessage("§cUsage: /forcegen <player>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null || !target.isOnline()) {
                sender.sendMessage("§cPlayer or bot '" + args[0] + "' is not online.");
                return true;
            }
            activateGenjutsuFor(target);
            sender.sendMessage("§5Activated Genjutsu for §d" + target.getName() + "§5.");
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
            if (activeAnchors.remove(player.getUniqueId()) != null) {
                player.sendMessage("§7[TIME REVERSE] Cancelled your active 20-block anchor.");
            } else {
                player.sendMessage("§7[TIME REVERSE] You don't have an active anchor.");
            }
            return true;
        }

        UUID uuid = player.getUniqueId();
        if (activeAnchors.containsKey(uuid)) {
            player.sendMessage("§d§l[TIME REVERSE] §fYour 20-block anchor is already active!");
            return true;
        }

        long now = System.currentTimeMillis();
        Long cooldownEnd = cooldowns.get(uuid);
        if (cooldownEnd != null && now < cooldownEnd) {
            long remaining = Math.max(1L, (cooldownEnd - now + 999L) / 1000L);
            player.sendMessage("§c[TIME REVERSE] §fOn cooldown for §e" + remaining + "s§f.");
            return true;
        }

        TimeAnchor anchor = createAnchor(player);
        activeAnchors.put(uuid, anchor);
        cooldowns.put(uuid, now + (COOLDOWN_SECONDS * 1000L));

        player.sendMessage("§5§l[TIME REVERSE] §d20-block anchor locked! §fDying within §e"
                + LOOP_DURATION_SECONDS + "s §freverts you and the area.");
        player.playSound(player.getLocation(), Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, 1.0f, 1.25f);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (activeAnchors.get(uuid) == anchor) {
                activeAnchors.remove(uuid);
                Player online = Bukkit.getPlayer(uuid);
                if (online != null && online.isOnline()) {
                    online.sendMessage("§7[TIME REVERSE] Your time anchor expired.");
                }
            }
        }, LOOP_DURATION_SECONDS * 20L);

        return true;
    }

    private boolean hasAdminAccess(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("animeabilities.admin");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String cmd = command.getName().toLowerCase();
        if (cmd.equals("timereverse") && args.length == 1) {
            return List.of("cancel");
        }
        if ((cmd.equals("forcechat") || cmd.equals("forcecmd") || cmd.equals("forcegen")) && args.length == 1) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        return List.of();
    }

    private TimeAnchor createAnchor(Player owner) {
        Location origin = owner.getLocation().clone();
        World world = origin.getWorld();

        ItemStack[] contents = cloneSlots(owner.getInventory().getContents());
        ItemStack[] armor = cloneSlots(owner.getInventory().getArmorContents());
        ItemStack offhand = cloneSingle(owner.getInventory().getItemInOffHand());

        List<PotionEffect> effects = owner.getActivePotionEffects().stream()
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
                if (other.getUniqueId().equals(owner.getUniqueId())) continue;
                if (other.getLocation().distanceSquared(origin) <= REWIND_RADIUS_SQ) {
                    nearbyStates.put(other.getUniqueId(), new NearbyPlayerState(
                            other.getLocation().clone(),
                            other.getHealth(),
                            other.getVelocity().clone()
                    ));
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
            if (!anchor.origin.getWorld().equals(loc.getWorld())) continue;
            if (loc.distanceSquared(anchor.origin) <= REWIND_RADIUS_SQ) {
                anchor.modifiedBlocks.putIfAbsent(loc, block.getBlockData().clone());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickupGhostItem(EntityPickupItemEvent event) {
        if (event.getItem().getPersistentDataContainer().has(ghostItemKey, PersistentDataType.BYTE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFatalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;

        if (activeSkyHolds.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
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
            triggerGenjutsuSkyAndBehindWarp(player, genjutsu, event);
            return;
        }

        TimeAnchor anchor = activeAnchors.get(uuid);
        if (anchor != null) {
            event.setCancelled(true);
            activeAnchors.remove(uuid);
            rewindTime(player, anchor);
        }
    }

    private void triggerGenjutsuSkyAndBehindWarp(Player player, GenjutsuState genjutsu, EntityDamageEvent damageEvent) {
        Location deathSpot = player.getLocation().clone();
        World world = deathSpot.getWorld();
        if (world == null) return;

        List<Item> ghostDrops = spawnRealStackGhostDrops(player, deathSpot);

        LivingEntity attacker = null;
        if (damageEvent instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof LivingEntity living) {
                attacker = living;
            } else if (damager instanceof Projectile proj && proj.getShooter() instanceof LivingEntity shooter) {
                attacker = shooter;
            }
        }
        final LivingEntity targetAttacker = attacker;

        player.setFireTicks(0);
        player.setFallDistance(0);
        player.setVelocity(new Vector(0, 0, 0));
        double maxHp = resolveMaxHealth(player);
        player.setHealth(Math.min(maxHp, Math.max(12.0, maxHp * 0.85)));
        player.updateInventory();

        Location skySpot = deathSpot.clone().add(0.0, SKY_HEIGHT_OFFSET, 0.0);
        player.teleport(skySpot);
        player.setVelocity(new Vector(0, 0, 0));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, (int) SKY_HOLD_TICKS + 20, 1, false, false, false));

        world.spawnParticle(Particle.SMOKE, deathSpot.clone().add(0, 1, 0), 50, 0.5, 0.7, 0.5, 0.03);
        world.playSound(deathSpot, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1.4f, 0.9f);
        player.sendMessage("§5§l[GENJUTSU] §dLifted high above for §e5s§d... §fpreparing to strike from behind!");

        BukkitRunnable existingTask = activeSkyHolds.remove(player.getUniqueId());
        if (existingTask != null) {
            existingTask.cancel();
        }

        BukkitRunnable holdTask = new BukkitRunnable() {
            long elapsedTicks = 0L;

            @Override
            public void run() {
                if (!player.isOnline() || player.isDead()) {
                    cleanupGhostItems(ghostDrops);
                    activeSkyHolds.remove(player.getUniqueId());
                    cancel();
                    return;
                }

                if (elapsedTicks < SKY_HOLD_TICKS) {
                    player.setFallDistance(0);
                    player.setVelocity(new Vector(0, 0, 0));
                    Location lockLoc = skySpot.clone();
                    lockLoc.setYaw(player.getLocation().getYaw());
                    lockLoc.setPitch(player.getLocation().getPitch());
                    player.teleport(lockLoc);
                    player.getWorld().spawnParticle(Particle.PORTAL, lockLoc.clone().add(0, 1, 0), 14, 0.5, 0.6, 0.5, 0.06);
                    elapsedTicks += 5L;
                    return;
                }

                activeSkyHolds.remove(player.getUniqueId());
                cancel();

                Location finalDestination;
                if (targetAttacker != null && targetAttacker.isValid() && targetAttacker.getWorld().equals(world)) {
                    Vector backDir = targetAttacker.getLocation().getDirection().clone();
                    backDir.setY(0);
                    if (backDir.lengthSquared() < 0.0001) {
                        backDir = new Vector(0, 0, -1);
                    } else {
                        backDir.normalize();
                    }

                    Location candidate = targetAttacker.getLocation().clone().subtract(backDir.multiply(BEHIND_ENEMY_DISTANCE));
                    candidate.setY(targetAttacker.getLocation().getY());

                    if (candidate.getBlock().getType().isSolid() || candidate.clone().add(0, 1, 0).getBlock().getType().isSolid()) {
                        int highestY = world.getHighestBlockYAt(candidate) + 1;
                        candidate.setY(Math.max(candidate.getY(), highestY));
                    }

                    Vector lookAtTarget = targetAttacker.getLocation().toVector().subtract(candidate.toVector());
                    candidate.setDirection(lookAtTarget);
                    finalDestination = candidate;

                    if (targetAttacker instanceof Player killerPlayer && killerPlayer.isOnline()) {
                        killerPlayer.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 25, 0, false, false, false));
                        killerPlayer.sendMessage("§5§l[GENJUTSU] §d" + player.getName() + " §fappeared §e10 blocks §fbehind you!");
                    }
                } else {
                    finalDestination = genjutsu.origin.clone();
                }

                player.setFallDistance(0);
                player.setVelocity(new Vector(0, 0, 0));
                player.teleport(finalDestination);
                world.spawnParticle(Particle.PORTAL, finalDestination.clone().add(0, 1, 0), 80, 0.7, 1.0, 0.7, 0.09);
                player.playSound(finalDestination, Sound.ENTITY_ENDERMAN_TELEPORT, 1.3f, 0.8f);
                player.sendMessage("§5§l[GENJUTSU] §dWarped 10 blocks behind with full gear!");

                Bukkit.getScheduler().runTaskLater(AnimeAbilitiesPlugin.this, () -> cleanupGhostItems(ghostDrops), 40L);
            }
        };

        activeSkyHolds.put(player.getUniqueId(), holdTask);
        holdTask.runTaskTimer(this, 0L, 5L);
    }

    private void cleanupGhostItems(List<Item> ghostDrops) {
        for (Item ghost : ghostDrops) {
            if (ghost.isValid()) {
                ghost.remove();
            }
        }
    }

    private List<Item> spawnRealStackGhostDrops(Player player, Location spot) {
        List<Item> spawned = new ArrayList<>();
        World world = spot.getWorld();
        if (world == null) return spawned;

        for (ItemStack armorPiece : player.getInventory().getArmorContents()) {
            if (armorPiece != null && armorPiece.getType() != Material.AIR) {
                spawned.add(dropGhostEntity(world, spot, armorPiece));
            }
        }

        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (offhand.getType() != Material.AIR) {
            spawned.add(dropGhostEntity(world, spot, offhand));
        }

        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() != Material.AIR) {
                spawned.add(dropGhostEntity(world, spot, item));
            }
        }

        return spawned;
    }

    private Item dropGhostEntity(World world, Location spot, ItemStack stack) {
        Item ghost = world.dropItem(spot.clone().add(0, 0.35, 0), stack);
        ghost.setVelocity(new Vector(0, 0.08, 0));
        ghost.setCanPlayerPickup(false);
        ghost.setCanMobPickup(false);
        ghost.setPickupDelay(Short.MAX_VALUE);
        ghost.getPersistentDataContainer().set(ghostItemKey, PersistentDataType.BYTE, (byte) 1);
        return ghost;
    }

    private void rewindTime(Player player, TimeAnchor anchor) {
        World world = anchor.origin.getWorld();
        if (world == null) return;

        for (Entity entity : world.getEntities()) {
            if (entity instanceof Item && entity.getLocation().distanceSquared(anchor.origin) <= REWIND_RADIUS_SQ) {
                entity.remove();
            }
        }

        for (Map.Entry<Location, BlockData> entry : anchor.modifiedBlocks.entrySet()) {
            entry.getKey().getBlock().setBlockData(entry.getValue(), false);
        }

        for (Map.Entry<UUID, NearbyPlayerState> entry : anchor.nearbyPlayers.entrySet()) {
            Player other = Bukkit.getPlayer(entry.getKey());
            if (other != null && other.isOnline() && other.getWorld().equals(world)) {
                NearbyPlayerState state = entry.getValue();
                other.teleport(state.location);
                other.setVelocity(state.velocity);
                double maxHp = resolveMaxHealth(other);
                other.setHealth(Math.min(maxHp, Math.max(1.0, state.health)));
                other.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 25, 0, false, false, false));
                other.sendMessage("§d§l[TIME REVERSE] §fTime rewound around §d" + player.getName() + "§f!");
            }
        }

        player.setFireTicks(0);
        player.setFallDistance(0);
        player.setVelocity(new Vector(0, 0, 0));
        player.teleport(anchor.origin);

        player.getInventory().setContents(cloneSlots(anchor.contents));
        player.getInventory().setArmorContents(cloneSlots(anchor.armor));
        player.getInventory().setItemInOffHand(cloneSingle(anchor.offhand));
        player.updateInventory();

        double maxHp = resolveMaxHealth(player);
        player.setHealth(Math.min(maxHp, Math.max(2.0, anchor.health)));
        player.setFoodLevel(anchor.foodLevel);
        player.setSaturation(anchor.saturation);
        player.setExp(anchor.exp);
        player.setLevel(anchor.level);

        for (PotionEffect active : List.copyOf(player.getActivePotionEffects())) {
            player.removePotionEffect(active.getType());
        }
        for (PotionEffect saved : anchor.effects) {
            player.addPotionEffect(saved);
        }

        for (Player viewer : world.getPlayers()) {
            if (viewer.getLocation().distanceSquared(anchor.origin) <= (REWIND_RADIUS + 14.0) * (REWIND_RADIUS + 14.0)) {
                viewer.playSound(anchor.origin, Sound.BLOCK_RESPAWN_ANCHOR_DEPLETE, 1.2f, 0.7f);
                viewer.playSound(anchor.origin, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.6f);
            }
        }

        Location burstLoc = anchor.origin.clone().add(0.0, 1.0, 0.0);
        world.spawnParticle(Particle.REVERSE_PORTAL, burstLoc, 200, 4.5, 2.0, 4.5, 0.08);
        world.spawnParticle(Particle.END_ROD, burstLoc, 65, 2.5, 1.5, 2.5, 0.05);

        player.sendMessage("§5§l[TIME REVERSE] §dRewound! §fYou and the 20-block zone returned to your anchor.");
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        activeAnchors.remove(uuid);
        activeGenjutsu.remove(uuid);
        BukkitRunnable task = activeSkyHolds.remove(uuid);
        if (task != null) {
            task.cancel();
        }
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
                    Location auraLoc = player.getLocation().add(0.0, 1.0, 0.0);
                    player.getWorld().spawnParticle(Particle.REVERSE_PORTAL, auraLoc, 10, 0.45, 0.5, 0.45, 0.02);
                    return false;
                });

                activeGenjutsu.entrySet().removeIf(entry -> {
                    Player player = Bukkit.getPlayer(entry.getKey());
                    if (player == null || !player.isOnline()) {
                        return true;
                    }
                    Location auraLoc = player.getLocation().add(0.0, 1.0, 0.0);
                    player.getWorld().spawnParticle(Particle.WITCH, auraLoc, 6, 0.45, 0.5, 0.45, 0.02);
                    return false;
                });
            }
        }.runTaskTimer(this, 10L, 10L);
    }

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
        return item != null ? item.clone() : new ItemStack(Material.AIR);
    }

    private record GenjutsuState(UUID ownerId, Location origin) {
    }

    private record NearbyPlayerState(Location location, double health, Vector velocity) {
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

        TimeAnchor(UUID ownerId, Location origin, double health, int foodLevel, float saturation,
                   float exp, int level, ItemStack[] contents, ItemStack[] armor, ItemStack offhand,
                   List<PotionEffect> effects, Map<UUID, NearbyPlayerState> nearbyPlayers) {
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
