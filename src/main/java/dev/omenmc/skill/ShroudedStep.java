package dev.omenmc.skill;

import dev.omenmc.Effects;
import dev.omenmc.OmenPlugin;
import dev.omenmc.SafeSpot;
import dev.omenmc.Skill;
import dev.omenmc.States;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shrouded Step: aim, wind up in smoke, appear at the destination. */
public final class ShroudedStep {
    private static final int MAX_DROP = 24;
    private static final int LEDGE_REACH = 3;

    private record Cast(Location destination, long finishAt) {
    }

    /** What the aiming player sees: a circle on the ground, or a red box when blocked. */
    private static final class Preview {
        final List<Display> parts = new ArrayList<>();
        boolean valid;
        ItemDisplay hand;
    }

    private final OmenPlugin plugin;
    private final Map<UUID, Preview> previews = new HashMap<>();
    private final Map<UUID, Cast> casts = new HashMap<>();

    public ShroudedStep(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isCasting(Player player) {
        return casts.containsKey(player.getUniqueId());
    }

    /** Where the player would land, or null if the aim point is not usable. */
    public Location destination(Player player) {
        double range = plugin.getConfig().getDouble("shrouded-step.range");
        World world = player.getWorld();
        Location eye = player.getEyeLocation();
        Vector direction = eye.getDirection();
        RayTraceResult hit = world.rayTraceBlocks(eye, direction, range, FluidCollisionMode.NEVER, true);

        Location spot = null;
        if (hit == null) {
            Location end = eye.clone().add(direction.clone().multiply(range));
            spot = SafeSpot.below(world, end.getBlockX(), end.getY(), end.getBlockZ(), MAX_DROP);
        } else {
            Block block = hit.getHitBlock();
            BlockFace face = hit.getHitBlockFace();
            if (block == null || face == null) return null;
            double y = hit.getHitPosition().getY();
            if (face == BlockFace.UP) {
                spot = SafeSpot.below(world, block.getX(), y + 0.01, block.getZ(), 2);
            } else if (face != BlockFace.DOWN) {
                // aiming at the side of a ledge or a stack of crates puts you on top of it
                for (int up = 0; spot == null && up <= LEDGE_REACH; up++) {
                    spot = SafeSpot.below(world, block.getX(), block.getY() + up + 1.5, block.getZ(), 1);
                }
            }
            if (spot == null) {
                Block beside = block.getRelative(face);
                double from = face == BlockFace.DOWN ? block.getY() - 1.8 : y;
                spot = SafeSpot.below(world, beside.getX(), from, beside.getZ(), MAX_DROP);
            }
        }
        if (spot == null || spot.distanceSquared(player.getLocation()) > (range + 3) * (range + 3)) return null;
        return spot;
    }

    /** Starts the teleport. Returns false if there is nowhere to go. */
    public boolean cast(Player player) {
        Location destination = destination(player);
        if (destination == null) {
            plugin.skills().deny(player, "이동할 수 없는 위치입니다");
            return false;
        }
        States.State state = plugin.states().of(player);
        plugin.states().useStepCharge(state);
        int delay = Math.max(1, plugin.ticks("shrouded-step.cast-delay"));
        casts.put(player.getUniqueId(), new Cast(destination, States.now() + delay));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, delay, 3, false, false, false));
        Effects.sound(player.getLocation(), "entity.illusioner.prepare_mirror", 1f, 0.7f);
        Effects.sound(destination, "block.portal.trigger", 0.35f, 1.8f);
        return true;
    }

    public void tick() {
        long now = States.now();
        Iterator<Map.Entry<UUID, Cast>> iterator = casts.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Player player = Bukkit.getPlayer(entry.getKey());
            Cast cast = entry.getValue();
            if (player == null || player.isDead() || !player.getWorld().equals(cast.destination().getWorld())) {
                iterator.remove();
                continue;
            }
            Location from = player.getLocation();
            Effects.particle(Particle.LARGE_SMOKE, from.clone().add(0, 1, 0), 6, 0.35, 0.01);
            Effects.particle(Particle.REVERSE_PORTAL, cast.destination().clone().add(0, 1, 0), 10, 0.3, 0.05);
            Effects.dust(cast.destination().clone().add(0, 0.9, 0), Effects.SHADOW, 2.2f, 6, 0.35);
            if (now < cast.finishAt()) continue;

            iterator.remove();
            Location to = cast.destination();
            if (!SafeSpot.fits(to.getWorld(), to.getX(), to.getY(), to.getZ())) {
                plugin.states().refundStepCharge(plugin.states().of(player));
                plugin.skills().deny(player, "목적지가 막혔습니다");
                continue;
            }
            to.setYaw(from.getYaw());
            to.setPitch(from.getPitch());
            Effects.shadowBurst(from);
            Effects.sound(from, "entity.enderman.teleport", 1f, 0.55f);
            player.leaveVehicle();
            if (player.teleport(to)) {
                player.setVelocity(new Vector());
                player.setFallDistance(0);
                Effects.shadowBurst(to);
                Effects.sound(to, "entity.enderman.teleport", 1f, 0.75f);
            } else {
                plugin.states().refundStepCharge(plugin.states().of(player));
            }
        }
        if (now % 2 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (plugin.states().of(player).aiming == Skill.SHROUDED_STEP) preview(player, now);
            }
        }
    }

    private void preview(Player player, long now) {
        Location spot = destination(player);
        if (spot == null) {
            plugin.hud().destination(player, null);
            RayTraceResult hit = player.rayTraceBlocks(plugin.getConfig().getDouble("shrouded-step.range"));
            if (hit == null) {
                clearPreview(player);
                return;
            }
            Location at = hit.getHitPosition().toLocation(player.getWorld()).subtract(0, 0.25, 0);
            Preview preview = current(player, at, false);
            if (preview == null) {
                preview = new Preview();
                preview.parts.add(plugin.effects().outline(at, Material.RED_STAINED_GLASS, 0.5f, 0.5f,
                        Effects.INVALID, player));
                previews.put(player.getUniqueId(), preview);
            }
            for (Display part : preview.parts) part.teleport(Effects.upright(at));
            return;
        }

        Location above = spot.clone().add(0, 2.2, 0);
        Location floor = spot.clone().add(0, 0.05, 0);
        Preview preview = current(player, spot, true);
        if (preview == null) {
            preview = new Preview();
            preview.valid = true;
            preview.parts.add(plugin.effects().ring(floor, 1.8f, Effects.VIOLET, player));
            preview.hand = plugin.effects().gauntlet(above, 0.3f, player);
            previews.put(player.getUniqueId(), preview);
        }
        for (Display part : preview.parts) part.teleport(Effects.upright(floor));
        Effects.spin(preview.hand, above, now);

        for (int i = 0; i < 20; i++) {
            double angle = Math.PI * 2 * i / 20 + now / 12.0;
            Effects.privateDust(player, spot.clone().add(Math.cos(angle) * 0.9, 0.15, Math.sin(angle) * 0.9),
                    Effects.VIOLET, 1.0f);
        }
        plugin.hud().destination(player, spot);
    }

    /** The existing preview if it can be reused here, otherwise null after removing it. */
    private Preview current(Player player, Location at, boolean valid) {
        Preview preview = previews.get(player.getUniqueId());
        if (preview == null) return null;
        boolean usable = preview.valid == valid && preview.parts.stream()
                .allMatch(part -> part.isValid() && part.getWorld().equals(at.getWorld()));
        if (usable) return preview;
        clearPreview(player);
        return null;
    }

    public void clearPreview(Player player) {
        Preview preview = previews.remove(player.getUniqueId());
        if (preview == null) return;
        preview.parts.forEach(plugin.effects()::remove);
        plugin.effects().remove(preview.hand);
    }

    public void abort(Player player) {
        casts.remove(player.getUniqueId());
        clearPreview(player);
    }

    public void shutdown() {
        casts.clear();
        previews.clear();
    }
}
