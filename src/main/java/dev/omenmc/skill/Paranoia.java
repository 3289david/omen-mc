package dev.omenmc.skill;

import dev.omenmc.Effects;
import dev.omenmc.OmenPlugin;
import dev.omenmc.States;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Paranoia: a wide wave of darkness that blinds every enemy it passes through. */
public final class Paranoia implements Listener {
    private static final Component VEIL = Component.text("", NamedTextColor.WHITE)
            .font(Key.key("omen", "overlay"));

    private static final class Wave {
        UUID caster;
        Location position;
        Vector step;
        double travelled;
        ItemDisplay hand;
        final Set<UUID> hit = new HashSet<>();
    }

    /** The caster's view of a blinded target: an outline that shows through walls. */
    private static final class Mark {
        UUID caster;
        UUID target;
        long endsAt;
        BlockDisplay outline;
    }

    private static final SoundCategory[] MUTED = {SoundCategory.MUSIC, SoundCategory.RECORDS,
            SoundCategory.WEATHER, SoundCategory.BLOCKS, SoundCategory.HOSTILE, SoundCategory.NEUTRAL,
            SoundCategory.PLAYERS, SoundCategory.AMBIENT, SoundCategory.VOICE};

    private final OmenPlugin plugin;
    private final List<Mark> marks = new ArrayList<>();
    private final List<Wave> waves = new ArrayList<>();
    /** Blinded entity to the tick the effect ends. */
    private final Map<UUID, Long> blinded = new HashMap<>();
    private final Set<UUID> packLoaded = new HashSet<>();

    public Paranoia(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    public void cast(Player player) {
        Location start = player.getEyeLocation().subtract(0, 0.25, 0);
        Vector direction = start.getDirection().normalize();
        Wave wave = new Wave();
        wave.caster = player.getUniqueId();
        wave.position = start.clone().add(direction);
        wave.step = direction.multiply(Math.max(0.2, plugin.getConfig().getDouble("paranoia.speed")));
        // The orb's eye sits on the model's +X side. Item displays are drawn turned
        // half way round, so that side ends up at -X before this rotation.
        Quaternionf facing = new Quaternionf().rotationTo(new Vector3f(-1, 0, 0),
                new Vector3f((float) direction.getX(), (float) direction.getY(), (float) direction.getZ()));
        wave.hand = plugin.effects().model(Effects.upright(wave.position), Effects.PARANOIA_MODEL, 0.8f, facing, null);
        wave.hand.setTeleportDuration(1);
        waves.add(wave);
        Effects.sound(start, "entity.warden.sonic_charge", 1.2f, 1.6f);
        Effects.sound(start, "entity.vex.charge", 1.2f, 0.5f);
    }

    public void tick() {
        long now = States.now();
        double range = plugin.getConfig().getDouble("paranoia.range");
        double radius = plugin.getConfig().getDouble("paranoia.radius");
        boolean throughWalls = plugin.getConfig().getBoolean("paranoia.through-walls");

        Iterator<Wave> iterator = waves.iterator();
        while (iterator.hasNext()) {
            Wave wave = iterator.next();
            Player caster = Bukkit.getPlayer(wave.caster);
            double length = wave.step.length();
            Location from = wave.position.clone();
            Location to = from.clone().add(wave.step);
            boolean blocked = !throughWalls && from.getWorld().rayTraceBlocks(from, wave.step.clone().normalize(),
                    length, FluidCollisionMode.NEVER, true) != null;
            if (caster == null || blocked || wave.travelled >= range || !to.isChunkLoaded()) {
                plugin.effects().remove(wave.hand);
                iterator.remove();
                continue;
            }
            hit(caster, wave, from, to, radius);
            draw(from, wave.step, radius);
            wave.position = to;
            wave.travelled += length;
            if (wave.hand.isValid()) wave.hand.teleport(Effects.upright(to));
        }

        followMarks(now);
        deafen(now);
        blinded.values().removeIf(end -> end <= now);
        if (now % 10 == 0) {
            for (UUID id : blinded.keySet()) {
                if (Bukkit.getEntity(id) instanceof LivingEntity entity) {
                    Effects.particle(Particle.SMOKE, entity.getEyeLocation(), 8, 0.2, 0.01);
                }
            }
        }
    }

    private void hit(Player caster, Wave wave, Location from, Location to, double radius) {
        Location middle = from.clone().add(to).multiply(0.5);
        double reach = radius + from.distance(to);
        for (Entity entity : middle.getWorld().getNearbyEntities(middle, reach, reach, reach)) {
            if (!(entity instanceof LivingEntity target) || wave.hit.contains(target.getUniqueId())) continue;
            BoundingBox grown = target.getBoundingBox().expand(radius);
            boolean crossed = grown.contains(from.toVector())
                    || grown.rayTrace(from.toVector(), wave.step.clone().normalize(), from.distance(to)) != null;
            if (!crossed || !affects(caster, target)) continue;
            wave.hit.add(target.getUniqueId());
            blind(target);
            if (plugin.getConfig().getBoolean("paranoia.show-hits")) mark(caster, target);
        }
    }

    /** As in Valorant the wave also catches teammates, unless configured otherwise. */
    private boolean affects(Player caster, LivingEntity target) {
        return plugin.getConfig().getBoolean("paranoia.affects-allies")
                ? plugin.targets().canAffect(caster, target)
                : plugin.targets().isEnemy(caster, target);
    }

    /**
     * A server cannot mute a client, so sounds are stopped as fast as they start.
     * The master category is left alone for the heartbeat.
     */
    private void deafen(long now) {
        if (!plugin.getConfig().getBoolean("paranoia.deafen")) return;
        for (UUID id : blinded.keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) continue;
            for (SoundCategory category : MUTED) player.stopSound(category);
            if (now % 15 == 0) heartbeat(player);
        }
    }

