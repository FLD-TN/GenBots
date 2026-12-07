package com.dex.genbots.nav;

import com.dex.genbots.world.Points;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * The recorded routes ({@code routes/<name>.yml}) and the recordings going on. A recording samples the staff
 * member's position every tick until {@code /gb route stop}; it is linked to the nearest point (4 blocks) at its end.
 */
public final class Routes {

    private static final int MAX_SAMPLES = 20 * 60 * 3;

    private final File folder;
    private final Logger log;
    private final Map<String, Route> routes = new LinkedHashMap<>();
    private final Map<UUID, Recording> recording = new HashMap<>();

    private static final class Recording {
        final String name;
        final String world;
        final List<Route.Sample> samples = new ArrayList<>();
        boolean wasGround = true;
        double lastY;

        Recording(String name, String world) {
            this.name = name;
            this.world = world;
        }
    }

    public Routes(File dataFolder, Logger log) {
        this.folder = new File(dataFolder, "routes");
        this.log = log;
    }

    public void load() {
        routes.clear();
        File[] files = folder.listFiles((d, n) -> n.endsWith(".yml"));
        if (files == null) return;
        for (File f : files) {
            Route r = Route.load(f);
            if (r != null) routes.put(r.name().toLowerCase(Locale.ROOT), r);
        }
    }

    public Route get(String name) {
        return routes.get(name.toLowerCase(Locale.ROOT));
    }

    public List<Route> all() {
        return new ArrayList<>(routes.values());
    }

    /** Routes ending at this point. */
    public List<Route> to(String point) {
        List<Route> out = new ArrayList<>();
        for (Route r : routes.values()) if (r.point() != null && r.point().equalsIgnoreCase(point)) out.add(r);
        return out;
    }

    public boolean remove(String name) {
        Route r = routes.remove(name.toLowerCase(Locale.ROOT));
        if (r == null) return false;
        new File(folder, r.name() + ".yml").delete();
        return true;
    }

    public boolean recording(Player p) {
        return recording.containsKey(p.getUniqueId());
    }

    public void start(Player p, String name) {
        Recording rec = new Recording(name, p.getWorld().getName());
        rec.lastY = p.getLocation().getY();
        recording.put(p.getUniqueId(), rec);
    }

    public void cancel(UUID id) {
        recording.remove(id);
    }

    /** Ends the recording of {@code p}: the route, or null when too short. */
    public Route stop(Player p, Points points) {
        Recording rec = recording.remove(p.getUniqueId());
        if (rec == null || rec.samples.size() < 10) return null;
        Route.Sample end = rec.samples.get(rec.samples.size() - 1);
        String point = null;
        double best = 16.0;
        for (Points.Point pt : points.points()) {
            if (!pt.world().equals(rec.world)) continue;
            double d = sq(pt.x() - end.x()) + sq(pt.y() - end.y()) + sq(pt.z() - end.z());
            if (d < best) {
                best = d;
                point = pt.name();
            }
        }
        Route r = new Route(rec.name, rec.world, point, rec.samples);
        try {
            folder.mkdirs();
            r.save(new File(folder, rec.name + ".yml"));
        } catch (IOException ex) {
            log.warning("Cannot save route " + rec.name + ": " + ex.getMessage());
        }
        routes.put(rec.name.toLowerCase(Locale.ROOT), r);
        return r;
    }

    private static double sq(double v) {
        return v * v;
    }

    /** One sample of every recording player. */
    public void tick(java.util.function.Function<UUID, Player> online) {
        if (recording.isEmpty()) return;
        recording.entrySet().removeIf(e -> {
            Player p = online.apply(e.getKey());
            Recording rec = e.getValue();
            if (p == null || !p.getWorld().getName().equals(rec.world)) return true;
            if (rec.samples.size() >= MAX_SAMPLES) return false;
            Location l = p.getLocation();
            @SuppressWarnings("deprecation")
            boolean ground = p.isOnGround();
            int flags = 0;
            if (ground) flags |= Route.GROUND;
            if (p.isSprinting()) flags |= Route.SPRINT;
            if (p.isSneaking()) flags |= Route.SNEAK;
            // left the ground going up: the previous sample was the jump
            if (rec.wasGround && !ground && l.getY() > rec.lastY + 0.01 && !rec.samples.isEmpty()) {
                Route.Sample prev = rec.samples.remove(rec.samples.size() - 1);
                rec.samples.add(new Route.Sample(prev.x(), prev.y(), prev.z(), prev.yaw(), prev.flags() | Route.JUMP));
            }
            rec.wasGround = ground;
            rec.lastY = l.getY();
            rec.samples.add(new Route.Sample(l.getX(), l.getY(), l.getZ(), l.getYaw(), flags));
            return false;
        });
    }
}
