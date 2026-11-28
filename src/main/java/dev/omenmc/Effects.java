package dev.omenmc;

import com.destroystokyo.paper.ParticleBuilder;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashSet;
import java.util.Set;

/** Particles, sounds and the model displays used by the skills. */
public final class Effects {
    public static final NamespacedKey SMOKE_MODEL = new NamespacedKey("omen", "smoke");
    public static final NamespacedKey RING_MODEL = new NamespacedKey("omen", "ring");
    public static final NamespacedKey COVER_PREVIEW_MODEL = new NamespacedKey("omen", "cover_preview");
    public static final NamespacedKey PARANOIA_MODEL = new NamespacedKey("omen", "paranoia");
    public static final Color VIOLET = Color.fromRGB(120, 55, 230);
    public static final Color SHADOW = Color.fromRGB(28, 14, 52);
    public static final Color INVALID = Color.fromRGB(220, 40, 60);

    private final OmenPlugin plugin;
    private final Set<Display> displays = new HashSet<>();

    Effects(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Spawns a model display.
     *
     * @param viewer only this player sees it, or null for everyone
     */
    public ItemDisplay model(Location at, NamespacedKey model, float scale, Quaternionf rotation, Player viewer) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(model);
        stack.setItemMeta(meta);
        ItemDisplay display = at.getWorld().spawn(at, ItemDisplay.class, entity -> {
            entity.setItemStack(stack);
            entity.setPersistent(false);
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.setViewRange(3f);
            entity.setTransformation(transformation(new Vector3f(), rotation, scale));
            if (viewer != null) entity.setVisibleByDefault(false);
        });
        if (viewer != null) viewer.showEntity(plugin, display);
        displays.add(display);
        return display;
    }

    /** The floating gauntlet that marks an Omen ability. */
    public ItemDisplay gauntlet(Location at, float scale, Player viewer) {
        Location flat = at.clone();
        flat.setPitch(0);
        ItemDisplay display = model(flat, OmenItem.MODEL, scale, new Quaternionf(), viewer);
        display.setTeleportDuration(2);
        return display;
    }

    /**
     * A box with a glowing outline that shows through walls, seen by one player only.
     * It stands centred on the given feet position.
     */
    public BlockDisplay outline(Location feet, Material material, float width, float height, Color glow, Player viewer) {
        BlockDisplay display = feet.getWorld().spawn(upright(feet), BlockDisplay.class, entity -> {
            entity.setBlock(material.createBlockData());
            entity.setTransformation(box(width, height));
            entity.setGlowing(true);
            entity.setGlowColorOverride(glow);
            prepare(entity);
        });
        viewer.showEntity(plugin, display);
        displays.add(display);
        return display;
    }

    /** Floating text that shows through walls, seen by one player only. */
    public TextDisplay label(Location at, Component text, Player viewer) {
        TextDisplay display = at.getWorld().spawn(upright(at), TextDisplay.class, entity -> {
            entity.text(text);
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setSeeThrough(true);
            entity.setShadowed(true);
            entity.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            entity.setTransformation(transformation(new Vector3f(), new Quaternionf(), 1.4f));
            prepare(entity);
        });
        viewer.showEntity(plugin, display);
        displays.add(display);
        return display;
    }

    private static void prepare(Display display) {
        display.setPersistent(false);
        display.setVisibleByDefault(false);
        display.setBrightness(new Display.Brightness(15, 15));
        display.setViewRange(3f);
        display.setTeleportDuration(2);
    }

    /** The transformation of an outline box of the given size. */
    private static Transformation box(float width, float height) {
        return new Transformation(new Vector3f(-width / 2, 0, -width / 2), new Quaternionf(),
                new Vector3f(width, height, width), new Quaternionf());
    }

    /** Displays inherit the rotation of their spawn point, so level it. */
    public static Location upright(Location at) {
        Location level = at.clone();
        level.setYaw(0);
        level.setPitch(0);
        return level;
    }

    /** The glowing circle on the ground that marks a destination, for one player. */
    public ItemDisplay ring(Location at, float diameter, Color glow, Player viewer) {
        // the ring model is 3 blocks wide at scale 1
        ItemDisplay display = model(upright(at), RING_MODEL, diameter / 3f, new Quaternionf(), viewer);
        display.setGlowing(true);
        display.setGlowColorOverride(glow);
        display.setTeleportDuration(2);
        return display;
    }

    public static Transformation transformation(Vector3f offset, Quaternionf rotation, float scale) {
        return new Transformation(offset, rotation, new Vector3f(scale, scale, scale), new Quaternionf());
    }

    /** Moves a display to a new spot and turns it around the vertical axis. */
    public static void spin(ItemDisplay display, Location at, long ticks) {
        if (display == null || !display.isValid()) return;
        Location next = at.clone();
        next.setYaw((ticks * 12) % 360);
        next.setPitch(0);
        next.add(0, Math.sin(ticks / 6.0) * 0.12, 0);
        display.teleport(next);
    }

    public void remove(Display display) {
        if (display == null) return;
        displays.remove(display);
        display.remove();
    }

    void tick() {
        if (States.now() % 100 == 0) displays.removeIf(display -> !display.isValid());
    }

    void shutdown() {
        displays.forEach(Display::remove);
        displays.clear();
    }

    public static void dust(Location at, Color color, float size, int count, double spread) {
        new ParticleBuilder(Particle.DUST).location(at).count(count).offset(spread, spread, spread)
                .data(new Particle.DustOptions(color, size)).force(true).spawn();
    }

    /** Dust that only one player sees, used for aim previews. */
    public static void privateDust(Player viewer, Location at, Color color, float size) {
        new ParticleBuilder(Particle.DUST).location(at).count(1).data(new Particle.DustOptions(color, size))
                .receivers(viewer).force(true).spawn();
    }

    public static void particle(Particle particle, Location at, int count, double spread, double speed) {
        at.getWorld().spawnParticle(particle, at, count, spread, spread, spread, speed, null, true);
    }

    /** The burst of smoke and shadow where Omen vanishes or appears. */
    public static void shadowBurst(Location feet) {
        Location centre = feet.clone().add(0, 1, 0);
        particle(Particle.LARGE_SMOKE, centre, 40, 0.45, 0.02);
        particle(Particle.SQUID_INK, centre, 25, 0.25, 0.08);
        particle(Particle.REVERSE_PORTAL, centre, 60, 0.4, 0.12);
        dust(centre, VIOLET, 1.6f, 30, 0.55);
    }

    public static void sound(Location at, String key, float volume, float pitch) {
        at.getWorld().playSound(at, "minecraft:" + key, volume, pitch);
    }
}