    private static void heartbeat(Player player) {
        player.playSound(player.getLocation(), "minecraft:entity.warden.heartbeat", SoundCategory.MASTER, 1f, 1.2f);
    }

    private void blind(LivingEntity target) {
        int duration = Math.max(1, plugin.ticks("paranoia.duration"));
        target.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, duration, 0, false, false, true));
        target.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, duration, 0, false, false, false));
        blinded.put(target.getUniqueId(), States.now() + duration);
        if (target instanceof Mob mob) {
            mob.setTarget(null);
            mob.getPathfinder().stopPathfinding();
        }
        if (target instanceof Player player) {
            if (showsOverlay(player)) {
                long fade = 10;
                player.showTitle(Title.title(VEIL, Component.empty(), Title.Times.times(Duration.ofMillis(100),
                        Duration.ofMillis(Math.max(0, duration - fade) * 50), Duration.ofMillis(fade * 50))));
            }
            heartbeat(player);
        }
    }

    /** Marks a blinded target for the caster only: an outline, no text. */
    private void mark(Player caster, LivingEntity target) {
        caster.playSound(caster.getLocation(), "minecraft:entity.arrow.hit_player", 1f, 0.6f);

        UUID casterId = caster.getUniqueId();
        removeMarks(mark -> mark.caster.equals(casterId) && mark.target.equals(target.getUniqueId()));
        Mark mark = new Mark();
        mark.caster = casterId;
        mark.target = target.getUniqueId();
        mark.endsAt = blinded.get(target.getUniqueId());
        BoundingBox body = target.getBoundingBox();
        mark.outline = plugin.effects().outline(target.getLocation(), Material.PURPLE_STAINED_GLASS,
                (float) body.getWidthX() + 0.1f, (float) body.getHeight() + 0.1f, Effects.VIOLET, caster);
        marks.add(mark);
    }

    private void followMarks(long now) {
        removeMarks(mark -> {
            if (now >= mark.endsAt || Bukkit.getPlayer(mark.caster) == null) return true;
            if (!(Bukkit.getEntity(mark.target) instanceof LivingEntity target) || target.isDead()
                    || !target.getWorld().equals(mark.outline.getWorld())) {
                return true;
            }
            mark.outline.teleport(Effects.upright(target.getLocation()));
            return false;
        });
    }

    private void removeMarks(Predicate<Mark> condition) {
        marks.removeIf(mark -> {
            if (!condition.test(mark)) return false;
            plugin.effects().remove(mark.outline);
            return true;
        });
    }

    private boolean showsOverlay(Player player) {
        return switch (plugin.getConfig().getString("paranoia.screen-overlay", "always")) {
            case "never" -> false;
            case "auto" -> packLoaded.contains(player.getUniqueId());
            default -> true;
        };
    }

    private void draw(Location from, Vector step, double radius) {
        Vector forward = step.clone().normalize();
        Vector side = forward.getCrossProduct(new Vector(0, 1, 0));
        if (side.lengthSquared() < 1e-4) side = new Vector(1, 0, 0);
        side.normalize();
        Vector up = side.getCrossProduct(forward).normalize();
        for (double part = 0; part < 1; part += 0.5) {
            Location centre = from.clone().add(step.clone().multiply(part));
            for (int i = 0; i < 14; i++) {
                double angle = Math.random() * Math.PI * 2;
                double distance = Math.sqrt(Math.random()) * radius;
                Location at = centre.clone()
                        .add(side.clone().multiply(Math.cos(angle) * distance))
                        .add(up.clone().multiply(Math.sin(angle) * distance * 0.75));
                Effects.dust(at, i % 4 == 0 ? Effects.VIOLET : Effects.SHADOW, 2.4f, 1, 0.05);
                if (i % 5 == 0) Effects.particle(Particle.SMOKE, at, 2, 0.15, 0.02);
            }
        }
    }

    public boolean isBlinded(Player player) {
        return blinded.containsKey(player.getUniqueId());
    }

    public void clear(Player player) {
        UUID id = player.getUniqueId();
        removeMarks(mark -> mark.caster.equals(id) || mark.target.equals(id));
        if (blinded.remove(id) != null) player.clearTitle();
    }

    /** Blinded mobs cannot pick a new target. */
    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        if (event.getTarget() != null && blinded.containsKey(event.getEntity().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        if (event.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED) {
            packLoaded.add(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        packLoaded.remove(event.getPlayer().getUniqueId());
    }

    public void shutdown() {
        waves.forEach(wave -> plugin.effects().remove(wave.hand));
        waves.clear();
        removeMarks(mark -> true);
        blinded.clear();
    }
}
