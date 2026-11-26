package dev.omenmc;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;

/** Finds places where a player can stand after a teleport. */
public final class SafeSpot {
    private static final double HALF_WIDTH = 0.3;
    private static final double HEIGHT = 1.8;

    private SafeSpot() {
    }

    /**
     * Searches the block column at (x, z) downwards from fromY for the first
     * surface with room for a player. Returns null if there is none.
     */
    public static Location below(World world, int x, double fromY, int z, int maxDrop) {
        int top = (int) Math.floor(Math.min(fromY, world.getMaxHeight() - 1));
        int bottom = Math.max(world.getMinHeight(), top - maxDrop);
        for (int y = top; y >= bottom; y--) {
            Block block = world.getBlockAt(x, y, z);
            double surface = surfaceHeight(block);
            if (surface < 0 || isHazard(block.getType())) continue;
            double feet = y + surface;
            if (feet > fromY + 0.01) continue;
            if (fits(world, x + 0.5, feet, z + 0.5)) {
                return new Location(world, x + 0.5, feet, z + 0.5);
            }
        }
        return null;
    }

    /** Height of the highest collision box under the middle of the block, or -1. */
    private static double surfaceHeight(Block block) {
        double height = -1;
        BoundingBox middle = new BoundingBox(0.2, -1, 0.2, 0.8, 3, 0.8);
        for (BoundingBox box : block.getCollisionShape().getBoundingBoxes()) {
            if (box.overlaps(middle)) height = Math.max(height, box.getMaxY());
        }
        return height;
    }

    /** True if a standing player at these feet coordinates touches nothing solid or harmful. */
    public static boolean fits(World world, double x, double y, double z) {
        if (!world.getWorldBorder().isInside(new Location(world, x, y, z))) return false;
        BoundingBox body = new BoundingBox(x - HALF_WIDTH, y + 0.001, z - HALF_WIDTH,
                x + HALF_WIDTH, y + HEIGHT, z + HALF_WIDTH);
        // start one block lower: fences and walls are 1.5 blocks tall
        for (int by = (int) Math.floor(body.getMinY()) - 1; by <= Math.floor(body.getMaxY()); by++) {
            for (int bx = (int) Math.floor(body.getMinX()); bx <= Math.floor(body.getMaxX()); bx++) {
                for (int bz = (int) Math.floor(body.getMinZ()); bz <= Math.floor(body.getMaxZ()); bz++) {
                    Block block = world.getBlockAt(bx, by, bz);
                    if (by >= Math.floor(body.getMinY()) && isHazard(block.getType())) return false;
                    for (BoundingBox box : block.getCollisionShape().getBoundingBoxes()) {
                        if (box.clone().shift(bx, by, bz).overlaps(body)) return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean isHazard(Material type) {
        return switch (type) {
            case LAVA, FIRE, SOUL_FIRE, MAGMA_BLOCK, CACTUS, CAMPFIRE, SOUL_CAMPFIRE, POWDER_SNOW,
                 SWEET_BERRY_BUSH, WITHER_ROSE, END_PORTAL, NETHER_PORTAL -> true;
            default -> false;
        };
    }
}
