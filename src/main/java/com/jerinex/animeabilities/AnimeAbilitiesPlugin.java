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

    private final Map<UUID, TimeAnchor> activeAnchors = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, GenjutsuState> activeGenjutsu = new HashMap<>();
    private final NamespacedKey ghostItemKey = new NamespacedKey(this, "genjutsu_ghost_item");

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("timereverse") != null) {
            getCommand("timereverse").setTabCompleter(this);
        }
        startAuraTask();
        getLogger().info("AnimeAbilities enabled for Paper 1.21.11 (Time Reverse + OP Genjutsu).");
    }

    @Override
    public void onDisable() {
        activeAnchors.clear();
        cooldowns.clear();
        activeGenjutsu.clear();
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

        UUID uuid = player.getUniqueId();
        GenjutsuState state = new GenjutsuState(uuid, player.getLocation().clone(), player.getHealth());
        activeGenjutsu.put(uuid, state);

        player.sendMessage("§5§l[GENJUTSU] §dIllusion active for §e" + GENJUTSU_DURATION_SECONDS + "s§d! §fFatal hits spawn ghost drops and warp you behind your slayer.");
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

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use Time Reverse.");
            return true;
        }

        if (!command.getName().equalsIgnoreCase("timereverse")) {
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

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("timereverse") && args.length == 1) {
            return List.of("cancel");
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

        if (player.getHealth() - event.getFinalDamage() > 0.0) {
            return;
        }

        UUID uuid = player.getUniqueId();

        // 1. Check Genjutsu fake-death + ghost drop + behind-slayer teleport
        GenjutsuState genjutsu = activeGenjutsu.get(uuid);
        if (genjutsu != null) {
            event.setCancelled(true);
            activeGenjutsu.remove(uuid);
            triggerGenjutsuCounter(player, event);
            return;
        }

        // 2. Otherwise check 20-block Time Reverse anchor
        TimeAnchor anchor = activeAnchors.get(uuid);
        if (anchor != null) {
            event.setCancelled(true);
            activeAnchors.remove(uuid);
            rewindTime(player, anchor);
        }
    }

    private void triggerGenjutsuCounter(Player player, EntityDamageEvent damageEvent) {
        Location deathSpot = player.getLocation().clone();
        World world = deathSpot.getWorld();
        if (world == null) return;

        // Spawn visual ghost drops that cannot be picked up (real inventory stays safely on player)
        List<Item> ghostDrops = spawnGhostDrops(player, deathSpot);

        // Find who delivered the fatal strike, if an entity caused it
        LivingEntity attacker = null;
        if (damageEvent instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof LivingEntity living) {
                attacker = living;
            } else if (damager instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof LivingEntity shooter) {
                attacker = shooter;
            }
        }

        Location warpTarget;
        if (attacker != null && attacker.getWorld().equals(world)) {
            Vector behind = attacker.getLocation().getDirection().clone();
            behind.setY(0);
            if (behind.lengthSquared() < 0.0001) {
                behind = new Vector(0, 0, -1);
            } else {
                behind.normalize();
            }
            warpTarget = attacker.getLocation().clone().subtract(behind.multiply(1.5));
            warpTarget.setY(attacker.getLocation().getY());
            Vector toAttacker = attacker.getLocation().toVector().subtract(warpTarget.toVector());
            warpTarget.setDirection(toAttacker);

            if (attacker instanceof Player killerPlayer) {
                killerPlayer.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 25, 0, false, false, false));
                killerPlayer.sendMessage("§5§l[GENJUTSU] §d" + player.getName() + " §fvanished in an illusion behind you!");
            }
        } else {
            warpTarget = genjutsuFallbackLocation(player);
        }

        // Keep full inventory, armor, and offhand shield/items intact on the player
        player.setFireTicks(0);
        player.setFallDistance(0);
        player.setVelocity(new Vector(0, 0, 0));
        double maxHp = resolveMaxHealth(player);
        player.setHealth(Math.min(maxHp, Math.max(10.0, maxHp * 0.75)));
        player.updateInventory();

        world.spawnParticle(Particle.SMOKE, deathSpot.clone().add(0, 1, 0), 50, 0.6, 0.8, 0.6, 0.04);
        world.playSound(deathSpot, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1.4f, 0.9f);

        player.teleport(warpTarget);
        world.spawnParticle(Particle.PORTAL, warpTarget.clone().add(0, 1, 0), 65, 0.6, 1.0, 0.6, 0.08);
        player.playSound(warpTarget, Sound.ENTITY_ENDERMAN_TELEPORT, 1.2f, 0.8f);
        player.sendMessage("§5§l[GENJUTSU] §dDeath faked! §fGhost drops left behind while you warped in with full gear.");

        // Remove ghost items after 4 seconds
        Bukkit.getScheduler().runTaskLater(this, () -> {
            for (Item ghost : ghostDrops) {
                if (ghost.isValid()) {
                    ghost.remove();
                }
            }
        }, 80L);
    }

    private Location genjutsuFallbackLocation(Player player) {
        GenjutsuState state = activeGenjutsu.get(player.getUniqueId());
        if (state != null && state.origin.getWorld() != null && state.origin.getWorld().equals(player.getWorld())) {
            return state.origin.clone();
        }
        return player.getLocation().clone();
    }

    private List<Item> spawnGhostDrops(Player player, Location spot) {
        List<Item> spawned = new ArrayList<>();
        World world = spot.getWorld();
        if (world == null) return spawned;

        List<ItemStack> sampleItems = new ArrayList<>();
        for (ItemStack armorPiece : player.getInventory().getArmorContents()) {
            if (armorPiece != null && armorPiece.getType() != Material.AIR) {
                sampleItems.add(armorPiece.clone());
            }
        }
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (offhand != null && offhand.getType() != Material.AIR) {
            sampleItems.add(offhand.clone());
        }
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() != Material.AIR && sampleItems.size() < 12) {
                sampleItems.add(item.clone());
            }
        }

        for (ItemStack stack : sampleItems) {
            Item ghost = world.dropItemNaturally(spot.clone().add(0, 0.4, 0), stack);
            ghost.setCanPlayerPickup(false);
            ghost.setCanMobPickup(false);
            ghost.setPickupDelay(Short.MAX_VALUE);
            ghost.getPersistentDataContainer().set(ghostItemKey, PersistentDataType.BYTE, (byte) 1);
            spawned.add(ghost);
        }
        return spawned;
    }

    private void rewindTime(Player player, TimeAnchor anchor) {
        World world = anchor.origin.getWorld();
        if (world == null) return;

        // 1. Remove ground items in the 20-block radius to prevent item duplication
        for (Entity entity : world.getEntities()) {
            if (entity instanceof Item && entity.getLocation().distanceSquared(anchor.origin) <= REWIND_RADIUS_SQ) {
                entity.remove();
            }
        }

        // 2. Revert blocks broken/placed inside the 20-block radius
        for (Map.Entry<Location, BlockData> entry : anchor.modifiedBlocks.entrySet()) {
            entry.getKey().getBlock().setBlockData(entry.getValue(), false);
        }

        // 3. Rewind other players who were inside the 20-block radius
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

        // 4. Restore owner position, stats, potion effects, and inventory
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

        // 5. Play vanilla rewind audio + particles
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

    private record GenjutsuState(UUID ownerId, Location origin, double initialHealth) {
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
