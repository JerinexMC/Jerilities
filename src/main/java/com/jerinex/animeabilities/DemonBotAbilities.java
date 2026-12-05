
package com.jerinex.animeabilities;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class DemonBotAbilities implements Listener {

    private static final double RANGE = 15.0;
    private static final double RANGE_SQUARED = RANGE * RANGE;
    private static final double NEAR_DEATH_HEALTH = 10.0;
    private static final double GEN_HEALTH = 6.0;

    private final AnimeAbilitiesPlugin plugin;
    private final Map<UUID, BotState> bots = new HashMap<>();

    private BukkitRunnable task;

    public DemonBotAbilities(AnimeAbilitiesPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);

        task = new BukkitRunnable() {
            @Override
            public void run() {
                for (UUID uuid : bots.keySet().toArray(new UUID[0])) {
                    Player bot = Bukkit.getPlayer(uuid);
                    BotState state = bots.get(uuid);

                    if (state == null || bot == null || !bot.isOnline() || bot.isDead()) {
                        continue;
                    }

                    checkAutomaticAbilities(bot, state);
                }
            }
        };

        task.runTaskTimer(plugin, 20L, 10L);
    }

    public void shutdown() {
        if (task != null) {
            task.cancel();
        }
        bots.clear();
    }

    public boolean demonify(Player player) {
        if (bots.containsKey(player.getUniqueId())) {
            return false;
        }

        BotState state = new BotState();
        state.nextAm = System.currentTimeMillis() + randomAmDelay();
        bots.put(player.getUniqueId(), state);

        player.sendMessage("§4§lDEMONIFIED §cYour automatic abilities are now active.");
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0f, 0.8f);
        player.getWorld().spawnParticle(
                Particle.SOUL,
                player.getLocation().add(0, 1, 0),
                35, 0.6, 0.8, 0.6, 0.04
        );

        return true;
    }

    public boolean isDemonified(Player player) {
        return bots.containsKey(player.getUniqueId());
    }

    private void checkAutomaticAbilities(Player bot, BotState state) {
        long now = System.currentTimeMillis();

        Player nearby = findNearestOpponent(bot);

        boolean nearDeath = bot.getHealth() <= NEAR_DEATH_HEALTH;

        // AL: mace in an opponent's inventory OR bot is near death.
        if (now >= state.alCooldown && (nearDeath || nearbyHasMaceInInventory(bot))) {
            state.alCooldown = now + randomBetween(10_000L, 20_000L);
            sendTrigger(bot, "AL");
        }

        // HA: opponent is actively holding a mace OR bot is near death.
        if (now >= state.haCooldown && (nearDeath || nearbyHoldingMace(bot))) {
            state.haCooldown = now + 9_000L;
            sendTrigger(bot, "HA");
        }

        // BAL: opponent is holding a golden apple.
        if (nearby != null && now >= state.balCooldown && isHoldingGoldenApple(nearby)) {
            state.balCooldown = now + 25_000L;
            sendTrigger(bot, "BAL");
        }

        // GEN: 50% chance when the bot reaches 3 hearts or less.
        if (bot.getHealth() <= GEN_HEALTH && now >= state.genCooldown) {
            state.genCooldown = now + 30_000L;

            if (ThreadLocalRandom.current().nextBoolean()) {
                sendTrigger(bot, "GEN");
            }
        }

        // AM: random interval between 1 and 5 minutes.
        if (now >= state.nextAm) {
            state.nextAm = now + randomAmDelay();
            sendTrigger(bot, "AM");
        }
    }

    private void sendTrigger(Player bot, String trigger) {
        if (bot.isOnline() && !bot.isDead()) {
            bot.chat(trigger);
        }
    }

    private long randomBetween(long min, long max) {
        return ThreadLocalRandom.current().nextLong(min, max + 1L);
    }

    private long randomAmDelay() {
        return randomBetween(60_000L, 300_000L);
    }

    private Player findNearestOpponent(Player bot) {
        Player nearest = null;
        double nearestDistance = RANGE_SQUARED;

        for (Player other : bot.getWorld().getPlayers()) {
            if (other.getUniqueId().equals(bot.getUniqueId())) continue;
            if (other.isDead() || !other.isOnline()) continue;

            double distance = bot.getLocation().distanceSquared(other.getLocation());

            if (distance <= nearestDistance) {
                nearestDistance = distance;
                nearest = other;
            }
        }

        return nearest;
    }

    private boolean nearbyHasMaceInInventory(Player bot) {
        for (Player other : bot.getWorld().getPlayers()) {
            if (other.getUniqueId().equals(bot.getUniqueId()) || other.isDead()) continue;
            if (bot.getLocation().distanceSquared(other.getLocation()) > RANGE_SQUARED) continue;

            for (ItemStack item : other.getInventory().getContents()) {
                if (item != null && item.getType() == Material.MACE) {
                    return true;
                }
            }

            if (other.getInventory().getItemInOffHand().getType() == Material.MACE) {
                return true;
            }
        }

        return false;
    }

    private boolean nearbyHoldingMace(Player bot) {
        for (Player other : bot.getWorld().getPlayers()) {
            if (other.getUniqueId().equals(bot.getUniqueId()) || other.isDead()) continue;
            if (bot.getLocation().distanceSquared(other.getLocation()) > RANGE_SQUARED) continue;

            if (other.getInventory().getItemInMainHand().getType() == Material.MACE
                    || other.getInventory().getItemInOffHand().getType() == Material.MACE) {
                return true;
            }
        }

        return false;
    }

    private boolean isHoldingGoldenApple(Player player) {
        Material main = player.getInventory().getItemInMainHand().getType();
        Material off = player.getInventory().getItemInOffHand().getType();

        return main == Material.GOLDEN_APPLE
                || main == Material.ENCHANTED_GOLDEN_APPLE
                || off == Material.GOLDEN_APPLE
                || off == Material.ENCHANTED_GOLDEN_APPLE;
    }

    // Called by the main plugin's chat listener.
    public boolean handleAbilityChat(Player player, String message) {
        BotState state = bots.get(player.getUniqueId());
        if (state == null) return false;

        String trigger = message.trim();

        if (trigger.equalsIgnoreCase("AL")) {
            activateAL(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("HA")) {
            activateHA(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("FO")) {
            activateFO(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("Shibaku Tensei")) {
            activateShibakuTensei(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("AM")) {
            activateAM(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("BAL")) {
            plugin.activateBotBal(player);
            return true;
        }

        if (trigger.equalsIgnoreCase("GEN")) {
            plugin.activateBotGenjutsu(player);
            return true;
        }

        return false;
    }

    // FO and Shibaku Tensei each activate once when the helmet breaks.
    @EventHandler
    public void onHelmetBreak(PlayerItemBreakEvent event) {
        Player player = event.getPlayer();
        BotState state = bots.get(player.getUniqueId());

        if (state == null) return;

        Material broken = event.getBrokenItem().getType();
        if (!broken.name().endsWith("_HELMET")) return;

        if (!state.foUsed) {
            state.foUsed = true;
            Bukkit.getScheduler().runTask(plugin, () -> sendTrigger(player, "FO"));
        }

        if (!state.shibakuUsed) {
            state.shibakuUsed = true;
            Bukkit.getScheduler().runTaskLater(
                    plugin,
                    () -> sendTrigger(player, "Shibaku Tensei"),
                    2L
            );
        }
    }

    // AL: damaging shockwave that pushes nearby enemies away.
    private void activateAL(Player bot) {
        World world = bot.getWorld();
        Location center = bot.getLocation();

        world.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.55f);
        world.spawnParticle(Particle.EXPLOSION, center.clone().add(0, 1, 0), 3, 1, 0.5, 1, 0);
        world.spawnParticle(Particle.SONIC_BOOM, center.clone().add(0, 1, 0), 1, 0, 0, 0, 0);

        for (Player target : nearbyPlayers(bot, 8.0)) {
            Vector push = target.getLocation().toVector()
                    .subtract(center.toVector()).normalize().multiply(2.0);
            push.setY(0.75);

            target.setVelocity(push);
            target.damage(6.0, bot);
        }
    }

    // HA: temporary defensive barrier.
    private void activateHA(Player bot) {
        bot.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 100, 2));
        bot.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 160, 2));

        Location loc = bot.getLocation();
        bot.getWorld().playSound(loc, Sound.ITEM_TOTEM_USE, 1.2f, 0.65f);
        bot.getWorld().spawnParticle(
                Particle.END_ROD,
                loc.clone().add(0, 1, 0),
                65, 1.0, 1.0, 1.0, 0.08
        );
    }

    // FO: flame burst around the bot.
    private void activateFO(Player bot) {
        Location center = bot.getLocation();
        World world = bot.getWorld();

        world.playSound(center, Sound.ITEM_FIRECHARGE_USE, 1.5f, 0.6f);
        world.spawnParticle(
                Particle.SOUL_FIRE_FLAME,
                center.clone().add(0, 1, 0),
                100, 2.5, 1.2, 2.5, 0.08
        );
        world.spawnParticle(
                Particle.FLAME,
                center.clone().add(0, 1, 0),
                130, 2.0, 1.0, 2.0, 0.08
        );

        for (Player target : nearbyPlayers(bot, 7.0)) {
            target.setFireTicks(Math.max(target.getFireTicks(), 80));
            target.damage(5.0, bot);
            Vector push = target.getLocation().toVector()
                    .subtract(center.toVector()).normalize().multiply(1.3);
            push.setY(0.5);
            target.setVelocity(push);
        }
    }

    // Shibaku Tensei: lift nearby enemies, then slam them down.
    private void activateShibakuTensei(Player bot) {
        Location center = bot.getLocation();
        World world = bot.getWorld();

        world.playSound(center, Sound.ENTITY_ENDER_DRAGON_GROWL, 1.5f, 0.55f);
        world.spawnParticle(
                Particle.REVERSE_PORTAL,
                center.clone().add(0, 2, 0),
                120, 3, 2, 3, 0.08
        );

        for (Player target : nearbyPlayers(bot, 12.0)) {
            target.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 45, 2));
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 65, 3));

            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!target.isOnline() || target.isDead()) return;

                target.setVelocity(new Vector(0, -1.7, 0));
                target.damage(7.0, bot);
                target.getWorld().spawnParticle(
                        Particle.CLOUD,
                        target.getLocation(),
                        25, 0.8, 0.3, 0.8, 0.05
                );
            }, 50L);
        }
    }

    // AM: a meteor-like strike on the closest opponent.
    private void activateAM(Player bot) {
        Player target = findNearestOpponent(bot);

        Location origin = bot.getLocation();
        World world = bot.getWorld();

        world.playSound(origin, Sound.ENTITY_WITHER_SPAWN, 1.4f, 0.5f);

        if (target == null) {
            world.spawnParticle(
                    Particle.FLAME,
                    origin.clone().add(0, 2, 0),
                    80, 1.5, 1.5, 1.5, 0.08
            );
            return;
        }

        Location impact = target.getLocation().clone();

        world.spawnParticle(
                Particle.SOUL_FIRE_FLAME,
                impact.clone().add(0, 8, 0),
                100, 1.2, 2.0, 1.2, 0.08
        );

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!target.isOnline() || target.isDead()) return;

            Location hit = target.getLocation();
            target.getWorld().strikeLightningEffect(hit);
            target.getWorld().spawnParticle(
                    Particle.EXPLOSION,
                    hit.clone().add(0, 1, 0),
                    4, 1, 0.5, 1, 0
            );
            target.damage(12.0, bot);
            target.setVelocity(new Vector(0, 1.2, 0));
        }, 35L);
    }

    private java.util.List<Player> nearbyPlayers(Player bot, double radius) {
        java.util.List<Player> result = new java.util.ArrayList<>();
        double maxDistance = radius * radius;

        for (Player target : bot.getWorld().getPlayers()) {
            if (target.getUniqueId().equals(bot.getUniqueId()) || target.isDead()) continue;

            if (bot.getLocation().distanceSquared(target.getLocation()) <= maxDistance) {
                result.add(target);
            }
        }

        return result;
    }

    private static final class BotState {
        long alCooldown;
        long haCooldown;
        long balCooldown;
        long genCooldown;
        long nextAm;

        boolean foUsed;
        boolean shibakuUsed;
    }
}
