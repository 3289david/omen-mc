package dev.omenmc.skill;

import dev.omenmc.Effects;
import dev.omenmc.OmenPlugin;
import dev.omenmc.Skill;
import dev.omenmc.States;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.util.RayTraceResult;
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
import java.util.concurrent.ThreadLocalRandom;

/** Dark Cover: sends an orb to the aimed point where it swells into an opaque sphere. */
public final class DarkCover implements Listener {
    private static final int TRAVEL = 12;
    private static final int GROW = 8;
    /** Diameter in blocks of the smoke model at scale 1. */
    private static final float MODEL_SIZE = 3f;
    private static final double MIN_DISTANCE = 2;
    private static final double REST_HEIGHT = 1.5;
    private static final Component PHASE_VEIL = Component.text("\uE003", NamedTextColor.WHITE)
            .font(Key.key("omen", "overlay"));
    /** Marker movement per click and per tick of a held button, in blocks. */
    private static final double STEP = 4;
    private static final double GLIDE = 0.8;

    private static final class Preview {
        BlockDisplay box;
        /** Green triangle, present while the smoke would fall to the ground. */
        TextDisplay arrow;
    }

    private static final class Smoke {
        Location centre;
        Location origin;
        double radius;
        long bornAt;
        long endsAt;
        ItemDisplay orb;
        ItemDisplay shell;
        boolean closing;
    }

    private final OmenPlugin plugin;
    private final List<Smoke> smokes = new ArrayList<>();
    private final Map<UUID, Preview> previews = new HashMap<>();
    /** Players currently seeing the phase tint. */
    private final Set<UUID> veiled = new HashSet<>();

