package com.jerinex.animeabilities;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public class AnimeAbilitiesPlugin extends JavaPlugin implements Listener {

    private static final double RADIUS = 20.0;
    private static final double RADIUS_SQUARED = RADIUS * RADIUS;
    private static final int LOOP_DURATION_SECONDS = 25;

    private final Map<UUID, TimeSnapshot> activeLoops = new HashMap<>();

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        startAuraTask();
        getLogger().info("AnimeAbilities enabled (Time Reversal 20-block radius active).");
    }

    @Override
    public void onDisable() {
        activeLoops.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }

        if (activeLoops.containsKey(player.getUniqueId())) {
            player.sendMessage("§d§l[TIME REVERSE] §fYour 20-block time anchor is already active!");
            return true;
        }

        TimeSnapshot snapshot = captureSnapshot(player);
        activeLoops.put(player.getUniqueId(), snapshot);

        player.sendMessage("§5§l[TIME REVERSE] §dAnchor set! §fIf you die within §e" + LOOP_DURATION_SECONDS + "s§f, the last §e20 blocks §frewind.");
        player.playSound(org.bukkit.Sound.BLOCK_RESPAWN_ANCHOR_SET, 1.0f, 1.2f);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            TimeSnapshot current = activeLoops.get(player.getUniqueId());
            if (current == snapshot) {
                activeLoops.remove(player.getUniqueId());
                if (player.isOnline()) {
                    player.sendMessage("§7[TIME REVERSE] Your time anchor faded without triggering.");
                }
            }
        }, LOOP_DURATION_SECONDS * 20L);

        return true;
    }

    private TimeSnapshot captureSnapshot(Player owner) {
        Location anchor = owner.getLocation().clone();
        World world = anchor.getWorld();

        ItemStack[] contents = cloneItemArray(owner.getInventory().getContents());
        ItemStack[] armor = cloneItemArray(owner.getInventory().getArmorContents());
        ItemStack offhand = owner.getInventory().getItemInOffHand().clone();

        Collection<PotionEffect> effects = owner.getActivePotionEffects().stream()
                .map(pe -> new PotionEffect(pe.getType(), pe.getDuration(), pe.getAmplifier(), pe.isAmbient(), pe.hasParticles(), pe.hasIcon()))
                .toList();

        Map<UUID, PlayerState> nearbyPlayers = new HashMap<>();
        if (world != null) {
            for (Player other : world.getPlayers()) {
                if (other.getUniqueId().equals(owner.getUniqueId())) continue;
                if (other.getLocation().distanceSquared(anchor) <= RADIUS_SQUARED) {
                    nearbyPlayers.put(other.getUniqueId(), new PlayerState(
                            other.getLocation().clone(),
                            other.getHealth(),
                            other.getVelocity().clone()
                    ));
                }
            }
        }

        return new TimeSnapshot(
                owner.getUniqueId(),
                anchor,
                owner.getHealth(),
                owner.getFoodLevel(),
                owner.getSaturation(),
                owner.getExp(),
                owner.getLevel(),
                contents,
                armor,
                offhand,
                effects,
                nearbyPlayers
        );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        recordBlockChange(event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        recordBlockChange(event.getBlock());
    }

    private void recordBlockChange(Block block) {
        Location loc = block.getLocation();
        for (TimeSnapshot snapshot : activeLoops.values()) {
            if (!snapshot.anchor.getWorld().equals(loc.getWorld())) continue;
            if (loc.distanceSquared(snapshot.anchor) <= RADIUS_SQUARED) {
                snapshot.changedBlocks.putIfAbsent(loc, block.getBlockData().clone());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFatalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;

        TimeSnapshot snapshot = activeLoops.get(player.getUniqueId());
        if (snapshot == null) return;

        if (player.getHealth() - event.getFinalDamage() <= 0.0) {
            event.setCancelled(true);
            activeLoops.remove(player.getUniqueId());
            executeTimeRewind(player, snapshot);
        }
    }

    private void executeTimeRewind(Player player, TimeSnapshot snapshot) {
        World world = snapshot.anchor.getWorld();
        if (world == null) return;

        // 1. Clear dropped items inside 20-block radius to prevent duplication
        for (Entity entity : world.getEntities()) {
            if (entity instanceof Item && entity.getLocation().distanceSquared(snapshot.anchor) <= RADIUS_SQUARED) {
                entity.remove();
            }
        }

        // 2. Restore blocks modified inside the 20-block radius
        for (Map.Entry<Location, BlockData> entry : snapshot.changedBlocks.entrySet()) {
            Block targetBlock = entry.getKey().getBlock();
            targetBlock.setBlockData(entry.getValue(), false);
        }

        // 3. Rewind nearby players inside the 20-block radius
        for (Map.Entry<UUID, PlayerState> entry : snapshot.nearbyPlayers.entrySet()) {
            Player other = Bukkit.getPlayer(entry.getKey());
            if (other != null && other.isOnline() && other.getWorld().equals(world)) {
                PlayerState state = entry.getValue();
                other.teleport(state.location);
                double maxHp = getMaxHealth(other);
                other.setHealth(Math.min(maxHp, Math.max(1.0, state.health)));
                other.setVelocity(state.velocity);
                other.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 25, 0, false, false, false));
                other.sendMessage("§d§l[TIME REVERSE] §fTime rewound around " + player.getName() + "!");
            }
        }

        // 4. Restore owner state, inventory, armor, health, and position
        player.setFireTicks(0);
        player.setFallDistance(0);
        player.teleport(snapshot.anchor);

        player.getInventory().setContents(cloneItemArray(snapshot.contents));
        player.getInventory().setArmorContents(cloneItemArray(snapshot.armor));
        player.getInventory().setItemInOffHand(snapshot.offhand.clone());
        player.updateInventory();

        double maxHp = getMaxHealth(player);
        player.setHealth(Math.min(maxHp, Math.max(2.0, snapshot.health)));
        player.setFoodLevel(snapshot.foodLevel);
        player.setSaturation(snapshot.saturation);
        player.setExp(snapshot.exp);
        player.setLevel(snapshot.level);

        for (PotionEffect active : player.getActivePotionEffects()) {
            player.removePotionEffect(active.getType());
        }
        for (PotionEffect savedEffect : snapshot.effects) {
            player.addPotionEffect(savedEffect);
        }

        // 5. Play custom resource pack sound + vanilla fallback rewind audio & particles
        Sound customSound = Sound.sound(Key.key("animeabilities", "time_reverse"), Sound.Source.PLAYER, 1.5f, 1.0f);
        for (Player viewer : world.getPlayers()) {
            if (viewer.getLocation().distanceSquared(snapshot.anchor) <= (RADIUS + 12) * (RADIUS + 12)) {
                viewer.playSound(customSound, snapshot.anchor.getX(), snapshot.anchor.getY(), snapshot.anchor.getZ());
                viewer.playSound(org.bukkit.Sound.BLOCK_RESPAWN_ANCHOR_DEPLETE, 1.2f, 0.7f);
                viewer.playSound(org.bukkit.Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.6f);
            }
        }

        world.spawnParticle(Particle.REVERSE_PORTAL, snapshot.anchor.clone().add(0, 1, 0), 180, 4.0, 2.0, 4.0, 0.08);
        world.spawnParticle(Particle.END_ROD, snapshot.anchor.clone().add(0, 1, 0), 60, 2.5, 1.5, 2.5, 0.05);

        player.sendMessage("§5§l[TIME REVERSE] §dDeath prevented! §fYou and the 20-block zone rewound back in time.");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        activeLoops.remove(event.getPlayer().getUniqueId());
    }

    private void startAuraTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                Iterator> it = activeLoops.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, TimeSnapshot> entry = it.next();
                    Player player = Bukkit.getPlayer(entry.getKey());
                    if (player == null || !player.isOnline()) {
                        it.remove();
                        continue;
                    }
                    Location loc = player.getLocation().add(0, 1.0, 0);
                    player.getWorld().spawnParticle(Particle.REVERSE_PORTAL, loc, 8, 0.45, 0.5, 0.45, 0.02);
                }
            }
        }.runTaskTimer(this, 10L, 10L);
    }

    private double getMaxHealth(LivingEntity entity) {
        var attr = entity.getAttribute(Attribute.MAX_HEALTH);
        return attr != null ? attr.getValue() : 20.0;
    }

    private ItemStack[] cloneItemArray(ItemStack[] original) {
        ItemStack[] copy = new ItemStack[original.length];
        for (int i = 0; i < original.length; i++) {
            copy[i] = original[i] != null ? original[i].clone() : new ItemStack(Material.AIR);
        }
        return copy;
    }

    private record PlayerState(Location location, double health, org.bukkit.util.Vector velocity) {
    }

    private static class TimeSnapshot {
        final UUID ownerId;
        final Location anchor;
        final double health;
        final int foodLevel;
        final float saturation;
        final float exp;
        final int level;
        final ItemStack[] contents;
        final ItemStack[] armor;
        final ItemStack offhand;
        final Collection<PotionEffect> effects;
        final Map<UUID, PlayerState> nearbyPlayers;
        final Map<Location, BlockData> changedBlocks = new HashMap<>();

        TimeSnapshot(UUID ownerId, Location anchor, double health, int foodLevel, float saturation,
                     float exp, int level, ItemStack[] contents, ItemStack[] armor, ItemStack offhand,
                     Collection<PotionEffect> effects, Map<UUID, PlayerState> nearbyPlayers) {
            this.ownerId = ownerId;
            this.anchor = anchor;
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
