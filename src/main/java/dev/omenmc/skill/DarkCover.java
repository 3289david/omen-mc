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
import org.bukkit.World;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.Particle;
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
    /** Steepest line of sight followed, so looking straight down still moves forward. */
    private static final double MAX_SLOPE = 3;
    private static final Component PHASE_VEIL = Component.text("\uE003", NamedTextColor.WHITE)
            .font(Key.key("omen", "overlay"));
    /** Marker movement per tick while a button is held, in blocks. */
    private static final double GLIDE = 0.5;
    /**
     * Ticks a press keeps counting as held. Holding the button against a block
     * swings the arm every tick, so the marker keeps gliding until release.
     */
    private static final int HOLD_WINDOW = 3;
    private static final NamespacedKey REACH = new NamespacedKey("omen", "cover_reach");
    /** How far out the invisible hold target sits when aiming at open air. */
    private static final double ANCHOR_DISTANCE = 48;
    private static final NamespacedKey NO_BREAK = new NamespacedKey("omen", "cover_no_break");
    private static final double AIM_REACH = 64;

    /** The aiming view: a see-through globe of the smoke's size, its centre and the range bar. */
    private static final class Preview {
        ItemDisplay globe;
        TextDisplay centre;
        TextDisplay range;
        /** Green triangle and ground circle, present while the smoke would fall to the ground. */
        TextDisplay arrow;
        ItemDisplay ground;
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
    /** Fake barrier position per aiming player, see holdTarget. */
    private final Map<UUID, Location> anchors = new HashMap<>();
    /** Players currently seeing the phase tint. */
    private final Set<UUID> veiled = new HashSet<>();

    public DarkCover(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /** Called when the orb is equipped: the marker starts where the player looks. */
    public void equip(Player player) {
        extendReach(player);
        States.State state = plugin.states().of(player);
        double range = plugin.getConfig().getDouble("dark-cover.range");
        RayTraceResult hit = player.rayTraceBlocks(range, FluidCollisionMode.NEVER);
        Vector eye = player.getEyeLocation().toVector();
        double seen = hit == null ? range / 2 : Math.hypot(hit.getHitPosition().getX() - eye.getX(),
                hit.getHitPosition().getZ() - eye.getZ());
        state.coverDistance = Math.max(MIN_DISTANCE, seen);
        state.coverPhased = true;
        state.rightHeldUntil = 0;
        state.leftHeldUntil = 0;
        state.leftDigging = false;
    }

    /**
     * The client only keeps reporting a held left button while the crosshair is on a
     * block it can reach. Lengthening the reach while aiming puts far ground and
     * walls in range, so holding the button glides the marker like the right one.
     */
    private void extendReach(Player player) {
        AttributeInstance reach = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        if (reach != null && reach.getModifier(REACH) == null) {
            reach.addTransientModifier(new AttributeModifier(REACH, AIM_REACH, AttributeModifier.Operation.ADD_NUMBER));
        }
        // A block the client finishes breaking ends the held press, so nothing may finish.
        AttributeInstance speed = player.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        if (speed != null && speed.getModifier(NO_BREAK) == null) {
            speed.addTransientModifier(new AttributeModifier(NO_BREAK, -1, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    /**
     * Looking at the sky leaves nothing under the crosshair, and then the client
     * reports nothing while the left button is held. An invisible barrier that only
     * this player sees, far out on the line of sight, gives the button something to
     * hold on to.
     */
    private void holdTarget(Player player, long now) {
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        World world = player.getWorld();
        Location want = null;
        if (world.rayTraceBlocks(eye, look, ANCHOR_DISTANCE + 1, FluidCollisionMode.NEVER, true) == null) {
            Location spot = eye.clone().add(look.clone().multiply(ANCHOR_DISTANCE));
            if (spot.getY() > world.getMinHeight() && spot.getY() < world.getMaxHeight() - 1
                    && spot.isChunkLoaded() && spot.getBlock().getType().isAir()) {
                want = spot.getBlock().getLocation();
            }
        }
        Location have = anchors.get(player.getUniqueId());
        if (have != null && !have.equals(want)) {
            player.sendBlockChange(have, have.getBlock().getBlockData());
            anchors.remove(player.getUniqueId());
            have = null;
        }
        // sent again now and then in case the server corrected the client
        if (want != null && (have == null || now % 5 == 0)) {
            player.sendBlockChange(want, Material.BARRIER.createBlockData());
            anchors.put(player.getUniqueId(), want);
        }
    }

    private void dropHoldTarget(Player player) {
        Location have = anchors.remove(player.getUniqueId());
        if (have != null && player.isOnline() && player.getWorld().equals(have.getWorld())) {
            player.sendBlockChange(have, have.getBlock().getBlockData());
        }
    }

    public void restoreReach(Player player) {
        dropHoldTarget(player);
        AttributeInstance reach = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        if (reach != null && reach.getModifier(REACH) != null) reach.removeModifier(REACH);
        AttributeInstance speed = player.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        if (speed != null && speed.getModifier(NO_BREAK) != null) speed.removeModifier(NO_BREAK);
    }

    /** Left button: the marker glides away while the button is held. */
    public void pushAway(Player player) {
        States.State state = plugin.states().of(player);
        state.leftHeldUntil = States.now() + HOLD_WINDOW;
    }

    /** Right button: the client repeats it while held, so keep gliding until it stops. */
    public void pullCloser(Player player) {
        plugin.states().of(player).rightHeldUntil = States.now() + HOLD_WINDOW + 1;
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
    /**
     * The marker distance is measured along the ground in the direction the player
     * faces, so pushing it while looking down moves it across the terrain instead of
     * into it. Its height follows the line of sight at that distance.
     */
    private Location marker(Player player) {
        States.State state = plugin.states().of(player);
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        double flat = Math.hypot(look.getX(), look.getZ());
        Vector heading = flat < 1e-3
                ? new Vector(-Math.sin(Math.toRadians(eye.getYaw())), 0, Math.cos(Math.toRadians(eye.getYaw())))
                : new Vector(look.getX() / flat, 0, look.getZ() / flat);
        double slope = flat < 1e-3 ? 0 : Math.max(-MAX_SLOPE, Math.min(MAX_SLOPE, look.getY() / flat));
        double distance = state.coverDistance;
        Location point = eye.clone().add(heading.clone().multiply(distance)).add(0, slope * distance, 0);

        if (!state.coverPhased) {
            // the normal view stops at the first wall in the way
            Vector toPoint = point.toVector().subtract(eye.toVector());
            RayTraceResult hit = player.getWorld().rayTraceBlocks(eye, toPoint, toPoint.length(),
                    FluidCollisionMode.NEVER, true);
            if (hit != null && hit.getHitBlockFace() != null) {
                point = hit.getHitPosition().toLocation(player.getWorld())
                        .add(hit.getHitBlockFace().getDirection().multiply(0.1));
            }
        }
        return onGround(point, eye.getY());
    }

    /**
     * A point that the line of sight carried into or under the ground is put back on
     * top of it. The search starts at eye height so ceilings above do not count.
     */
    private static Location onGround(Location point, double eyeY) {
        Location at = point.clone();
        int x = at.getBlockX();
        int z = at.getBlockZ();
        int top = (int) Math.floor(Math.max(at.getY(), eyeY));
        for (int y = Math.min(top, at.getWorld().getMaxHeight() - 1); y >= at.getWorld().getMinHeight(); y--) {
            if (!at.getWorld().getBlockAt(x, y, z).isPassable()) {
                if (at.getY() < y + 1) at.setY(y + 1.01);
                return at;
            }
        }
        return at;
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
            boolean pushing = state.leftDigging || now < state.leftHeldUntil;
            boolean pulling = now < state.rightHeldUntil;
            if (pushing != pulling) move(state, pushing ? GLIDE : -GLIDE);
            holdTarget(player, now);
            preview(player, now);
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
        float radius = (float) plugin.getConfig().getDouble("dark-cover.radius");
        float lift = radius + 0.5f;
        Location base = centre.clone().subtract(0, lift, 0);
        Location bar = centre.clone().subtract(0, 0.75, 0);

        Preview marker = previews.get(player.getUniqueId());
        if (marker != null && (!marker.globe.isValid() || !marker.globe.getWorld().equals(centre.getWorld()))) {
            clearPreview(player);
            marker = null;
        }
        if (marker == null) {
            marker = new Preview();
            // standing under the globe keeps the whole of it inside the culling box
            marker.globe = plugin.effects().model(Effects.upright(base), Effects.COVER_PREVIEW_MODEL,
                    radius * 2 / MODEL_SIZE, new Quaternionf(), player);
            marker.globe.setTransformation(Effects.transformation(new Vector3f(0, lift, 0), new Quaternionf(),
                    radius * 2 / MODEL_SIZE));
            marker.globe.setDisplayWidth(radius * 2 + 1);
            marker.globe.setDisplayHeight(radius * 2 + 1);
            marker.globe.setTeleportDuration(2);
            marker.centre = plugin.effects().label(centre, Component.text("◈", NamedTextColor.LIGHT_PURPLE), player);
            marker.range = plugin.effects().label(bar, Component.empty(), player);
            previews.put(player.getUniqueId(), marker);
        }
        marker.globe.teleport(Effects.upright(base));
        marker.centre.teleport(Effects.upright(centre));
        marker.range.teleport(Effects.upright(bar));
        marker.range.text(rangeBar(plugin.states().of(player)));
        arrow(player, marker, placement, now);
    }

    /** How far out the marker is, as a slider like the one Valorant shows. */
    private Component rangeBar(States.State state) {
        double range = plugin.getConfig().getDouble("dark-cover.range");
        int cells = 14;
        int at = (int) Math.round((state.coverDistance - MIN_DISTANCE) / Math.max(1, range - MIN_DISTANCE) * (cells - 1));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells; i++) line.append(i == at ? '◆' : '━');
        return Component.text(line.toString(), NamedTextColor.LIGHT_PURPLE)
                .append(Component.text(String.format("  %.0fm", state.coverDistance), NamedTextColor.WHITE));
    }

    private void arrow(Player player, Preview marker, Placement placement, long now) {
        if (!placement.falls()) {
            plugin.effects().remove(marker.arrow);
            plugin.effects().remove(marker.ground);
            marker.arrow = null;
            marker.ground = null;
            return;
        }
        Location above = placement.centre().clone().add(0, 0.6, 0);
        Location floor = placement.centre().clone();
        floor.setY(placement.centre().getY() - REST_HEIGHT + 0.06);
        if (marker.arrow == null || !marker.arrow.isValid()) {
            marker.arrow = plugin.effects().label(above, Component.text("▼", NamedTextColor.GREEN), player);
        }
        if (marker.ground == null || !marker.ground.isValid()) {
            marker.ground = plugin.effects().ring(floor, 2f, Effects.VIOLET, player);
        }
        marker.arrow.teleport(Effects.upright(above));
        marker.ground.teleport(Effects.upright(floor));
    }

    public void clearPreview(Player player) {
        if (veiled.remove(player.getUniqueId())) player.clearTitle();
        Preview marker = previews.remove(player.getUniqueId());
        if (marker == null) return;
        plugin.effects().remove(marker.globe);
        plugin.effects().remove(marker.centre);
        plugin.effects().remove(marker.range);
        plugin.effects().remove(marker.ground);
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
        Bukkit.getOnlinePlayers().forEach(this::restoreReach);
        for (Smoke smoke : smokes) {
            plugin.effects().remove(smoke.orb);
            plugin.effects().remove(smoke.shell);
        }
        smokes.clear();
        previews.clear();
    }
}