    public DarkCover(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /** Called when the orb is equipped: the marker starts where the player looks. */
    public void equip(Player player) {
        States.State state = plugin.states().of(player);
        double range = plugin.getConfig().getDouble("dark-cover.range");
        RayTraceResult hit = player.rayTraceBlocks(range, FluidCollisionMode.NEVER);
        double seen = hit == null ? range / 2
                : hit.getHitPosition().distance(player.getEyeLocation().toVector());
        state.coverDistance = Math.max(MIN_DISTANCE, seen);
        state.coverPhased = true;
        state.rightHeldUntil = 0;
    }

    /** Left button: a click moves the marker a step, holding it on a block keeps it moving. */
    public void pushAway(Player player) {
        States.State state = plugin.states().of(player);
        boolean held = States.now() - state.lastSwingTick <= 2;
        state.lastSwingTick = States.now();
        move(state, held ? GLIDE : STEP);
    }

    /** Right button: the client repeats it while held, so keep gliding until it stops. */
    public void pullCloser(Player player) {
        plugin.states().of(player).rightHeldUntil = States.now() + 5;
    }

    private void move(States.State state, double amount) {
        double range = plugin.getConfig().getDouble("dark-cover.range");
        state.coverDistance = Math.max(MIN_DISTANCE, Math.min(range, state.coverDistance + amount));
    }

    public void toggleView(Player player) {
        States.State state = plugin.states().of(player);
        state.coverPhased = !state.coverPhased;
        player.playSound(player.getLocation(), "minecraft:block.beacon.power_select", 0.6f,
                state.coverPhased ? 1.8f : 1.2f);
    }

    /** Where a smoke ends up, and whether it drops to the ground to get there. */
    public record Placement(Location centre, boolean falls) {
    }

    /**
     * In the phased view the marker passes through walls; in the normal view it
     * stops at the first surface.
     */
    private Location marker(Player player) {
        States.State state = plugin.states().of(player);
        Location eye = player.getEyeLocation();
        Vector direction = eye.getDirection();
        if (!state.coverPhased) {
            RayTraceResult hit = player.getWorld().rayTraceBlocks(eye, direction, state.coverDistance,
                    FluidCollisionMode.NEVER, true);
            if (hit != null && hit.getHitBlockFace() != null) {
                return hit.getHitPosition().toLocation(player.getWorld())
                        .add(hit.getHitBlockFace().getDirection().multiply(0.1));
            }
        }
        return eye.add(direction.multiply(state.coverDistance));
    }

    /** A marker close to the ground drops onto it; a higher one stays in the air. */
    public Placement placement(Player player) {
        Location at = marker(player);
        double reach = plugin.getConfig().getDouble("dark-cover.fall-height");
        if (reach > 0 && at.getBlock().isPassable()) {
            RayTraceResult ground = at.getWorld().rayTraceBlocks(at, new Vector(0, -1, 0), reach,
                    FluidCollisionMode.NEVER, true);
            if (ground != null) {
                // lifted so that someone standing inside is fully covered
                Location centre = at.clone();
                centre.setY(ground.getHitPosition().getY() + REST_HEIGHT);
                return new Placement(centre, true);
            }
        }
        return new Placement(at, false);
    }

    public void cast(Player player) {
        States.State state = plugin.states().of(player);
        plugin.states().useCharge(state);
        Smoke smoke = new Smoke();
        smoke.centre = placement(player).centre();
        smoke.centre.setYaw(0);
        smoke.centre.setPitch(0);
        smoke.origin = player.getEyeLocation().subtract(0, 0.4, 0);
        smoke.radius = Math.max(1, plugin.getConfig().getDouble("dark-cover.radius"));
        smoke.bornAt = States.now();
        smoke.endsAt = smoke.bornAt + TRAVEL + plugin.ticks("dark-cover.duration");
        smoke.orb = plugin.effects().gauntlet(smoke.origin, 0.4f, null);
        smokes.add(smoke);
        Effects.sound(smoke.origin, "entity.evoker.cast_spell", 1f, 0.6f);
    }

    public void tick() {
        long now = States.now();
        Iterator<Smoke> iterator = smokes.iterator();
        while (iterator.hasNext()) {
            Smoke smoke = iterator.next();
            long age = now - smoke.bornAt;
            if (age <= TRAVEL) {
                Location at = smoke.origin.clone().add(smoke.centre.toVector()
                        .subtract(smoke.origin.toVector()).multiply(age / (double) TRAVEL));
                Effects.spin(smoke.orb, at, age * 4);
                Effects.dust(at, Effects.VIOLET, 1.8f, 8, 0.2);
                Effects.particle(Particle.LARGE_SMOKE, at, 3, 0.15, 0.01);
                continue;
            }
            if (smoke.orb != null) {
                plugin.effects().remove(smoke.orb);
                smoke.orb = null;
                open(smoke);
            }
            if (!smoke.closing && now >= smoke.endsAt) {
                smoke.closing = true;
                resize(smoke, 0.05f);
                Effects.sound(smoke.centre, "block.fire.extinguish", 0.8f, 0.5f);
            }
            if (now >= smoke.endsAt + GROW) {
                plugin.effects().remove(smoke.shell);
                iterator.remove();
                continue;
            }
            // two ticks after spawning the client can interpolate to full size
            if (age == TRAVEL + 3 && !smoke.closing) resize(smoke, fullScale(smoke));
            if (now % 4 == 0 && !smoke.closing) wisps(smoke);
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            States.State state = plugin.states().of(player);
            if (state.aiming != Skill.DARK_COVER) continue;
            if (now < state.rightHeldUntil) move(state, -GLIDE);
            if (now % 2 == 0) preview(player, now);
            if (now % 10 == 0) veil(player, state.coverPhased);
        }
        if (now % 10 == 0 && !smokes.isEmpty() && plugin.getConfig().getBoolean("dark-cover.blocks-mob-sight")) {
            loseSight();
        }
    }

    private float fullScale(Smoke smoke) {
        return (float) (smoke.radius * 2 / MODEL_SIZE);
    }

    private void open(Smoke smoke) {
        // The entity sits under the sphere so that its culling box covers all of it.
        float lift = (float) smoke.radius + 0.5f;
        Location base = smoke.centre.clone().subtract(0, lift, 0);
        if (!base.isChunkLoaded()) return;
        smoke.shell = plugin.effects().model(base, Effects.SMOKE_MODEL, 0.3f, new Quaternionf(), null);
        smoke.shell.setTransformation(Effects.transformation(new Vector3f(0, lift, 0), new Quaternionf(), 0.3f));
        smoke.shell.setDisplayWidth((float) smoke.radius * 2 + 1);
        smoke.shell.setDisplayHeight((float) smoke.radius * 2 + 1);
        Effects.sound(smoke.centre, "entity.wither.shoot", 0.6f, 0.5f);
        Effects.particle(Particle.LARGE_SMOKE, smoke.centre, 60, smoke.radius / 3, 0.08);
    }

    private void resize(Smoke smoke, float scale) {
        if (smoke.shell == null || !smoke.shell.isValid()) return;
        float lift = (float) smoke.radius + 0.5f;
        smoke.shell.setInterpolationDelay(0);
        smoke.shell.setInterpolationDuration(GROW);
        smoke.shell.setTransformation(Effects.transformation(new Vector3f(0, lift, 0), new Quaternionf(), scale));
    }

    private void wisps(Smoke smoke) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < 14; i++) {
            Vector direction = new Vector(random.nextGaussian(), random.nextGaussian(), random.nextGaussian())
                    .normalize().multiply(smoke.radius + 0.2);
            Location at = smoke.centre.clone().add(direction);
            Effects.dust(at, i % 5 == 0 ? Effects.VIOLET : Effects.SHADOW, 2.5f, 1, 0.1);
        }
    }

    /** Tints the screen while the phased view is on. Needs the resource pack. */
    private void veil(Player player, boolean phased) {
        if (plugin.getConfig().getString("paranoia.screen-overlay", "always").equals("never")
                || plugin.paranoia().isBlinded(player)) {
            return;
        }
        if (phased) {
            player.showTitle(Title.title(PHASE_VEIL, Component.empty(),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(900), Duration.ZERO)));
            veiled.add(player.getUniqueId());
        } else if (veiled.remove(player.getUniqueId())) {
            player.clearTitle();
        }
    }

    private void preview(Player player, long now) {
        Placement placement = placement(player);
        Location centre = placement.centre();
        double radius = plugin.getConfig().getDouble("dark-cover.radius");
        for (int i = 0; i < 28; i++) {
            double angle = Math.PI * 2 * i / 28 + now / 30.0;
            double a = Math.cos(angle) * radius;
            double b = Math.sin(angle) * radius;
            Effects.privateDust(player, centre.clone().add(a, 0, b), Effects.VIOLET, 1.2f);
            Effects.privateDust(player, centre.clone().add(a, b, 0), Effects.VIOLET, 1.2f);
            Effects.privateDust(player, centre.clone().add(0, a, b), Effects.VIOLET, 1.2f);
        }
        Location base = centre.clone().subtract(0, 0.5, 0);
        Preview marker = previews.get(player.getUniqueId());
        if (marker != null && (!marker.box.isValid() || !marker.box.getWorld().equals(centre.getWorld()))) {
            clearPreview(player);
            marker = null;
        }
        if (marker == null) {
            marker = new Preview();
            // the glowing box keeps the marker visible behind walls
            marker.box = plugin.effects().outline(base, Material.PURPLE_STAINED_GLASS, 1f, 1f, Effects.VIOLET, player);
            previews.put(player.getUniqueId(), marker);
        }
        marker.box.teleport(Effects.upright(base));
        arrow(player, marker, placement, now);
    }

    private void arrow(Player player, Preview marker, Placement placement, long now) {
        if (!placement.falls()) {
            plugin.effects().remove(marker.arrow);
            marker.arrow = null;
            return;
        }
        Location above = placement.centre().clone().add(0, 1.1, 0);
        if (marker.arrow == null || !marker.arrow.isValid()) {
            marker.arrow = plugin.effects().label(above, Component.text("▼", NamedTextColor.GREEN), player);
        }
        marker.arrow.teleport(Effects.upright(above));
        double floor = placement.centre().getY() - REST_HEIGHT + 0.1;
        for (int i = 0; i < 12; i++) {
            double angle = Math.PI * 2 * i / 12 + now / 15.0;
            Location at = placement.centre().clone().add(Math.cos(angle) * 1.2, 0, Math.sin(angle) * 1.2);
            at.setY(floor);
            Effects.privateDust(player, at, Color.LIME, 1.0f);
        }
    }

    public void clearPreview(Player player) {
        if (veiled.remove(player.getUniqueId())) player.clearTitle();
        Preview marker = previews.remove(player.getUniqueId());
        if (marker == null) return;
        plugin.effects().remove(marker.box);
        plugin.effects().remove(marker.arrow);
    }

    /** True if a smoke wall stands between the two points. */
    public boolean blocksSight(Location from, Location to) {
        for (Smoke smoke : smokes) {
            if (smoke.shell == null || smoke.closing || !smoke.centre.getWorld().equals(from.getWorld())
                    || !from.getWorld().equals(to.getWorld())) {
                continue;
            }
            Vector centre = smoke.centre.toVector();
            double r2 = smoke.radius * smoke.radius;
            boolean fromInside = from.toVector().distanceSquared(centre) < r2;
            boolean toInside = to.toVector().distanceSquared(centre) < r2;
            if (fromInside && toInside) continue;
            if (fromInside || toInside) return true;
            // both outside: does the segment pass through the ball?
            Vector line = to.toVector().subtract(from.toVector());
            double length = line.lengthSquared();
            if (length < 1e-6) continue;
            double t = Math.max(0, Math.min(1, centre.clone().subtract(from.toVector()).dot(line) / length));
            if (from.toVector().add(line.multiply(t)).distanceSquared(centre) < r2) return true;
        }
        return false;
    }

    private void loseSight() {
        for (Smoke smoke : smokes) {
            if (smoke.shell == null) continue;
            for (var entity : smoke.centre.getWorld().getNearbyEntities(smoke.centre, 24, 16, 24)) {
                if (entity instanceof Mob mob) {
                    LivingEntity target = mob.getTarget();
                    if (target != null && blocksSight(mob.getEyeLocation(), target.getEyeLocation())) {
                        mob.setTarget(null);
                    }
                }
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent event) {
        if (smokes.isEmpty() || !plugin.getConfig().getBoolean("dark-cover.blocks-mob-sight")) return;
        if (event.getEntity() instanceof LivingEntity watcher && event.getTarget() != null
                && blocksSight(watcher.getEyeLocation(), event.getTarget().getEyeLocation())) {
            event.setCancelled(true);
        }
    }

    public void shutdown() {
        for (Smoke smoke : smokes) {
            plugin.effects().remove(smoke.orb);
            plugin.effects().remove(smoke.shell);
        }
        smokes.clear();
        previews.clear();
    }
}
