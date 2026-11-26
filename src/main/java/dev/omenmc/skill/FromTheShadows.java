package dev.omenmc.skill;

import dev.omenmc.Effects;
import dev.omenmc.OmenPlugin;
import dev.omenmc.SafeSpot;
import dev.omenmc.States;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.ItemDisplay;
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
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * From the Shadows: Omen appears at the destination as a shade. If an enemy hits
 * the shade before the channel ends, Omen is pulled back to where they started.
 */
public final class FromTheShadows implements Listener {
    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.HAND, EquipmentSlot.OFF_HAND};

    private static final class Shade {
        Location origin;
        Location destination;
        long startedAt;
        long endsAt;
        BossBar bar;
        ItemDisplay hand;
        PotionEffect previousInvisibility;
        PotionEffect previousNightVision;
    }

    private final OmenPlugin plugin;
    private final NamespacedKey originKey;
    private final Map<UUID, Shade> shades = new HashMap<>();
    /** Players whose destination chunk is still loading. */
    private final Set<UUID> pending = new HashSet<>();
    private boolean moving;

    public FromTheShadows(OmenPlugin plugin) {
        this.plugin = plugin;
        originKey = new NamespacedKey(plugin, "shadow_origin");
    }

    public boolean isShadow(Player player) {
        return shades.containsKey(player.getUniqueId());
    }

    /** Tries to travel to a column of the player's world; y may be null for "the surface". */
    public void request(Player player, double x, Double y, double z) {
        if (isShadow(player) || pending.contains(player.getUniqueId()) || !plugin.skills().mayUse(player)) return;
        if (plugin.states().ultRemaining(player) > 0) {
            plugin.skills().deny(player, "궁극기 재사용 대기 중입니다");
            return;
        }
        World world = player.getWorld();
        Location target = new Location(world, x, y == null ? player.getLocation().getY() : y, z);
        if (!Double.isFinite(x) || !Double.isFinite(z) || !world.getWorldBorder().isInside(target)) {
            plugin.skills().deny(player, "월드 밖으로는 이동할 수 없습니다");
            return;
        }
        double limit = plugin.getConfig().getDouble("from-the-shadows.max-distance");
        double dx = x - player.getLocation().getX();
        double dz = z - player.getLocation().getZ();
        if (limit > 0 && dx * dx + dz * dz > limit * limit) {
            plugin.skills().deny(player, "최대 거리 " + (int) limit + "블록을 넘었습니다");
            return;
        }
        int blockX = target.getBlockX();
        int blockZ = target.getBlockZ();
        boolean generate = plugin.getConfig().getBoolean("from-the-shadows.allow-ungenerated");
        pending.add(player.getUniqueId());
        plugin.hud().flash(player, "그림자 속을 탐색하는 중...");
        world.getChunkAtAsync(blockX >> 4, blockZ >> 4, generate).whenComplete((chunk, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!pending.remove(player.getUniqueId())) return;
                    if (!player.isOnline() || !player.getWorld().equals(world) || !plugin.skills().mayUse(player)) return;
                    if (error != null || chunk == null) {
                        plugin.skills().deny(player, "아직 탐색되지 않은 지역입니다");
                        return;
                    }
                    Location spot = landing(world, blockX, y, blockZ);
                    if (spot == null) {
                        plugin.skills().deny(player, "안전하게 설 자리가 없습니다");
                    } else if (plugin.states().ultRemaining(player) == 0) {
                        begin(player, spot);
                    }
                }));
    }

    private Location landing(World world, int x, Double y, int z) {
        if (y != null) return SafeSpot.below(world, x, y + 1, z, 64);
        // the nether has a bedrock roof, so start under it
        double from = world.getEnvironment() == World.Environment.NETHER
                ? 120
                : world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING) + 2;
        return SafeSpot.below(world, x, from, z, 128);
    }

    private void begin(Player player, Location destination) {
        plugin.skills().cancelAim(player);
        plugin.step().abort(player);
        player.leaveVehicle();
        Location origin = player.getLocation();
        destination.setYaw(origin.getYaw());
        destination.setPitch(origin.getPitch());

        Shade shade = new Shade();
        shade.origin = origin;
        shade.destination = destination;
        shade.startedAt = States.now();
        int channel = Math.max(1, plugin.ticks("from-the-shadows.channel"));
        shade.endsAt = shade.startedAt + channel;
        if (!teleport(player, destination)) {
            plugin.skills().deny(player, "이동할 수 없습니다");
            return;
        }
        plugin.states().startUltCooldown(player);
        // remembered on the player so a crash cannot strand the shade
        player.getPersistentDataContainer().set(originKey, PersistentDataType.STRING, serialize(origin));
        shade.previousInvisibility = player.getPotionEffect(PotionEffectType.INVISIBILITY);
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, channel + 40, 0, false, false, true));
        // brightens the surroundings so the shade can scout; long enough not to flicker
        shade.previousNightVision = player.getPotionEffect(PotionEffectType.NIGHT_VISION);
        player.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, channel + 220, 0, false, false, false));
        shade.hand = plugin.effects().gauntlet(destination.clone().add(0, 2.8, 0), 0.7f, null);
        shade.bar = BossBar.bossBar(Component.text("그림자 습격", NamedTextColor.LIGHT_PURPLE), 0f,
                BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
        player.showBossBar(shade.bar);
        shades.put(player.getUniqueId(), shade);
        hideEquipment(player);

        Effects.shadowBurst(origin);
        Effects.shadowBurst(destination);
        // both ends announce the ultimate far and wide
        Effects.sound(origin, "entity.wither.spawn", 3f, 1.6f);
        Effects.sound(destination, "entity.wither.spawn", 5f, 1.6f);
        player.sendMessage(Component.text("X 를 다시 누르면 취소합니다.", NamedTextColor.GRAY));
    }

    public void tick() {
        long now = States.now();
        for (UUID id : new ArrayList<>(shades.keySet())) {
            Player player = Bukkit.getPlayer(id);
            Shade shade = shades.get(id);
            if (player == null) continue;
            if (now >= shade.endsAt) {
                finish(player);
                continue;
            }
            float progress = (now - shade.startedAt) / (float) (shade.endsAt - shade.startedAt);
            shade.bar.progress(Math.max(0, Math.min(1, progress)));
            Effects.spin(shade.hand, shade.destination.clone().add(0, 2.8, 0), now);
            if (now % 2 == 0) {
                silhouette(player.getLocation(), now);
                hideEquipment(player);
            }
            if (now % 20 == 0) Effects.sound(shade.destination, "block.respawn_anchor.ambient", 2f, 0.5f);
        }
    }

    /** A human-shaped cloud, so that enemies can find and shoot the shade. */
    private void silhouette(Location feet, long now) {
        double yaw = Math.toRadians(feet.getYaw());
        Vector right = new Vector(Math.cos(yaw), 0, Math.sin(yaw));
        for (double h = 0.1; h < 1.9; h += 0.18) {
            double width = h < 0.75 ? 0.14 : h < 1.4 ? 0.3 : 0.18;
            for (int side = -1; side <= 1; side++) {
                Location at = feet.clone().add(right.clone().multiply(side * width)).add(0, h, 0);
                Effects.dust(at, h > 1.5 && side == 0 ? Effects.VIOLET : Effects.SHADOW, 1.1f, 1, 0.04);
            }
        }
        Effects.particle(Particle.SMOKE, feet.clone().add(0, 0.2, 0), 6, 0.35, 0.01);
        for (int i = 0; i < 3; i++) {
            double angle = now / 4.0 + i * Math.PI * 2 / 3;
            Effects.particle(Particle.REVERSE_PORTAL,
                    feet.clone().add(Math.cos(angle) * 0.9, (now % 20) / 10.0, Math.sin(angle) * 0.9), 2, 0.02, 0);
        }
    }

    private void hideEquipment(Player player) {
        Map<EquipmentSlot, ItemStack> nothing = new EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : SLOTS) nothing.put(slot, ItemStack.empty());
        for (Player viewer : player.getTrackedBy()) viewer.sendEquipmentChange(player, nothing);
    }

    private void showEquipment(Player player) {
        Map<EquipmentSlot, ItemStack> worn = new EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : SLOTS) worn.put(slot, player.getInventory().getItem(slot));
        for (Player viewer : player.getTrackedBy()) viewer.sendEquipmentChange(player, worn);
    }

    private void finish(Player player) {
        Location here = player.getLocation();
        end(player);
        Effects.shadowBurst(here);
        Effects.sound(here, "entity.enderman.teleport", 2f, 0.5f);
    }

    /** Interrupts the channel and returns the player to where they started. */
    public void cancel(Player player, String reason) {
        pending.remove(player.getUniqueId());
        Shade shade = shades.get(player.getUniqueId());
        if (shade == null) return;
        Effects.shadowBurst(player.getLocation());
        Effects.sound(player.getLocation(), "block.glass.break", 2f, 0.5f);
        end(player);
        teleport(player, shade.origin);
        player.setFallDistance(0);
        Effects.shadowBurst(shade.origin);
        if (plugin.getConfig().getBoolean("from-the-shadows.refund-on-cancel")) {
            plugin.states().of(player).ultReadyAt = 0;
        }
        if (reason != null) plugin.hud().flash(player, reason);
    }

    /** Leaves the shadow form wherever the player currently is. */
    public void end(Player player) {
        Shade shade = shades.remove(player.getUniqueId());
        if (shade == null) return;
        player.hideBossBar(shade.bar);
        plugin.effects().remove(shade.hand);
        player.removePotionEffect(PotionEffectType.INVISIBILITY);
        if (shade.previousInvisibility != null) player.addPotionEffect(shade.previousInvisibility);
        player.removePotionEffect(PotionEffectType.NIGHT_VISION);
        if (shade.previousNightVision != null) player.addPotionEffect(shade.previousNightVision);
        player.getPersistentDataContainer().remove(originKey);
        showEquipment(player);
    }

    /** Sends home a player who was still a shade when the server stopped unexpectedly. */
    public void recover(Player player) {
        String stored = player.getPersistentDataContainer().get(originKey, PersistentDataType.STRING);
        if (stored == null || isShadow(player)) return;
        player.getPersistentDataContainer().remove(originKey);
        player.removePotionEffect(PotionEffectType.INVISIBILITY);
        player.removePotionEffect(PotionEffectType.NIGHT_VISION);
        String[] parts = stored.split(";");
        World world = Bukkit.getWorld(UUID.fromString(parts[0]));
        if (world == null) return;
        teleport(player, new Location(world, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                Double.parseDouble(parts[3]), Float.parseFloat(parts[4]), Float.parseFloat(parts[5])));
    }

    private static String serialize(Location at) {
        return at.getWorld().getUID() + ";" + at.getX() + ";" + at.getY() + ";" + at.getZ() + ";"
                + at.getYaw() + ";" + at.getPitch();
    }

    private boolean teleport(Player player, Location to) {
        moving = true;
        try {
            boolean moved = player.teleport(to);
            if (moved) player.setVelocity(new Vector());
            return moved;
        } finally {
            moving = false;
        }
    }

    public void shutdown() {
        for (UUID id : new ArrayList<>(shades.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) cancel(player, null);
        }
        pending.clear();
    }

    // ---------------------------------------------------------------- rules of the shadow form

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event instanceof EntityDamageByEntityEvent attack && attacker(attack) instanceof Player source
                && isShadow(source)) {
            event.setCancelled(true);
            return;
        }
        if (!(event.getEntity() instanceof Player player) || !isShadow(player)) return;
        switch (event.getCause()) {
            case KILL, VOID, WORLD_BORDER -> {
                return;
            }
            default -> event.setCancelled(true);
        }
        if (event instanceof EntityDamageByEntityEvent attack) {
            if (attacker(attack) instanceof Player source && !plugin.targets().isEnemy(source, player)) return;
            // teleporting inside the damage event is unsafe, so do it right after
            Bukkit.getScheduler().runTask(plugin, () -> cancel(player, "공격받아 그림자 이동이 취소되었습니다"));
        }
    }

    private static Object attacker(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof LivingEntity shooter) {
            return shooter;
        }
        return event.getDamager();
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!isShadow(event.getPlayer()) || !event.hasChangedPosition()) return;
        Location stay = event.getFrom().clone();
        stay.setYaw(event.getTo().getYaw());
        stay.setPitch(event.getTo().getPitch());
        event.setTo(stay);
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (moving || !isShadow(event.getPlayer())) return;
        switch (event.getCause()) {
            case ENDER_PEARL, CONSUMABLE_EFFECT -> event.setCancelled(true);
            // someone else moved the player: stop channeling where they land
            case COMMAND, PLUGIN, SPECTATE -> end(event.getPlayer());
            default -> {
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        if (event.getTarget() instanceof Player player && isShadow(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (!isShadow(event.getPlayer())) return;
        event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (isShadow(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (isShadow(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (isShadow(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (isShadow(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && isShadow(player)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && isShadow(player)) event.setCancelled(true);
    }
}
