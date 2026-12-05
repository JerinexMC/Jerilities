package com.jerinex.basebot;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class GenjutsuListener implements Listener {
    private final JavaPlugin plugin;
    private final NamespacedKey ghostItemKey;
    private final Set<UUID> genjutsuActive = new HashSet<>();

    public GenjutsuListener(JavaPlugin plugin) {
        this.plugin = plugin;
        this.ghostItemKey = new NamespacedKey(plugin, "genjutsu_ghost_item");
    }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (!player.isOp()) return;

        String msg = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (msg.equalsIgnoreCase("GEN")) {
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(plugin, () -> {
                UUID id = player.getUniqueId();
                if (genjutsuActive.contains(id)) {
                    genjutsuActive.remove(id);
                    player.sendMessage("§5[Genjutsu] §7Deactivated.");
                } else {
                    genjutsuActive.add(id);
                    player.sendMessage("§5[Genjutsu] §dActive §7— lethal hits trigger fake drops & backstab TP.");
                    player.playSound(player.getLocation(), Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1f, 0.7f);
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLethalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        if (!genjutsuActive.contains(victim.getUniqueId())) return;

        if (victim.getHealth() - event.getFinalDamage() > 0) return;

        // Prevent real death so inventory/armor/shield stay intact
        event.setCancelled(true);
        victim.setHealth(Math.min(victim.getMaxHealth(), 20.0));
        victim.setFireTicks(0);

        Location deathSpot = victim.getLocation().clone();
        spawnGhostDrops(victim, deathSpot);

        LivingEntity attacker = findAttacker(event);
        if (attacker != null && attacker.isValid()) {
            Location behind = attacker.getLocation().clone();
            Vector backDir = attacker.getLocation().getDirection().setY(0);
            if (backDir.lengthSquared() < 0.0001) {
                backDir = new Vector(0, 0, -1);
            } else {
                backDir.normalize().multiply(-1.5);
            }
            behind.add(backDir);
            behind.setY(attacker.getLocation().getY());

            Vector toAttacker = attacker.getLocation().toVector().subtract(behind.toVector());
            float yaw = (float) Math.toDegrees(Math.atan2(-toAttacker.getX(), toAttacker.getZ()));
            behind.setYaw(yaw);
            behind.setPitch(0f);

            victim.teleport(behind);
            victim.playSound(behind, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.3f);
            attacker.getWorld().playSound(attacker.getLocation(), Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1.1f);
        }
    }

    private LivingEntity findAttacker(EntityDamageEvent event) {
        if (event instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof LivingEntity living) return living;
            if (damager instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof LivingEntity shooter) {
                return shooter;
            }
        }
        if (victimLastDamagerNullSafe(event.getEntity()) instanceof LivingEntity living) {
            return living;
        }
        return null;
    }

    private Entity victimLastDamagerNullSafe(Entity entity) {
        if (entity instanceof LivingEntity living && living.getLastDamageCause() instanceof EntityDamageByEntityEvent sub) {
            return sub.getDamager();
        }
        return null;
    }

    private void spawnGhostDrops(Player victim, Location loc) {
        List<ItemStack> visualItems = new ArrayList<>();
        for (ItemStack item : victim.getInventory().getContents()) {
            if (item != null && item.getType() != Material.AIR) {
                visualItems.add(item.clone());
            }
        }
        for (ItemStack armor : victim.getInventory().getArmorContents()) {
            if (armor != null && armor.getType() != Material.AIR) {
                visualItems.add(armor.clone());
            }
        }
        ItemStack offhand = victim.getInventory().getItemInOffHand();
        if (offhand != null && offhand.getType() != Material.AIR) {
            visualItems.add(offhand.clone());
        }

        List<Item> spawned = new ArrayList<>();
        int count = 0;
        for (ItemStack stack : visualItems) {
            if (count++ >= 24) break; // Cap visual entities to prevent lag spikes
            Item drop = loc.getWorld().dropItemNaturally(loc, stack);
            drop.setPickupDelay(Integer.MAX_VALUE);
            drop.getPersistentDataContainer().set(ghostItemKey, PersistentDataType.BYTE, (byte) 1);
            spawned.add(drop);
        }

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Item item : spawned) {
                if (item.isValid()) item.remove();
            }
        }, 60L); // Vanishes after 3 seconds
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGhostPickup(EntityPickupItemEvent event) {
        if (event.getItem().getPersistentDataContainer().has(ghostItemKey, PersistentDataType.BYTE)) {
            event.setCancelled(true);
        }
    }
}
