package com.dex.genbots.nav;

import com.dex.genbots.world.Points;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;

/**
 * What a block is for walking, read once per path search: the body fits in it, it can be stood on, it is a ladder,
 * water, or something that hurts. Main thread (reads the world); unloaded chunks are walls.
 */
final class Terrain {

    static final int PASS = 1;
    static final int FLOOR = 2;
    static final int CLIMB = 4;
    static final int WATER = 8;
    static final int DANGER = 16;
    static final int AVOID = 32;

    private static final Set<Material> HURTS = EnumSet.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.MAGMA_BLOCK, Material.CACTUS,
            Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW, Material.COBWEB, Material.WITHER_ROSE,
            Material.POINTED_DRIPSTONE, Material.END_PORTAL, Material.NETHER_PORTAL, Material.END_GATEWAY);

    private final World world;
    private final String worldName;
    private final Points points;
    private final Map<Long, Integer> cache = new HashMap<>();
    private final int minY;
    private final int maxY;

    Terrain(World world, Points points) {
        this.world = world;
        this.worldName = world.getName();
        this.points = points;
        this.minY = world.getMinHeight();
        this.maxY = world.getMaxHeight();
    }

    static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    int at(int x, int y, int z) {
        if (y < minY || y >= maxY) return y >= maxY ? PASS : 0;
        long k = key(x, y, z);
        Integer v = cache.get(k);
        if (v != null) return v;
        int f = read(x, y, z);
        cache.put(k, f);
        return f;
    }

    private int read(int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return 0;
        Block b = world.getBlockAt(x, y, z);
        Material m = b.getType();
        int f = 0;
        if (HURTS.contains(m)) f |= DANGER;
        if (m == Material.WATER || m == Material.BUBBLE_COLUMN || m == Material.KELP || m == Material.KELP_PLANT
                || m == Material.SEAGRASS || m == Material.TALL_SEAGRASS) {
            f |= WATER;
        } else {
            BlockData d = b.getBlockData();
            if (d instanceof Waterlogged w && w.isWaterlogged() && b.isPassable()) f |= WATER;
        }
        if (Tag.CLIMBABLE.isTagged(m)) f |= CLIMB;
        if (m.isAir() || b.isPassable()) {
            f |= PASS;
        } else {
            double top = top(b);
            if (top <= 0.2) {
                // carpet, snow layer: walked over like air
                f |= PASS;
            } else if (top <= 1.0) {
                f |= FLOOR;
            }
            // taller than a block (fence, wall): neither, a wall
        }
        if (points != null && points.in(Points.ZoneKind.AVOID, worldName, x + 0.5, y + 0.5, z + 0.5)) f |= AVOID;
        return f;
    }

    /** Height of the top of the block at (x, y, z), 0..1.5 (slab 0.5, stairs 1, fence 1.5); 0 when unloaded. */
    double top(int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return 0;
        return top(world.getBlockAt(x, y, z));
    }

    private static double top(Block b) {
        VoxelShape shape = b.getCollisionShape();
        double top = 0;
        for (BoundingBox box : shape.getBoundingBoxes()) top = Math.max(top, box.getMaxY());
        return top;
    }

    boolean pass(int x, int y, int z) {
        int f = at(x, y, z);
        return (f & PASS) != 0 && (f & DANGER) == 0;
    }

    boolean floor(int x, int y, int z) {
        int f = at(x, y, z);
        return (f & FLOOR) != 0 && (f & DANGER) == 0;
    }

    boolean climb(int x, int y, int z) {
        return (at(x, y, z) & CLIMB) != 0;
    }

    boolean water(int x, int y, int z) {
        return (at(x, y, z) & WATER) != 0;
    }

    /** Feet at y can be here: room for the body, something under it (floor, ladder, water), not hurting. */
    boolean stand(int x, int y, int z) {
        int feet = at(x, y, z);
        if ((feet & PASS) == 0 || (feet & (DANGER | AVOID)) != 0) return false;
        if (!pass(x, y + 1, z)) return false;
        if ((feet & (CLIMB | WATER)) != 0) return true;
        int below = at(x, y - 1, z);
        return (below & FLOOR) != 0 && (below & DANGER) == 0;
    }

    /** Body and head room (y, y+1) free. */
    boolean room(int x, int y, int z) {
        return pass(x, y, z) && pass(x, y + 1, z);
    }

    World world() {
        return world;
    }
}
