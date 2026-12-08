package com.dex.genbots.social;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.util.BlockPos;
import com.dex.gencore.util.CubePos;
import java.util.Random;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

/**
 * A free cube for a bot clan's base, near where the bot is (same rules as GenTutorial's: no core in it, claimable
 * by GenCore, floor and room for the core and the player, nothing of another clan near the core spot, an open side
 * to walk in). Mostly the lowest cube layers: those a bot can walk to.
 */
final class CubeFinder {

    record Found(CubePos cube, Location core, Location stand) {
    }

    private CubeFinder() {
    }

    static Found near(Location at, int radius, int tries, Random r) {
        GenCorePlugin core = GenCorePlugin.instance();
        if (core == null || at.getWorld() == null) return null;
        World w = at.getWorld();
        if (!w.getName().equals(core.settings().baseWorld())) return null;
        for (int i = 0; i < tries; i++) {
            int x = at.getBlockX() + r.nextInt(radius * 2 + 1) - radius;
            int z = at.getBlockZ() + r.nextInt(radius * 2 + 1) - radius;
            // feet level or one layer up: walkable
            int y = at.getBlockY() + (r.nextDouble() < 0.75 ? 0 : 16);
            CubePos c = new BlockPos(w.getName(), x, y, z).cube();
            Found f = check(core, w, c);
            if (f != null) return f;
        }
        return null;
    }

    private static Found check(GenCorePlugin core, World w, CubePos c) {
        try {
            if (core.cubes().claim(c) != null) return null;
            if (core.rules().cubeNearSpawn(c) || core.rules().cubeNearArea(c) != null || !core.rules().cubeInsideMap(c)) return null;
            if (!w.isChunkLoaded(c.minX() >> 4, c.minZ() >> 4)) return null;
            int x0 = c.minX() + 8;
            int z0 = c.minZ() + 8;
            int floorY;
            if (w.getType(x0, c.minY(), z0).isSolid()) floorY = c.minY() + 1;
            else if (w.getType(x0, c.minY() - 1, z0).isSolid()) floorY = c.minY();
            else return null;
            for (int yy = floorY; yy <= floorY + 1; yy++) {
                if (!w.getType(x0, yy, z0).isAir() || !w.getType(x0, yy, z0 + 3).isAir()) return null;
            }
            if (!w.getType(x0, floorY - 1, z0 + 3).isSolid()) return null;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -1; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos q = new BlockPos(c.world(), x0 + dx, floorY + dy, z0 + dz);
                        if (core.gens().at(q) != null || core.protections().at(q) != null || core.turrets().at(q) != null) return null;
                    }
                }
            }
            if (!openSide(w, c, floorY)) return null;
            if (core.cubeService().hasUnbreakable(c)) return null;
            return new Found(c, new Location(w, x0, floorY, z0), new Location(w, x0 + 0.5, floorY, z0 + 3.5));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean openSide(World w, CubePos c, int floorY) {
        for (int t = 1; t <= 14; t++) {
            int[][] spots = {{c.minX(), c.minZ() + t}, {c.minX() + 15, c.minZ() + t}, {c.minX() + t, c.minZ()},
                    {c.minX() + t, c.minZ() + 15}};
            for (int[] s : spots) {
                Material a = w.getType(s[0], floorY, s[1]);
                Material b = w.getType(s[0], floorY + 1, s[1]);
                if (a.isAir() && b.isAir()) return true;
            }
        }
        return false;
    }
}
