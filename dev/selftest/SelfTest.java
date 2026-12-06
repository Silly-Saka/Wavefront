import wavefront.acoustics.*;

import java.io.FileReader;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks the acoustics maths without Minecraft. Run with dev/selftest/run.sh.
 * Every check prints PASS or FAIL; the program exits with an error if any fail.
 */
public class SelfTest {
    static int failures = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + "  " + detail);
        if (!ok) failures++;
    }

    static void near(String name, double actual, double expected, double tolerance) {
        check(name, Math.abs(actual - expected) <= tolerance,
                String.format("(got %.3f, expected %.3f +/- %.3f)", actual, expected, tolerance));
    }

    /** A tiny block world: a set of solid full cubes, everything else is air. */
    static final class GridWorld implements PathFinder.World {
        final Set<Long> solid = new HashSet<>();
        int segmentChecks = 0, cellChecks = 0;

        void fill(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++)
                for (int y = y0; y <= y1; y++)
                    for (int z = z0; z <= z1; z++) solid.add(key(x, y, z));
        }

        void clear(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++)
                for (int y = y0; y <= y1; y++)
                    for (int z = z0; z <= z1; z++) solid.remove(key(x, y, z));
        }

        static long key(int x, int y, int z) {
            return ((long) (x + 512) << 40) | ((long) (y + 512) << 20) | (z + 512);
        }

        boolean isSolid(int x, int y, int z) {
            return solid.contains(key(x, y, z));
        }

        @Override public boolean isOpen(int x, int y, int z) { cellChecks++; return !isSolid(x, y, z); }
        @Override public boolean isEmpty(int x, int y, int z) { return !isSolid(x, y, z); }

        @Override
        public boolean segmentClear(double ax, double ay, double az, double bx, double by, double bz) {
            segmentChecks++;
            // Fine-step march; plenty accurate for a test world of whole cubes.
            double dx = bx - ax, dy = by - ay, dz = bz - az;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            int steps = Math.max(1, (int) Math.ceil(len / 0.02));
            for (int i = 0; i <= steps; i++) {
                double t = (double) i / steps;
                if (isSolid((int) Math.floor(ax + dx * t), (int) Math.floor(ay + dy * t), (int) Math.floor(az + dz * t)))
                    return false;
            }
            return true;
        }
    }

    public static void main(String[] args) throws Exception {
        AcousticDatabase db;
        try (FileReader r = new FileReader(args[0])) {
            db = AcousticDatabase.load(r);
        }

        // ---------------- database
        check("database loads 41 materials", db.materialNames().size() == 41, "(" + db.materialNames().size() + ")");
        check("database maps 1158 blocks", db.blockCount() == 1158, "(" + db.blockCount() + ")");
        AcousticMaterial stone = db.material("dense_stone"), wool = db.material("wool"),
                planks = db.material("wood_planks"), glass = db.material("glass"), iron = db.material("iron");
        near("stone, 1 block, 125 Hz", stone.gameLoss1m(1), 33.9, 0.1);
        near("stone, 1 block, 2 kHz", stone.gameLoss1m(5), 38.5, 0.1);
        near("glass block behaves like a pane, 500 Hz", glass.gameLoss1m(3), 22.4, 0.1);
        boolean woolBeatsStone = true;
        for (int b = 0; b < Bands.COUNT; b++) woolBeatsStone &= wool.gameLoss1m(b) >= stone.gameLoss1m(b) + 5.99;
        check("wool blocks at least 6 dB more than stone in every band", woolBeatsStone, "");
        check("stone maps by ID", db.materialForBlock("minecraft:stone") == stone, "");
        check("oak door maps to planks", db.materialForBlock("minecraft:oak_door") == planks, "");
        check("unknown modded block has no ID entry", db.materialForBlock("somemod:weird_block") == null, "");
        check("tag fallback lists wool", "wool".equals(db.tagFallbacks().get("minecraft:wool")), "");
        near("banner is ignored", db.fillForBlock("minecraft:white_banner"), 0.0, 1e-9);
        near("iron bars are 25% solid", db.fillForBlock("minecraft:iron_bars"), 0.25, 1e-9);
        near("mangrove roots are partly open", db.fillForBlock("minecraft:mangrove_roots"), 0.4, 1e-9);
        near("stone has no fill entry", db.fillForBlock("minecraft:stone"), -1, 1e-9);

        // ---------------- thickness rule
        near("two blocks of stone = twice one block", stone.gameLoss(3, 2.0), 2 * stone.gameLoss1m(3), 1e-6);
        near("5 cm of planks = thin-panel figure", planks.gameLoss(3, 0.05), planks.gameLossThin(3), 1e-6);
        boolean monotone = true;
        for (String name : db.materialNames()) {
            AcousticMaterial m = db.material(name);
            for (int b = 0; b < Bands.COUNT; b++) {
                double prev = 0;
                for (double d = 0.01; d <= 3.0; d += 0.01) {
                    double v = m.gameLoss(b, d);
                    if (v < prev - 1e-9) monotone = false;
                    prev = v;
                }
            }
        }
        check("thicker never blocks less, for every material and band", monotone, "");

        // ---------------- wall strength slider
        db.setWallStrength(0.5);
        near("wall strength 0.5 halves stone", stone.gameLoss1m(1), 33.9 / 2, 0.1);
        db.setWallStrength(0);
        near("wall strength 0 removes occlusion", wool.gameLoss1m(4), 0, 1e-9);
        db.setWallStrength(1.0);
        near("wall strength back to 1", stone.gameLoss1m(1), 33.9, 0.1);

        // ---------------- occlusion accumulation
        Occlusion o = new Occlusion();
        check("fresh line is unblocked", !o.blocked(), "");
        o.throughSolid(stone, 1.0);
        near("one stone block, 500 Hz", o.lossDb()[3], stone.gameLoss1m(3), 1e-6);
        o.throughSolid(stone, 1.0);
        near("second stone block adds the same again", o.lossDb()[3], 2 * stone.gameLoss1m(3), 1e-6);
        Occlusion bars = new Occlusion();
        bars.throughPartlyOpen(iron, 0.25);
        near("iron bars cost at most 1.25 dB", bars.lossDb()[5], 1.249, 0.01);
        Occlusion fence = new Occlusion();
        fence.throughPartlyOpen(planks, 0.3);
        check("fence costs under 1.6 dB in every band", max(fence.lossDb()) < 1.6, String.format("(max %.2f)", max(fence.lossDb())));
        Occlusion banner = new Occlusion();
        banner.throughPartlyOpen(wool, 0.0);
        check("zero-fill block does not block", !banner.blocked() && max(banner.lossDb()) < 1e-9, "");

        // ---------------- real shapes: length of a line inside boxes
        double[][] cube = {{0, 0, 0, 1, 1, 1}};
        near("straight through a cube", Occlusion.lengthInsideBoxes(-1, .5, .5, 2, .5, .5, cube), 1.0, 1e-9);
        near("diagonal through a cube", Occlusion.lengthInsideBoxes(-1, -1, -1, 2, 2, 2, cube), Math.sqrt(3), 1e-9);
        near("line that misses", Occlusion.lengthInsideBoxes(-1, 1.5, .5, 2, 1.5, .5, cube), 0, 1e-9);
        double[][] slab = {{0, 0, 0, 1, .5, 1}};
        near("down through a bottom slab", Occlusion.lengthInsideBoxes(.5, 2, .5, .5, -1, .5, slab), 0.5, 1e-9);
        near("level line above a bottom slab", Occlusion.lengthInsideBoxes(-1, .75, .5, 2, .75, .5, slab), 0, 1e-9);
        double[][] stairs = {{0, 0, 0, 1, .5, 1}, {0, .5, 0, .5, 1, 1}};
        near("through the tall half of stairs", Occlusion.lengthInsideBoxes(-1, .75, .5, 2, .75, .5, stairs), 0.5, 1e-9);
        double[][] overlap = {{0, 0, 0, 1, 1, 1}, {.25, 0, 0, .75, 1, 1}};
        near("overlapping boxes are not counted twice", Occlusion.lengthInsideBoxes(-1, .5, .5, 2, .5, .5, overlap), 1.0, 1e-9);
        double[][] door = {{0, 0, 0, 1, 1, 0.1875}};
        near("through a door panel", Occlusion.lengthInsideBoxes(.5, .5, -1, .5, .5, 2, door), 0.1875, 1e-9);
        near("segment ending inside a cube", Occlusion.lengthInsideBoxes(-1, .5, .5, .5, .5, .5, cube), 0.5, 1e-9);

        // ---------------- walking the cells along a line
        StringBuilder cells = new StringBuilder();
        VoxelLine.walk(0.5, 0.5, 0.5, 3.5, 0.5, 0.5, 64, (x, y, z) -> { cells.append(x).append(' '); return true; });
        check("line along x visits cells 0 1 2 3", cells.toString().equals("0 1 2 3 "), "(" + cells + ")");
        int[] count = {0};
        VoxelLine.walk(0.5, 0.5, 0.5, 3.5, 2.5, 0.5, 64, (x, y, z) -> { count[0]++; return true; });
        check("diagonal line visits 6 cells (3 across + 2 up + start)", count[0] == 6, "(" + count[0] + ")");
        int[] last = new int[3];
        VoxelLine.walk(-0.2, 5.9, -3.3, -7.6, -2.1, 4.4, 64, (x, y, z) -> { last[0] = x; last[1] = y; last[2] = z; return true; });
        check("line through negative coordinates ends in the right cell", last[0] == -8 && last[1] == -3 && last[2] == 4,
                "(" + last[0] + " " + last[1] + " " + last[2] + ")");
        int[] same = {0};
        VoxelLine.walk(0.2, 0.2, 0.2, 0.8, 0.8, 0.8, 64, (x, y, z) -> { same[0]++; return true; });
        check("line inside one cell visits just that cell", same[0] == 1, "(" + same[0] + ")");
        // Thickness seen by a level line through a stone block, a door and a slab, added up cell by cell.
        Occlusion lineOcc = new Occlusion();
        lineOcc.throughSolid(stone, Occlusion.lengthInsideBoxes(-1, .5, .5, 2, .5, .5, cube));
        lineOcc.throughSolid(planks, Occlusion.lengthInsideBoxes(.5, .5, -1, .5, .5, 2, door));
        near("stone block + door panel, 1 kHz", lineOcc.lossDb()[4], stone.gameLoss1m(4) + planks.gameLoss(4, 0.1875), 1e-6);

        // ---------------- diffraction formula (hand-calculated values)
        near("0.5 m detour at 250 Hz", Diffraction.lossDb(2, 0.5, 1, 0), 10 * Math.log10(3 + 20 * (2 * 0.5 / 1.372)), 1e-6);
        near("0.5 m detour at 250 Hz is about 12.5 dB", Diffraction.lossDb(2, 0.5, 1, 0), 12.45, 0.05);
        near("grazing the edge costs 4.8 dB", Diffraction.lossDb(4, 0, 1, 0), 4.77, 0.01);
        near("one edge is capped at 30 dB", Diffraction.lossDb(7, 5, 1, 0), 30, 1e-9);
        near("two edges are capped at 35 dB", Diffraction.lossDb(7, 50, 2, 3), 35, 1e-9);
        boolean highsLoseMore = true;
        double[] dl = Diffraction.lossDb(0.3, 1, 0);
        for (int b = 1; b < Bands.COUNT; b++) highsLoseMore &= dl[b] >= dl[b - 1];
        check("high notes lose at least as much as low notes", highsLoseMore, "");
        check("no bends means no loss", Diffraction.lossDb(3, 1.0, 0, 0) == 0, "");

        // ---------------- path finding: free-standing wall (the "piston behind a wall" scene)
        // Wall: x = 0, 9 wide (z -4..4), 4 tall (y 0..3). Ground: y = -1. Source and listener 3 blocks either side.
        GridWorld w = new GridWorld();
        w.fill(-20, -1, -20, 20, -1, 20);
        w.fill(0, 0, -4, 0, 3, 4);
        double[] src = {-3.5, 0.5, 0.5}, lis = {4.5, 1.62, 0.5};
        check("wall blocks the straight line", !w.segmentClear(src[0], src[1], src[2], lis[0], lis[1], lis[2]), "");
        PathFinder pf = new PathFinder(w, 6000);
        long t0 = System.nanoTime();
        List<PathFinder.Route> routes = pf.findRoutes(src, lis, 3, 8);
        double ms = (System.nanoTime() - t0) / 1e6;
        check("finds routes round the wall", routes.size() >= 2, "(" + routes.size() + " routes, " + String.format("%.1f", ms) + " ms, "
                + w.segmentChecks + " exact line checks, " + w.cellChecks + " cell lookups)");
        PathFinder.Route top = routes.get(0);
        // Shortest way is over the top: source -> top edge of the wall at y = 4 -> listener (two edges of a 1-thick wall).
        double overTop = Math.hypot(3.5, 3.5) + 1.0 + Math.hypot(3.5, 4 - 1.62);
        near("shortest route goes over the top", top.length, overTop, 0.1);
        check("over-the-top route has 1 or 2 bends", top.bends == 1 || top.bends == 2, "(" + top.bends + ")");
        near("its bend sits at the top of the wall", top.lastBend()[1], 4.0, 0.3);
        // The wall spans z = -4 to 5, so each side edge is 4.5 blocks from the z = 0.5 line.
        double aroundSide = Math.hypot(3.5, 4.5) + 1.0 + Math.hypot(3.5, 4.5);
        boolean sideFound = false;
        for (PathFinder.Route r : routes) if (Math.abs(r.length - aroundSide) < 0.6 && Math.abs(Math.abs(r.lastBend()[2] - 0.5) - 4.5) < 0.8) sideFound = true;
        check("another route goes round the side", sideFound, describe(routes));

        // What the listener gets: quieter, duller, but clearly audible - not the near-silence the old method gave.
        double straight = dist(src, lis);
        Occlusion wallLoss = new Occlusion();
        wallLoss.throughSolid(stone, 1.0);
        List<Propagation.Arrival> arr = Propagation.list();
        arr.add(Propagation.straight(src, straight, wallLoss.energy()));
        for (PathFinder.Route r : routes) arr.add(Propagation.diffracted(r, straight));
        Propagation.Result res = Propagation.combine(lis, src, arr);
        double gainDb = -20 * Math.log10(res.gain);
        check("behind the wall: 12 to 24 dB quieter (audible)", gainDb > 12 && gainDb < 24, String.format("(%.1f dB)", gainDb));
        check("behind the wall: treble cut more than the rest", res.gainHF < 0.9, String.format("(gainHF %.2f)", res.gainHF));
        check("sound appears to come from above the wall, not through it", res.apparentPosition[1] > lis[1] + 1.0,
                String.format("(apparent y %.2f, listener y %.2f)", res.apparentPosition[1], lis[1]));
        Propagation.Result throughOnly = Propagation.combine(lis, src, List.of(Propagation.straight(src, straight, wallLoss.energy())));
        check("without diffraction the same scene would be 30+ dB down", -20 * Math.log10(throughOnly.gain) > 30,
                String.format("(%.1f dB)", -20 * Math.log10(throughOnly.gain)));

        // ---------------- path finding: time limit
        PathFinder late = new PathFinder(w, 6000).deadline(System.nanoTime() - 1);
        List<PathFinder.Route> lateRoutes = late.findRoutes(src, lis, 3, 8);
        check("a search whose time is already up finds nothing and says so", lateRoutes.isEmpty() && late.timedOut(), "");
        PathFinder unhurried = new PathFinder(w, 6000).deadline(System.nanoTime() + 5_000_000_000L);
        check("a search with time to spare is not marked as cut short", !unhurried.findRoutes(src, lis, 3, 8).isEmpty() && !unhurried.timedOut(), "");

        // ---------------- path finding: doorway (friend behind a wall with an opening)
        GridWorld d = new GridWorld();
        d.fill(-20, -1, -20, 20, -1, 20);          // floor
        d.fill(-20, 3, -20, 20, 3, 20);            // ceiling
        d.fill(0, 0, -20, 0, 2, 20);               // wall across the whole room
        d.clear(0, 0, 6, 0, 1, 6);                 // 1 wide, 2 tall doorway at z = 6
        double[] friend = {-2.5, 1.62, 0.5}, me = {2.5, 1.62, 0.5};
        routes = new PathFinder(d, 6000).findRoutes(friend, me, 3, 10);
        check("finds the doorway", !routes.isEmpty(), "(" + routes.size() + " routes)");
        PathFinder.Route doorRoute = routes.get(0);
        // Friend is 2.5 from the wall face at x = 0; I am 1.5 from the face at x = 1. Door jamb at z = 6.
        double viaDoor = Math.hypot(2.5, 5.5) + 1.0 + Math.hypot(1.5, 5.5);
        near("route length through the doorway", doorRoute.length, viaDoor, 0.15);
        near("sound appears to come from the doorway (z)", doorRoute.lastBend()[2], 6.0, 0.6);
        check("only one way through", routes.size() == 1, "(" + routes.size() + ")");

        // ---------------- opening size
        Aperture.Opening doorOpening = Aperture.tightest(d, doorRoute);
        check("doorway is recognised as an opening", doorOpening != null, "");
        near("doorway area is 2 square blocks", doorOpening == null ? -1 : doorOpening.area, 2.0, 1e-9);
        double doorStraight = dist(friend, me);
        near("doorway even share matches the hand calculation", doorOpening.evenShare(),
                2.0 * doorRoute.length * doorRoute.length / (2 * Math.PI * Math.pow(doorOpening.before, 2) * Math.pow(doorOpening.after, 2)), 1e-9);
        check("doorway limits bass much more than treble", doorOpening.energyLimit(1) < 0.2 && doorOpening.energyLimit(6) == 1.0,
                String.format("(125 Hz %.1f dB, 4 kHz %.1f dB)", Bands.energyToDb(doorOpening.energyLimit(1)), Bands.energyToDb(doorOpening.energyLimit(6))));

        // Nearly in line through the same doorway, from further back: the path barely bends, so the
        // edge formula alone lets almost all the bass through. The doorway's size must cut it.
        double[] far = {-6.5, 1.62, 6.5}, offAxis = {7.5, 1.62, 5.0};
        List<PathFinder.Route> nearAxis = new PathFinder(d, 8000).findRoutes(far, offAxis, 1, 10);
        check("near-axis route through the doorway is found", !nearAxis.isEmpty() && nearAxis.get(0).bends >= 1, "");
        PathFinder.Route na = nearAxis.get(0);
        double naStraight = dist(far, offAxis);
        Propagation.Arrival plain = Propagation.diffracted(na, naStraight);
        Propagation.Arrival sized = Propagation.diffracted(na, naStraight, Aperture.tightest(d, na));
        check("the doorway cuts bass that the edge formula alone lets through", sized.energy[1] < plain.energy[1] * 0.5,
                String.format("(125 Hz: %.1f dB with opening size, %.1f dB without)", Bands.energyToDb(sized.energy[1]), Bands.energyToDb(plain.energy[1])));
        check("treble is not limited by a doorway this size", sized.energy[7] == plain.energy[7], "");
        Propagation.Result through = Propagation.combine(offAxis, far, List.of(sized));
        check("the result asks for a bass cut", through.gainLF < 0.9, String.format("(gainLF %.2f, gain %.2f, gainHF %.2f)", through.gainLF, through.gain, through.gainHF));

        // Same wall, three openings of different size: bigger passes more.
        double[] limits = new double[3];
        int[][] holes = {{1, 1}, {1, 2}, {3, 3}}; // width, height
        for (int i = 0; i < holes.length; i++) {
            GridWorld g = new GridWorld();
            g.fill(-20, -1, -20, 20, -1, 20);
            g.fill(-20, 6, -20, 20, 6, 20);
            g.fill(0, 0, -20, 0, 5, 20);
            g.clear(0, 0, 6, 0, holes[i][1] - 1, 6 + holes[i][0] - 1);
            List<PathFinder.Route> rs = new PathFinder(g, 8000).findRoutes(new double[]{-2.5, 0.5, 0.5}, new double[]{2.5, 0.5, 0.5}, 1, 12);
            Aperture.Opening op = rs.isEmpty() ? null : Aperture.tightest(g, rs.get(0));
            limits[i] = op == null ? -1 : op.energyLimit(2);
            near("hole " + holes[i][0] + "x" + holes[i][1] + " has the right area", op == null ? -1 : op.area, holes[i][0] * holes[i][1], 1e-9);
        }
        check("a bigger opening passes more sound at 250 Hz", limits[0] > 0 && limits[0] < limits[1] && limits[1] < limits[2],
                String.format("(1x1 %.1f dB, 1x2 %.1f dB, 3x3 %.1f dB)", Bands.energyToDb(limits[0]), Bands.energyToDb(limits[1]), Bands.energyToDb(limits[2])));

        check("over a free-standing wall there is no opening to limit the sound", Aperture.tightest(w, top) == null, "");

        // A long 1x2 tunnel guides sound, so it must not be treated as a hole in a wall.
        GridWorld tun = new GridWorld();
        tun.fill(-12, -1, -6, 12, 4, 12);            // solid mass
        tun.clear(-10, 0, 0, 0, 1, 0);               // tunnel along x at z = 0
        tun.clear(0, 0, 0, 0, 1, 8);                 // turns the corner, runs along z
        List<PathFinder.Route> tr = new PathFinder(tun, 8000).findRoutes(new double[]{-9.5, 0.5, 0.5}, new double[]{0.5, 0.5, 7.5}, 1, 6);
        check("tunnel: a route is found round the corner", !tr.isEmpty() && tr.get(0).bends >= 1, "");
        check("tunnel: not treated as a small opening", !tr.isEmpty() && Aperture.tightest(tun, tr.get(0)) == null, "");

        // ---------------- path finding: sealed room
        GridWorld s = new GridWorld();
        s.fill(-3, -1, -3, 3, 3, 3);
        s.clear(-2, 0, -2, 2, 2, 2);
        t0 = System.nanoTime();
        routes = new PathFinder(s, 6000).findRoutes(new double[]{0.5, 0.5, 0.5}, new double[]{10.5, 0.5, 0.5}, 3, 8);
        ms = (System.nanoTime() - t0) / 1e6;
        check("sealed room has no air route", routes.isEmpty(), String.format("(%.1f ms)", ms));

        // ---------------- path finding: balcony (speaker above, listener underneath)
        GridWorld bal = new GridWorld();
        bal.fill(-20, -1, -20, 20, -1, 20);        // ground
        bal.fill(-20, 4, -3, 0, 4, 3);             // balcony floor, edge at x = 1
        double[] speaker = {-2.5, 5.5, 0.5}, under = {-2.5, 1.62, 0.5};
        routes = new PathFinder(bal, 6000).findRoutes(speaker, under, 3, 8);
        check("balcony: finds a way down round the edge", !routes.isEmpty(), "(" + routes.size() + " routes)");
        double roundEdge = Math.hypot(3.5, 0.5) + 1.0 + Math.hypot(3.5, 4 - 1.62);
        near("balcony: route length", routes.get(0).length, roundEdge, 0.1);
        Propagation.Arrival ba = Propagation.diffracted(routes.get(0), dist(speaker, under));
        check("balcony: bass gets through better than treble", ba.energy[1] > ba.energy[6] * 1.5,
                String.format("(125 Hz %.1f dB, 4 kHz %.1f dB)", Bands.energyToDb(ba.energy[1]), Bands.energyToDb(ba.energy[6])));

        // ---------------- path finding: source inside a solid block (block sounds come from block centres)
        GridWorld p = new GridWorld();
        p.fill(-20, -1, -20, 20, -1, 20);
        p.fill(-3, 0, 0, -3, 0, 0);                // the "piston" block itself
        p.fill(0, 0, -2, 0, 2, 2);                 // small wall
        routes = new PathFinder(p, 6000).findRoutes(new double[]{-2.5, 0.5, 0.5}, new double[]{3.5, 1.62, 0.5}, 3, 8);
        check("source inside its own block still finds routes", !routes.isEmpty(), "(" + routes.size() + " routes)");

        // ---------------- air absorption (checked against the table in ISO 9613-2)
        double[] iso20C70 = {0.1, 0.3, 1.1, 2.8, 5.0, 9.0, 22.9, 76.6}; // dB per km
        boolean matchesIso = true;
        StringBuilder isoDetail = new StringBuilder();
        for (int b = 0; b < Bands.COUNT; b++) {
            double perKm = AirAbsorption.dbPerMetre(Bands.HZ[b], 20, 70) * 1000;
            isoDetail.append(String.format("%.2f ", perKm));
            if (Math.abs(perKm - iso20C70[b]) > Math.max(0.06, iso20C70[b] * 0.03)) matchesIso = false;
        }
        check("air absorption formula matches ISO 9613-2 at 20 C, 70 %", matchesIso, "(" + isoDetail.toString().trim() + " dB/km)");
        double[] iso10C70 = {0.1, 0.4, 1.0, 1.9, 3.7, 9.7, 32.8, 117};
        boolean matchesCold = true;
        for (int b = 0; b < Bands.COUNT; b++) {
            double perKm = AirAbsorption.dbPerMetre(Bands.HZ[b], 10, 70) * 1000;
            if (Math.abs(perKm - iso10C70[b]) > Math.max(0.06, iso10C70[b] * 0.03)) matchesCold = false;
        }
        check("and at 10 C, 70 %", matchesCold, "");
        double[] air = new double[Bands.COUNT];
        java.util.Arrays.fill(air, 1.0);
        AirAbsorption.apply(air, 64, 1.0);
        near("64 blocks of air takes about 6.7 dB off 8 kHz", Bands.energyToDb(air[7]), 6.74, 0.1);
        check("and under 0.1 dB off 250 Hz", Bands.energyToDb(air[2]) < 0.1, String.format("(%.3f dB)", Bands.energyToDb(air[2])));
        double[] noAir = new double[Bands.COUNT];
        java.util.Arrays.fill(noAir, 1.0);
        AirAbsorption.apply(noAir, 64, 0);
        check("strength 0 turns air absorption off", noAir[7] == 1.0, "");
        Propagation.Result distant = Propagation.combine(new double[]{0, 0, 0}, new double[]{64, 0, 0},
                List.of(Propagation.straight(new double[]{64, 0, 0}, 64, air)));
        check("a distant sound in plain view keeps its volume and loses a little treble", distant.gain > 0.94 && distant.gainHF < 0.75 && distant.gainHF > 0.55,
                String.format("(gain %.3f, gainHF %.3f)", distant.gain, distant.gainHF));

        // ---------------- the air: biome, weather and time of day
        double[] plainsDay = Climate.air(0.8, 0.4, 1.0, 0.0, false);
        near("plains on a clear afternoon is about 19 C", plainsDay[0], 19.1, 0.2);
        near("and about 49 % humidity", plainsDay[1], 49.0, 0.5);
        near("the game's snow line is freezing", Climate.celsius(Climate.SNOW_LINE), 0.0, 1e-9);
        near("desert air is capped at 35 C", Climate.celsius(2.0), 35.0, 1e-9);
        near("frozen peaks are held at -20 C, where the absorption formula still holds", Climate.celsius(-0.7), -20.0, 1e-9);
        double[] plainsNight = Climate.air(0.8, 0.4, 0.0, 0.0, false);
        check("at night the plains are cooler and damper", plainsNight[0] < plainsDay[0] - 5 && plainsNight[1] > plainsDay[1] + 15,
                String.format("(%.1f C, %.0f %%)", plainsNight[0], plainsNight[1]));
        double[] desertNight = Climate.air(2.0, 0.0, 0.0, 0.0, false);
        near("a desert cools by 12 C at night", desertNight[0], 23.0, 0.1);
        double[] forestDawn = Climate.air(0.7, 0.8, 0.0, 0.0, false);
        near("damp forest air reaches 100 % by dawn", forestDawn[1], 100.0, 1e-9);
        double[] plainsRain = Climate.air(0.8, 0.4, 1.0, 1.0, false);
        check("rain brings the humidity to 95 % and cools the air", Math.abs(plainsRain[1] - 95.0) < 1e-9 && plainsRain[0] < plainsDay[0],
                String.format("(%.1f C, %.0f %%)", plainsRain[0], plainsRain[1]));
        double[] cave = Climate.air(0.8, 0.4, 1.0, 1.0, true);
        check("underground is cave air: damp, as warm as the day's average", Math.abs(cave[1] - 95.0) < 1e-9 && cave[0] < plainsDay[0],
                String.format("(%.1f C)", cave[0]));
        near("warmest at 2 in the afternoon", Climate.warmth(8000), 1.0, 1e-9);
        near("coldest at 2 at night", Climate.warmth(20000), 0.0, 1e-9);
        near("sound travels at 331.3 m/s at 0 C", Atmosphere.speedAt(0), 331.3, 1e-9);
        near("and about 343 m/s at 20 C", Atmosphere.speedAt(20), 343.2, 0.1);
        Atmosphere.set(plainsDay[0], plainsDay[1]);
        double[] dryAir = new double[Bands.COUNT];
        java.util.Arrays.fill(dryAir, 1.0);
        AirAbsorption.apply(dryAir, 100, 1.0);
        Atmosphere.set(plainsRain[0], plainsRain[1]);
        double[] wetAir = new double[Bands.COUNT];
        java.util.Arrays.fill(wetAir, 1.0);
        AirAbsorption.apply(wetAir, 100, 1.0);
        check("over 100 blocks rain lets about 4 dB more of 8 kHz through than a clear plains day",
                Bands.energyToDb(dryAir[7]) - Bands.energyToDb(wetAir[7]) > 3.5 && Bands.energyToDb(dryAir[7]) - Bands.energyToDb(wetAir[7]) < 5.0,
                String.format("(%.1f against %.1f dB)", Bands.energyToDb(dryAir[7]), Bands.energyToDb(wetAir[7])));
        Atmosphere.set(-20, 50);
        Propagation.Arrival coldArrival = Propagation.straight(new double[]{100, 0, 0}, 100, Bands.zeros());
        Atmosphere.set(35, 25);
        Propagation.Arrival hotArrival = Propagation.straight(new double[]{100, 0, 0}, 100, Bands.zeros());
        check("100 blocks take longer in cold air than in hot", coldArrival.seconds > hotArrival.seconds + 0.02,
                String.format("(%.0f against %.0f ms)", coldArrival.seconds * 1000, hotArrival.seconds * 1000));
        Atmosphere.reset();
        near("standard air is back afterwards", Atmosphere.speed(), Bands.SPEED_OF_SOUND, 1e-9);

        // ---------------- which way a voice faces
        double[] voiceFront = Directivity.factors(1.0), voiceSide = Directivity.factors(0.0), voiceBack = Directivity.factors(-1.0);
        check("a voice in front is unchanged", voiceFront[0] == 1.0 && voiceFront[1] == 1.0 && voiceFront[2] == 1.0, "");
        double backDb = -20 * Math.log10(voiceBack[0]), backTopDb = -20 * Math.log10(voiceBack[0] * voiceBack[2]);
        check("from behind its middle is about 4 dB down and its top about 10 dB", backDb > 3 && backDb < 5 && backTopDb > 9 && backTopDb < 11.5,
                String.format("(%.1f and %.1f dB)", backDb, backTopDb));
        check("from the side, about half that", -20 * Math.log10(voiceSide[0]) > 1.5 && -20 * Math.log10(voiceSide[0]) < 2.5, String.format("(%.1f dB)", -20 * Math.log10(voiceSide[0])));
        check("its bass wraps round the head", voiceBack[1] >= 1.0, String.format("(bass relative to the middle: %.2f)", voiceBack[1]));

        // ---------------- plain left-right panning, for rain with Directional Audio on
        double[] middle = Panning.gains(Panning.step(0.0)), hardRight = Panning.gains(Panning.step(1.0));
        near("in the middle both ears get the same", middle[0], middle[1], 1e-9);
        near("panning keeps the power the same", middle[0] * middle[0] + middle[1] * middle[1], 1.0, 1e-9);
        check("full right is the right ear alone", hardRight[0] < 1e-9 && Math.abs(hardRight[1] - 1.0) < 1e-9, "");
        near("facing south, a sound to the west is to the right", Panning.sideOf(-5, 0, 0), 1.0, 1e-9);
        near("facing west, a sound to the north is to the right", Panning.sideOf(0, -5, 90), 1.0, 1e-9);
        near("a sound straight ahead is in the middle", Panning.sideOf(0, 5, 0), 0.0, 1e-9);
        check("rain spread over 4 blocks, 2 blocks to the side, is put well short of one ear", Panning.sideOf(-2, 0, 0, 4) < 0.5, String.format("(%.2f)", Panning.sideOf(-2, 0, 0, 4)));
        check("and 20 blocks off, nearly all the way", Panning.sideOf(-20, 0, 0, 4) > 0.95, "");

        // ---------------- the searches' look-up tables
        {
            java.util.Random random = new java.util.Random(7);
            java.util.Map<Long, Double> javaMap = new java.util.HashMap<>();
            LongMaps.ToDouble numbers = new LongMaps.ToDouble(4);
            LongMaps.ToByte small = new LongMaps.ToByte(4);
            LongMaps.ToObject<String> things = new LongMaps.ToObject<>(4);
            LongMaps.Set set = new LongMaps.Set(4);
            boolean tablesSame = true, added = true;
            for (int i = 0; i < 20000; i++) {
                long key = ((long) (random.nextInt(60) - 30) << 38) | ((long) (random.nextInt(40) & 0xFFF) << 26) | (random.nextInt(60) - 30 & 0x3FFFFFF);
                double value = random.nextDouble();
                boolean isNew = !javaMap.containsKey(key);
                javaMap.put(key, value);
                numbers.put(key, value);
                small.put(key, (byte) (i % 3));
                things.put(key, "v" + value);
                if (set.add(key) != isNew) added = false;
            }
            for (java.util.Map.Entry<Long, Double> e : javaMap.entrySet()) {
                if (numbers.get(e.getKey(), -1) != e.getValue() || !set.contains(e.getKey()) || small.get(e.getKey()) < 0
                        || !("v" + e.getValue()).equals(things.get(e.getKey()))) tablesSame = false;
            }
            check("look-up tables: 20000 puts read back the same as Java's own map", tablesSame && added, "");
            check("look-up tables: " + javaMap.size() + " different cells, all listed once", things.values().size() == javaMap.size(), "(" + things.values().size() + ")");
            check("look-up tables: a cell never put in is not found", numbers.get(123456789L, -1) == -1 && small.get(123456789L) == -1
                    && things.get(123456789L) == null && !set.contains(123456789L), "");
        }

        // ---------------- hills past the render distance
        {
            double[] at = new double[39], flat = new double[39], hill = new double[39], two = new double[39];
            for (int i = 0; i < 39; i++) {
                at[i] = (i + 1) * 5.0;
                flat[i] = 60;                                   // ground 4 below both ends
                hill[i] = Math.abs(at[i] - 100) <= 10 ? 74 : 60; // a 10-block-high hill in the middle
                two[i] = (Math.abs(at[i] - 60) <= 5 || Math.abs(at[i] - 140) <= 5) ? 74 : 60;
            }
            check("flat ground under the line: no hill in the way", Ridge.over(200, 64, 64, at, flat, 39) == null, "");
            Ridge.Crossing one = Ridge.over(200, 64, 64, at, hill, 39);
            check("a hill rising 10 above the line 100 blocks away is in the way", one != null, "");
            if (one != null) {
                near("over the top: detour of the string over the hill", one.detour, 2 * Math.hypot(90, 10) + 20 - 200, 1e-6);
                check("its flat top is two edges", one.bends == 2, "(" + one.bends + ")");
                near("heard from the near edge of the top", one.nearestAlong, 90, 1e-9);
                double[] loss = one.lossDb();
                check("the hill takes more off the top than the bottom", loss[7] > loss[0] + 5, String.format("(%.1f vs %.1f dB)", loss[0], loss[7]));
                check("and at least 10 dB at 1 kHz", loss[4] >= 10, String.format("(%.1f dB)", loss[4]));
            }
            Ridge.Crossing pair = Ridge.over(200, 64, 64, at, two, 39);
            check("two equal hills: the way over runs from the near edge of one to the far edge of the other, and shadows more than one",
                    pair != null && pair.bends == 2 && Math.abs(pair.span - 90) < 1e-6 && pair.lossDb()[4] > one.lossDb()[4],
                    pair == null ? "" : String.format("(%d edges, %.1f dB)", pair.bends, pair.lossDb()[4]));
            check("a hill lower than a line from a high listener down to the source is not in the way",
                    Ridge.over(200, 120, 64, at, hill, 39) == null, "");
            double[] unknown = hill.clone();
            for (int i = 0; i < 39; i++) if (Math.abs(at[i] - 100) <= 10) unknown[i] = Double.NaN;
            check("ground that is not known is left out", Ridge.over(200, 64, 64, at, unknown, 39) == null, "");
        }

        // ---------------- distinct echoes
        Echo.Reflection cliff = Echo.reflect(new double[]{0, 1, 0}, new double[]{2, 1, 0}, 0, 20.0);
        near("echo off a wall 20 away: path length", cliff.pathLength, 38.0, 1e-9);
        near("echo off a wall 20 away: extra path", cliff.extraPath, 36.0, 1e-9);
        near("echo bounce point is on the wall", cliff.point[0], 20.0, 1e-9);
        check("36 blocks extra is a distinct echo (105 ms)", cliff.distinct(), "");
        Echo.Reflection nearWall = Echo.reflect(new double[]{0, 1, 0}, new double[]{2, 1, 0}, 0, 6.0);
        check("a wall 6 away is too close to echo (8 blocks extra, 23 ms)", !nearWall.distinct(), String.format("(extra %.1f)", nearWall.extraPath));
        check("no echo off a plane between source and listener", Echo.reflect(new double[]{0, 1, 0}, new double[]{2, 1, 0}, 0, 1.0) == null, "");
        Echo.Reflection slanted = Echo.reflect(new double[]{0, 1, 0}, new double[]{0, 1, 12}, 0, -15.0);
        near("off-centre bounce lands midway along the wall", slanted.point[2], 6.0, 1e-9);
        near("and its path is the mirror-image distance", slanted.pathLength, Math.hypot(30, 12), 1e-9);
        double[] bounce = Echo.bounceEnergy(cliff, stone.absorption, 0);
        near("stone keeps 98 percent of the energy at 500 Hz", bounce[3], 0.98, 1e-9);
        check("wool returns far less than stone", Echo.bounceEnergy(cliff, wool.absorption, 0)[4] < bounce[4] * 0.2, "");
        near("an echo over 38 blocks of a sound 2 away is 19 times weaker", 1.0 / Echo.spreading(2, 38), 19.0, 1e-9);

        // ---------------- echoes off uneven surfaces
        near("head-on bounce has cosine 1", cliff.cosIncidence, 1.0, 1e-9);
        near("off-centre bounce cosine is depth over path", slanted.cosIncidence, 30.0 / Math.hypot(30, 12), 1e-9);
        int X = Echo.NO_SURFACE;
        Echo.Patch flat = Echo.patch(new int[25]);
        check("a flat full patch: coverage 1, roughness 0", flat.coverage == 1.0 && flat.roughness == 0 && flat.meanDepth == 0 && flat.nearest == 0, "");
        boolean flatReturnsAll = true;
        for (int b = 0; b < Bands.COUNT; b++) flatReturnsAll &= Echo.surfaceReturn(b, flat, 1.0) == 1.0;
        check("a flat full patch returns everything in every band", flatReturnsAll, "");
        Echo.Patch steps = Echo.patch(new int[]{0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, X});
        near("half the columns one block deeper: roughness 0.5", steps.roughness, 0.5, 1e-9);
        near("and coverage 24 of 25", steps.coverage, 0.96, 1e-9);
        near("and mean depth 0.5", steps.meanDepth, 0.5, 1e-9);
        // Hand calculation at 63 Hz: wavelength 5.444 m, g = 4*pi*0.5/5.444 = 1.154, exp(-g^2) = 0.264.
        near("roughness 0.5 keeps 26.4 percent mirror-like at 63 Hz", Echo.surfaceReturn(0, steps, 1.0) / steps.coverage, 0.264 + (1 - 0.264) * 0.5, 0.001);
        near("and only the scattered share at 2 kHz", Echo.surfaceReturn(5, steps, 1.0) / steps.coverage, Echo.SCATTERED_SHARE, 1e-6);
        boolean bassSurvives = true;
        for (int b = 1; b < Bands.COUNT; b++) bassSurvives &= Echo.surfaceReturn(b, steps, 1.0) <= Echo.surfaceReturn(b - 1, steps, 1.0) + 1e-12;
        check("an uneven surface returns bass at least as well as treble", bassSurvives, "");
        check("a glancing bounce is scattered less than a head-on one", Echo.surfaceReturn(1, steps, 0.3) > Echo.surfaceReturn(1, steps, 1.0), "");
        Echo.Patch sparse = Echo.patch(new int[]{0, X, X, X, X, 0, X, X, X, X, 0, X, X, X, X, 0, X, X, X, X, 0, X, X, X, X});
        check("a patch with 5 of 25 columns is too sparse to echo", sparse.coverage < Echo.MIN_ROUGH_COVERAGE, "(" + sparse.coverage + ")");
        Echo.Patch proud = Echo.patch(new int[]{-2, 0, 0, 1, 2});
        check("nearest is the part that sticks out furthest", proud.nearest == -2, "(" + proud.nearest + ")");
        check("an empty patch has no coverage", Echo.patch(new int[]{X, X, X}).coverage == 0, "");
        AcousticMaterial leaves = db.material("leaves");
        double[] stoneLost = Echo.notReflected(stone.absorption, stone.realLoss1m);
        near("stone: what is not reflected is just its absorption", stoneLost[3], stone.absorption[3], 1e-6);
        double[] leafLost = Echo.notReflected(leaves.absorption, leaves.realLoss1m);
        check("leaves let nearly everything through, so they reflect under 3 percent", 1 - leafLost[3] < 0.03,
                String.format("(reflects %.3f, absorption alone would say %.2f)", 1 - leafLost[3], 1 - leaves.absorption[3]));

        // ---------------- water and lava
        Medium water = db.water(), lava = db.lava();
        near("water: speed of sound from the database", water.speed, 1447.29, 0.01);
        near("air to water costs 29.4 dB", Medium.crossingLossDb(Medium.AIR, water), 29.43, 0.02);
        near("and the same from water to air", Medium.crossingLossDb(water, Medium.AIR), Medium.crossingLossDb(Medium.AIR, water), 1e-9);
        near("air to lava costs 35.9 dB", Medium.crossingLossDb(Medium.AIR, lava), 35.9, 0.1);
        near("water to lava costs about 2.2 dB", Medium.crossingLossDb(water, lava), 2.2, 0.1);
        near("a medium loses nothing meeting itself", Medium.crossingLossDb(water, water), 0, 1e-9);
        near("straight down, the slanting rule gives the straight-on loss", Medium.crossingLossDb(Medium.AIR, water, 1.0), Medium.crossingLossDb(Medium.AIR, water), 0.01);
        double tenDegrees = Medium.crossingLossDb(Medium.AIR, water, Math.cos(Math.toRadians(10)));
        check("10 degrees off straight down costs a little more", tenDegrees > 29.6 && tenDegrees < 34,
                String.format("(%.1f dB)", tenDegrees));
        near("past the 13-degree cone almost nothing gets in", Medium.crossingLossDb(Medium.AIR, water, Math.cos(Math.toRadians(20))),
                Medium.crossingLossDb(Medium.AIR, water) + Medium.MOST_EXTRA_FOR_ANGLE_DB, 0.01);
        near("a slanting crossing costs the same in both directions", Medium.crossingLossDb(water, Medium.AIR, Math.cos(Math.toRadians(10))), tenDegrees, 1e-9);
        AcousticMaterial earth = db.material("packed_earth"), wetEarth = earth.surfaceToward(db.material("water"), 0.5, "soaked");
        check("soaked earth soaks up about half as much", Math.abs(wetEarth.middleAbsorption() - (earth.middleAbsorption() + db.material("water").middleAbsorption()) / 2) < 1e-9
                && wetEarth.middleAbsorption() < earth.middleAbsorption() * 0.6, String.format("(%.2f against %.2f)", wetEarth.middleAbsorption(), earth.middleAbsorption()));
        check("and lets through what it did", wetEarth.realLoss1m == earth.realLoss1m, "");
        check("snow soaks up more than twice as much of a sound's middle as earth", db.material("snow").middleAbsorption() > 2 * earth.middleAbsorption(),
                String.format("(%.2f against %.2f)", db.material("snow").middleAbsorption(), earth.middleAbsorption()));
        MediaPath dive = new MediaPath();
        dive.step(Medium.AIR, 10);
        dive.step(water, 14.4729);
        near("10 blocks of air then 14.47 of water: one crossing", dive.crossings(), 1, 0);
        near("its loss is one surface", dive.crossingLossDb(), 29.43, 0.02);
        near("its travel time is 10/343 + 0.01 s", dive.seconds(), 10 / 343.0 + 0.01, 1e-6);
        near("only the 10 blocks of air count for air absorption", dive.airLength(), 10, 1e-9);
        MediaPath pond = new MediaPath();
        pond.step(Medium.AIR, 5);
        pond.step(water, 3);
        pond.step(Medium.AIR, 5);
        near("in and out of a pond is two crossings, 58.9 dB", pond.crossingLossDb(), 58.85, 0.05);
        MediaPath swim = new MediaPath();
        for (int i = 0; i < 40; i++) swim.step(water, 0.25);
        check("all under water: no crossing, no loss", swim.crossings() == 0 && swim.crossingLossDb() == 0, "");
        near("10 blocks under water take 6.9 ms, against 29.2 ms in air", swim.seconds() * 1000, 6.91, 0.01);
        // A note block under water: the path starts inside the block itself, then water all the way.
        MediaPath sunk = new MediaPath();
        sunk.step(null, 0.5);
        sunk.step(water, 4.5);
        check("a source inside a solid block under water starts in water: no crossing", sunk.crossings() == 0 && sunk.crossingLossDb() == 0, "");
        near("and the whole 5 blocks are timed as water", sunk.seconds(), 5 / water.speed, 1e-9);
        // Two pools with a stone wall between them: the wall is not air.
        MediaPath walled = new MediaPath();
        walled.step(water, 3);
        walled.step(null, 1);
        walled.step(water, 3);
        check("a solid wall between two pools is not counted as a surface", walled.crossings() == 0, "");
        MediaPath shore = new MediaPath();
        shore.step(null, 0.5);
        shore.step(Medium.AIR, 4);
        shore.step(water, 2);
        near("a block on the shore heard from under water: one crossing", shore.crossings(), 1, 0);
        near("with 4.5 blocks counted as air", shore.airLength(), 4.5, 1e-9);
        MediaPath buried = new MediaPath();
        buried.step(null, 3);
        near("a path wholly inside solid blocks is timed as air", buried.seconds(), 3 / 343.0, 1e-9);

        Propagation.Arrival wet = new Propagation.Arrival(new double[]{1, 1, 1, 1, 1, 1, 1, 1}, 10, new double[]{10, 0, 0});
        near("an arrival starts with its travel time through air", wet.seconds, 10 / 343.0, 1e-9);
        wet.seconds = swim.seconds();
        Propagation.Result heard = Propagation.combine(new double[]{0, 0, 0}, new double[]{10, 0, 0}, List.of(wet));
        near("the combined result carries the travel time", heard.seconds, swim.seconds(), 1e-9);

        // ---------------- telling left from right under water
        near("in air the whole left-right cue survives", EarCues.sidewaysKept(343, 1.0), 1.0, 1e-9);
        double keptInWater = EarCues.sidewaysKept(water.speed, 1.0);
        near("in water 23.7 percent of it survives", keptInWater, 343 / 1447.29, 1e-6);
        near("at strength 0 nothing changes", EarCues.sidewaysKept(water.speed, 0), 1.0, 1e-9);
        double[] ear = {10, 64, 10}, facing = {0, 0, 1}, rightSide = {-1, 0, 0}; // facing south, right hand to the west
        double[] side = EarCues.compress(ear, rightSide, facing, 2, 64, 10, keptInWater); // 8 blocks to the right
        double sideAngle = Math.toDegrees(Math.asin((side[0] - ear[0]) * rightSide[0] / 8));
        near("a sound directly to the right is heard 13.7 degrees right of centre", sideAngle, 13.7, 0.1);
        near("and stays 8 blocks away", dist(side, ear), 8.0, 1e-9);
        check("and is leant towards the front", side[2] > ear[2], "");
        double[] ahead = EarCues.compress(ear, rightSide, facing, 10, 64, 20, keptInWater);
        check("a sound straight ahead does not move", Math.abs(ahead[0] - 10) < 1e-9 && Math.abs(ahead[2] - 20) < 1e-9, "");
        double[] behindLeft = EarCues.compress(ear, rightSide, facing, 15, 64, 5, keptInWater);
        check("a sound behind and to the left stays behind and to the left", behindLeft[2] < ear[2] && behindLeft[0] > ear[0], "");
        near("but only a quarter as far to the left", (behindLeft[0] - ear[0]) / 5.0, keptInWater, 1e-6);
        double[] above = EarCues.compress(ear, rightSide, facing, 10, 70, 10, keptInWater);
        check("a sound straight overhead does not move", Math.abs(above[1] - 70) < 1e-9 && Math.abs(above[0] - 10) < 1e-9, "");
        double[] unmoved = EarCues.compress(ear, rightSide, facing, 2, 64, 10, 1.0);
        check("with the full cue kept nothing moves", Math.abs(unmoved[0] - 2) < 1e-9 && Math.abs(unmoved[2] - 10) < 1e-9, "");

        // ---------------- combining arrivals
        Propagation.Result open = Propagation.unobstructed(src);
        check("unobstructed sound is untouched", open.gain == 1.0 && open.gainLF == 1.0 && open.gainHF == 1.0, "");
        Propagation.Result silent = Propagation.combine(lis, src, Propagation.list());
        check("no arrivals means silence", silent.gain == 0, "");

        waveChecks();
        blastChecks();
        earshotChecks();
        rainChecks();
        autoQualityChecks();
        structureChecks(db);
        extraChecks();
        voiceDopplerChecks();
        settingsChecks();

        System.out.println();
        System.out.println(failures == 0 ? "ALL CHECKS PASSED" : failures + " CHECK(S) FAILED");
        if (failures > 0) System.exit(1);
    }

    // ---------------- sound through the blocks themselves

    /** A floor at y = 10 (one block thick, as wide as you like) with an optional layer on top at y = 11. */
    static final class FloorWorld implements StructureBorne.World {
        AcousticMaterial floor, layer;
        boolean sealed = false;
        /** Blocks of the floor replaced by something else: x from, x to, material. */
        int stripFrom = 1, stripTo = 0;
        AcousticMaterial strip;

        @Override
        public AcousticMaterial solidAt(int x, int y, int z) {
            if (Math.abs(x) > 40 || Math.abs(z) > 40) return null;
            if (y == 10) return x >= stripFrom && x <= stripTo ? strip : floor;
            if (y == 11) return layer;
            return null;
        }

        @Override
        public boolean segmentClear(double ax, double ay, double az, double bx, double by, double bz) {
            if (sealed) return false;
            double top = layer == null ? 11 : 12;
            return (ay < 10 && by < 10) || (ay > top && by > top);
        }
    }

    static void structureChecks(AcousticDatabase db) {
        AcousticMaterial stone = db.material("dense_stone"), planks = db.material("wood_planks"), wool = db.material("wool"), sand = db.material("sand");

        check("steps, pistons and explosions shake the blocks", StructureBorne.coupling("minecraft:block.stone.step") == 1.0
                && StructureBorne.coupling("minecraft:block.piston.extend") == 1.0 && StructureBorne.coupling("minecraft:entity.generic.explode") == 1.0
                && StructureBorne.coupling("minecraft:entity.player.big_fall") == 1.0 && StructureBorne.coupling("minecraft:block.wood.break") == 1.0, "");
        check("voices, animals and music do not", StructureBorne.coupling("minecraft:entity.cow.ambient") == 0 && StructureBorne.coupling("minecraft:music.game") == 0
                && StructureBorne.coupling("minecraft:entity.villager.yes") == 0, "");
        check("a door knocks less than a step, a note block less again", StructureBorne.coupling("minecraft:block.wooden_door.close") == 0.7
                && StructureBorne.coupling("minecraft:block.note_block.bass") == 0.1, "");

        check("shaking crosses stone to stone without loss", StructureBorne.crossingLossDb(stone, stone) == 0, "");
        check("stone to planks loses a few dB", StructureBorne.crossingLossDb(stone, planks) > 1.5 && StructureBorne.crossingLossDb(stone, planks) < 9,
                String.format("(%.1f dB)", StructureBorne.crossingLossDb(stone, planks)));
        check("stone to wool loses nearly everything", StructureBorne.crossingLossDb(stone, wool) > 25, String.format("(%.1f dB)", StructureBorne.crossingLossDb(stone, wool)));
        check("crossing loses the same in either direction", StructureBorne.crossingLossDb(stone, sand) == StructureBorne.crossingLossDb(sand, stone), "");
        check("stone soaks up almost nothing, sand soaks up treble", StructureBorne.dampingDb(stone, 3) < 0.05
                && StructureBorne.dampingDb(sand, 0) < 1.0 && StructureBorne.dampingDb(sand, 4) > 8, String.format("(sand %.1f dB a block at 63 Hz, %.1f at 1 kHz)", StructureBorne.dampingDb(sand, 0), StructureBorne.dampingDb(sand, 4)));

        // someone walking on the floor above
        FloorWorld w = new FloorWorld();
        w.floor = stone;
        double[] step = {5.5, 11.0, 5.5}, below = {5.5, 8.6, 5.5};
        StructureBorne.Path thud = StructureBorne.find(w, step, below, 1.0, 3000, 24);
        check("a step on a stone floor is heard in the room below", thud != null && thud.cells.length == 1 && thud.from[1] < 10, "");
        near("as a thud 12 dB down at 63 Hz", db(thud.energy[0]), -StructureBorne.BASE_DB, 0.01);
        check("which is nearly all bass", thud.energy[0] > thud.energy[2] && thud.energy[2] > 10 * thud.energy[4] && thud.energy[4] > 10 * thud.energy[6], "");
        check("and arrives through the air from the ceiling", Math.abs(thud.airLength - 1.35) < 0.01 && thud.seconds > thud.airLength / 343.0, "");

        w.floor = planks;
        StructureBorne.Path onPlanks = StructureBorne.find(w, step, below, 1.0, 3000, 24);
        check("a plank floor thuds louder than a stone one", db(onPlanks.energy[0]) > db(thud.energy[0]) + 4 && db(onPlanks.energy[0]) < db(thud.energy[0]) + 6.01,
                String.format("(%.1f dB louder)", db(onPlanks.energy[0]) - db(thud.energy[0])));

        w.floor = stone;
        w.layer = wool;
        StructureBorne.Path onWool = StructureBorne.find(w, new double[]{5.5, 12.0, 5.5}, below, 1.0, 3000, 24);
        check("wool on the floor takes at least 25 dB off the thud", onWool != null && db(onWool.energy[0]) < db(thud.energy[0]) - 25,
                String.format("(%.1f dB)", db(onWool.energy[0]) - db(thud.energy[0])));
        w.layer = null;

        check("a sound in mid air shakes nothing", StructureBorne.find(w, new double[]{5.5, 13.5, 5.5}, below, 1.0, 3000, 24) == null, "");
        check("a sound that only moves air is left out", StructureBorne.find(w, step, below, 0.0, 3000, 24) == null, "");
        near("a door's knock is 1.5 dB weaker than a step", db(StructureBorne.find(w, step, below, 0.7, 3000, 24).energy[0]), db(thud.energy[0]) - 1.55, 0.01);

        w.sealed = true;
        check("no surface in view of the listener means no thud", StructureBorne.find(w, step, below, 1.0, 3000, 24) == null, "");
        w.sealed = false;

        // a listener well off to the side: the shaking has to travel along the floor or the sound through the air
        double[] aside = {25.5, 8.6, 5.5};
        StructureBorne.Path along = StructureBorne.find(w, step, aside, 1.0, 6000, 24);
        check("a listener 20 blocks along still gets it, over a longer way", along != null && along.solidLength + along.airLength > 19.9, "");

        // sand let into the floor all round the step soaks the shaking up
        w.stripFrom = -40;
        w.stripTo = 40;
        w.strip = sand;
        StructureBorne.Path onSand = StructureBorne.find(w, step, below, 1.0, 3000, 24);
        check("the same step on sand: no lightness bonus, and nothing to cross", onSand != null && Math.abs(db(onSand.energy[0]) - db(thud.energy[0])) < 0.01, "");
        w.stripFrom = 6;
        w.stripTo = 9;
        w.sealed = false;
        StructureBorne.Path pastSand = StructureBorne.find(new StructureBorne.World() {
            @Override public AcousticMaterial solidAt(int x, int y, int z) { return w.solidAt(x, y, z); }
            // only the floor beyond the sand is in view of the listener
            @Override public boolean segmentClear(double ax, double ay, double az, double bx, double by, double bz) { return ax > 10 && ay < 10; }
        }, step, new double[]{12.5, 8.6, 5.5}, 1.0, 6000, 24);
        check("four blocks of sand in the way cost at least 15 dB, and more in the treble", pastSand != null && db(pastSand.energy[0]) < db(thud.energy[0]) - 15
                && db(thud.energy[4]) - db(pastSand.energy[4]) > db(thud.energy[0]) - db(pastSand.energy[0]) + 10,
                pastSand == null ? "" : String.format("(%.1f dB at 63 Hz, %.1f dB at 1 kHz)", db(pastSand.energy[0]) - db(thud.energy[0]), db(pastSand.energy[4]) - db(thud.energy[4])));
    }

    // ---------------- the settings file

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @interface Saved {}

    enum Level { LOW, MIDDLE, HIGH }

    static class SampleSettings {
        @Saved public boolean wavePhysics = false;
        @Saved public float wallStrength = 1.0f;
        @Saved public double bounce = 0.9;
        @Saved public int rays = 100;
        @Saved public Level qualityPreset = Level.MIDDLE;
        @Saved public Level debug = Level.LOW;
        @Saved public String note = "";
        @Saved public List<String> soundBlacklist = new java.util.ArrayList<>();
        public int notSaved = 7;
        static int shared = 3;
    }

    static void settingsChecks() {
        // The looser form older files are in: notes, names without quotes, single quotes, commas after the last entry.
        String old = "// Wavefront settings\n{\n  wavePhysics: true, // on\n  \"wallStrength\": 0.75,\n  /* a block\n     note */\n"
                + "  quality_preset: \"HIGH\",\n  rays: 500,\n  bounce: .5,\n  debug: MIDDLE,\n  note: 'it\\'s \\u0041 \"test\"',\n"
                + "  soundBlacklist: ['minecraft:a', \"b\",],\n  unknownThing: {deep: [1, 2,],},\n  notSaved: 99,\n}\n";
        SampleSettings read = new SampleSettings();
        int set = wavefront.config.SettingsFile.apply(read, wavefront.config.SettingsFile.parse(old), Saved.class);
        check("an older, looser settings file is read in full", set == 8 && read.wavePhysics && read.wallStrength == 0.75f && read.rays == 500 && read.bounce == 0.5,
                "(" + set + " settings)");
        check("a choice is read by name, with or without quotes", read.qualityPreset == Level.HIGH && read.debug == Level.MIDDLE, "");
        check("a name is found whether written qualityPreset or quality_preset", read.qualityPreset == Level.HIGH, "");
        check("text keeps its quotes and special characters", read.note.equals("it's A \"test\""), "(" + read.note + ")");
        check("a list is read, ignoring the comma after its last entry", read.soundBlacklist.equals(List.of("minecraft:a", "b")), "");
        check("names the mod does not know, and fields that are not settings, are left alone", read.notSaved == 7 && SampleSettings.shared == 3, "");

        String written = wavefront.config.SettingsFile.write(read, Saved.class);
        SampleSettings again = new SampleSettings();
        wavefront.config.SettingsFile.apply(again, wavefront.config.SettingsFile.parse(written), Saved.class);
        check("what is written reads back the same", again.wavePhysics == read.wavePhysics && again.wallStrength == read.wallStrength && again.bounce == read.bounce
                && again.rays == read.rays && again.qualityPreset == read.qualityPreset && again.debug == read.debug && again.note.equals(read.note)
                && again.soundBlacklist.equals(read.soundBlacklist), "");
        check("the written file is plain enough for any reader", written.contains("\"wavePhysics\": true") && !written.contains("notSaved") && !written.contains("shared"), "");

        SampleSettings careful = new SampleSettings();
        int partly = wavefront.config.SettingsFile.apply(careful, wavefront.config.SettingsFile.parse("{rays: \"many\", qualityPreset: \"GONE\", wallStrength: 2.5, wavePhysics: null}"), Saved.class);
        check("a value of the wrong kind leaves that one setting at its default", partly == 1 && careful.rays == 100 && careful.qualityPreset == Level.MIDDLE
                && careful.wallStrength == 2.5f && !careful.wavePhysics, "(" + partly + " set)");

        boolean refused = false;
        try {
            wavefront.config.SettingsFile.parse("{wavePhysics: true, rays");
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        check("a file that breaks off half way is refused, not half read", refused, "");
        boolean notAList = false;
        try {
            wavefront.config.SettingsFile.parse("[1, 2, 3]");
        } catch (IllegalArgumentException e) {
            notAList = true;
        }
        check("a file that is not names and values is refused", notAList, "");

        try {
            java.nio.file.Path folder = java.nio.file.Files.createTempDirectory("wavefront-settings");
            java.nio.file.Path file = folder.resolve("config").resolve("Wavefront.json5");
            wavefront.config.SettingsFile<SampleSettings> first = new wavefront.config.SettingsFile<>(SampleSettings.class, Saved.class, () -> file);
            check("with no file yet, loading writes one with the defaults", first.load() && java.nio.file.Files.isRegularFile(file) && first.instance().rays == 100, "");
            first.instance().rays = 321;
            first.instance().soundBlacklist.add("minecraft:block.note_block.bass");
            first.save();
            wavefront.config.SettingsFile<SampleSettings> second = new wavefront.config.SettingsFile<>(SampleSettings.class, Saved.class, () -> file);
            check("saved settings are there the next time", second.load() && second.instance().rays == 321 && second.instance().soundBlacklist.size() == 1, "");
            java.nio.file.Files.writeString(file, "{ this is not a settings file");
            wavefront.config.SettingsFile<SampleSettings> third = new wavefront.config.SettingsFile<>(SampleSettings.class, Saved.class, () -> file);
            check("a damaged file is reported and the defaults are kept", !third.load() && third.instance().rays == 100, "");
            check("and the damaged file is not overwritten by loading", java.nio.file.Files.readString(file).startsWith("{ this is not"), "");
        } catch (java.io.IOException e) {
            check("the settings file tests could use a temporary folder", false, e.toString());
        }
    }

    static void voiceDopplerChecks() {
        double[] me = {0, 0, 0}, them = {20, 0, 0}, still = {0, 0, 0};
        near("nobody moving: no change in pitch", VoiceDoppler.pitch(me, them, still, still, 343, 1), 1.0, 1e-12);
        near("a speaker coming at 30 blocks a second is 9.6 percent higher", VoiceDoppler.pitch(me, them, still, new double[]{-30, 0, 0}, 343, 1), 343.0 / 313.0, 1e-9);
        near("going away at 30 it is 8 percent lower", VoiceDoppler.pitch(me, them, still, new double[]{30, 0, 0}, 343, 1), 343.0 / 373.0, 1e-9);
        near("sprinting towards a speaker raises them 1.6 percent", VoiceDoppler.pitch(me, them, new double[]{5.6, 0, 0}, still, 343, 1), 348.6 / 343.0, 1e-9);
        near("moving sideways changes nothing", VoiceDoppler.pitch(me, them, new double[]{0, 0, 9}, new double[]{0, 12, 0}, 343, 1), 1.0, 1e-12);
        check("under water the same movement shifts about four times less", VoiceDoppler.pitch(me, them, still, new double[]{-30, 0, 0}, 1447, 1) - 1 < 0.3 * (343.0 / 313.0 - 1), "");
        near("strength 0 turns it off", VoiceDoppler.pitch(me, them, still, new double[]{-30, 0, 0}, 343, 0), 1.0, 1e-12);
        check("double strength shifts more", VoiceDoppler.pitch(me, them, still, new double[]{-30, 0, 0}, 343, 2) > 343.0 / 313.0 + 0.05, "");
        check("no voice is shifted beyond the limits", VoiceDoppler.pitch(me, them, still, new double[]{-400, 0, 0}, 343, 1) == VoiceDoppler.HIGHEST
                && VoiceDoppler.pitch(me, them, still, new double[]{4000, 0, 0}, 343, 1) == VoiceDoppler.LOWEST, "");

        near("with plenty of voice waiting a rise is applied in full", VoiceDoppler.guarded(1.09, 5), 1.09, 1e-12);
        near("with one piece left it is not applied at all", VoiceDoppler.guarded(1.09, 1), 1.0, 1e-12);
        check("in between it is eased off", VoiceDoppler.guarded(1.09, 2) > 1.0 && VoiceDoppler.guarded(1.09, 2) < VoiceDoppler.guarded(1.09, 3), "");
        near("a drop is applied in full while there is room", VoiceDoppler.guarded(0.92, 5), 0.92, 1e-12);
        near("and not at all once voice has piled up", VoiceDoppler.guarded(0.92, 14), 1.0, 1e-12);

        VoiceDoppler.Tracker tracker = new VoiceDoppler.Tracker();
        double[] v = null;
        long t = 1_000_000_000L;
        // 2 seconds of someone moving at 30 blocks a second along x, positions arriving 50 times a second but changing 20 times a second
        for (int i = 0; i < 100; i++, t += 20_000_000L) v = tracker.update(Math.floor(i * 20 / 50.0) * 1.5, 64, 0, t);
        check("a speaker's speed is measured from where their voice comes from", Math.abs(v[0] - 30) < 3 && Math.abs(v[1]) < 1e-9, String.format("(%.1f blocks a second)", v[0]));
        v = tracker.update(5000, 64, 0, t);
        for (int i = 0; i < 10; i++, t += 20_000_000L) v = tracker.update(5000, 64, 0, t);
        check("a teleport is not taken for movement", Math.abs(v[0]) < 1e-9, String.format("(%.1f)", v[0]));
        v = tracker.update(0, 64, 0, t + 2_000_000_000L);
        check("after a silence the measuring starts afresh", v[0] == 0, "");
    }

    static void extraChecks() {
        // ---- guessing how open an unknown block is from its texture
        check("a texture under a fifth see-through means a solid block", AcousticDatabase.fillFromOpenTexture(0.0) == -1 && AcousticDatabase.fillFromOpenTexture(0.19) == -1, "");
        near("a fifth see-through leaves two thirds solid", AcousticDatabase.fillFromOpenTexture(0.2), 0.66, 0.001);
        near("half see-through or more is as open as it gets", AcousticDatabase.fillFromOpenTexture(0.5), 0.15, 0.001);
        check("more holes never means more solid", AcousticDatabase.fillFromOpenTexture(0.9) == 0.15 && AcousticDatabase.fillFromOpenTexture(0.3) > AcousticDatabase.fillFromOpenTexture(0.4), "");
        check("a texture that could not be read means a solid block", AcousticDatabase.fillFromOpenTexture(Double.NaN) == -1, "");

        // ---- a thud through the blocks and the wave result add up
        double[] ones = {1, 1, 1, 1, 1, 1, 1, 1};
        List<Propagation.Arrival> clear = Propagation.list();
        clear.add(Propagation.straight(new double[]{10, 0, 0}, 10, ones.clone()));
        Propagation.Result inView = Propagation.combine(new double[]{0, 0, 0}, new double[]{10, 0, 0}, clear);
        double[] leak = {1e-3, 1e-3, 1e-3, 1e-4, 1e-5, 1e-5, 1e-5, 1e-5};
        double with = BassMix.mix(inView, leak, 10, 10, new double[]{0.37, 0.37}, null, new double[]{0.05, 0.03}, 1.0).bass[0];
        double without = BassMix.mix(inView, leak, 10, 10, new double[]{0.37, 0.37}, null, null, 1.0).bass[0];
        near("a thud through the blocks is added to what the wave carries", with - without, 0.05, 1e-9);
        near("the bass field shows no change on open ground", BassMix.relative(BassMix.OPEN_GROUND.clone(), null), 1.0, 1e-9);
        near("and measures against what is usual in an enclosed place", BassMix.relative(new double[]{50, 50}, new double[]{100, 100}), 0.5, 1e-9);
        check("with nothing known the bass field shows nothing", Double.isNaN(BassMix.relative(new double[]{Double.NaN, Double.NaN}, null)), "");
    }

    // ---------------- the wave simulation of bass

    static final float STONE = WaveGrid.admittanceFor(0.02);

    static double db(double energy) {
        return 10 * Math.log10(Math.max(energy, 1e-12));
    }

    /** A 32 x 20 x 32 block space with a stone floor 6 thick, and optionally a wall across it at x = 20. */
    static WaveGrid waveRoom(int n, int wallHeight, boolean doorway, WaveShape inDoorway) {
        WaveGrid g = new WaveGrid(0, 0, 0, 32, 20, 32, n);
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                for (int y = 0; y < 6; y++) g.setFull(x, y, z, STONE);
                if (x != 20) continue;
                for (int y = 6; y < 6 + wallHeight; y++) {
                    boolean opening = doorway && z == 16 && y < 8;
                    if (!opening) g.setFull(x, y, z, STONE);
                    else if (inDoorway != null) g.setShape(x, y, z, inDoorway, STONE);
                }
            }
        }
        g.build();
        return g;
    }

    /** The blast wave: nothing in the open, a rolling tail between walls, and never more than the caps allow. */
    /**
     * Why rain is moved to the top of the block it lands on. Flat ground, ears 1.62 above it,
     * and the 441 spots within 10 blocks sideways that the game picks rain sounds from.
     */
    static void rainChecks() {
        int blockedAsPlaced = 0, blockedOnTop = 0, spots = 0;
        for (int dx = -10; dx <= 10; dx++) {
            for (int dz = -10; dz <= 10; dz++) {
                spots++;
                int ownX = dx, ownZ = dz;
                int[] inTheWay = {0};
                // As the game places it: the centre of the ground block, which is its own block and does not count.
                VoxelLine.walk(0.5, 1.62, 0.5, dx + 0.5, -0.5, dz + 0.5, 200, (x, y, z) -> {
                    if (y < 0 && !(x == ownX && y == -1 && z == ownZ)) inTheWay[0]++;
                    return true;
                });
                if (inTheWay[0] > 0) blockedAsPlaced++;
                inTheWay[0] = 0;
                VoxelLine.walk(0.5, 1.62, 0.5, dx + 0.5, 0.05, dz + 0.5, 200, (x, y, z) -> {
                    if (y < 0) inTheWay[0]++;
                    return true;
                });
                if (inTheWay[0] > 0) blockedOnTop++;
            }
        }
        check("rain: placed inside the ground, most of it has earth between it and the ears", blockedAsPlaced > spots * 9 / 10,
                blockedAsPlaced + " of " + spots);
        check("rain: placed on top of the ground, none of it has", blockedOnTop == 0, blockedOnTop + " of " + spots);
    }

    static void earshotChecks() {
        check("earshot: rain 30 blocks overhead cannot be heard", Earshot.outOf(30, 0.2f, 16), "");
        check("earshot: rain 12 blocks away can", !Earshot.outOf(12, 0.2f, 16), "");
        check("earshot: just out of range still counts, in case the listener is walking towards it", !Earshot.outOf(20, 0.2f, 16), "");
        check("earshot: an explosion carries 64 blocks", !Earshot.outOf(60, 4f, 16) && Earshot.outOf(80, 4f, 16), "");
        check("earshot: a sound that says it carries further is believed", !Earshot.outOf(40, 1f, 48), "");
        check("earshot: thunder is never out of earshot", !Earshot.outOf(5000, 10000f, 16), "");
        check("earshot: thunder is heard everywhere, an explosion is not", Earshot.heardEverywhere(10000f) && !Earshot.heardEverywhere(4f), "");
    }

    /** A made-up recording: a tone that dies away (decay in seconds), optionally swelling in first (swell in seconds). */
    static short[] tone(int rate, double seconds, double hertz, double level, double decay, double swell) {
        short[] out = new short[(int) (rate * seconds)];
        for (int i = 0; i < out.length; i++) {
            double t = i / (double) rate;
            double v = level * Math.sin(2 * Math.PI * hertz * t) * Math.exp(-t / decay) * (swell > 0 ? Math.min(1.0, t / swell) : 1.0);
            out[i] = (short) Math.round(32767 * Math.max(-1.0, Math.min(1.0, v)));
        }
        return out;
    }

    /** The same recording with silence put in front of it. */
    static short[] late(short[] sound, int silence) {
        short[] out = new short[sound.length + silence];
        System.arraycopy(sound, 0, out, silence, sound.length);
        return out;
    }

    static void blastChecks() {
        float stone = WaveGrid.admittanceFor(0.02);
        int size = 33, tall = 21, floor = 9;
        // Open flat ground.
        WaveGrid open = new WaveGrid(0, 0, 0, size, tall, size, 1);
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) for (int y = 0; y < floor; y++) open.setFull(x, y, z, stone);
        open.build();
        double lx = 16.5, ly = floor + 1.62, lz = 16.5;
        BassField.Layer plain = open.solve(0, lx, ly, lz, 1, WaveGrid.SERIAL);
        BassField.Layer late = open.solve(0, lx, ly, lz, 1, WaveGrid.SERIAL, true);
        BassField without = new BassField(lx, ly, lz, plain), with = new BassField(lx, ly, lz, late).withBlast(late);
        check("blast: an ordinary run records nothing late", without.late(lx + 6, floor + 0.5, lz) == null, "");
        near("blast: recording the late part leaves the early part as it was", with.sample(lx + 6, floor + 0.5, lz)[0], without.sample(lx + 6, floor + 0.5, lz)[0], 1e-4);
        int copies = 0, spots = 0;
        for (int dx = -11; dx <= 11; dx += 2) for (int dz = -11; dz <= 11; dz += 2) for (int up = 0; up <= 4; up += 2) {
            double[] shares = with.late(lx + dx, floor + 0.5 + up, lz + dz);
            if (shares == null) continue;
            spots++;
            for (float c : BlastWave.copies(shares, 1.0, 1.0)) if (c > 0) copies++;
        }
        check("blast: open ground gives no blast wave anywhere", spots > 100 && copies == 0, "(" + spots + " spots, " + copies + " copies)");
        check("blast: nothing is said about the outermost blocks", with.late(lx + 15, floor + 0.5, lz) == null, "");

        // A closed stone room, 15 by 5 by 9.
        WaveGrid room = new WaveGrid(0, 0, 0, size, tall, size, 1);
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) for (int y = 0; y < tall; y++) {
            boolean air = Math.abs(x - 16) <= 7 && Math.abs(z - 16) <= 4 && y >= floor && y <= floor + 4;
            if (!air) room.setFull(x, y, z, stone);
        }
        room.build();
        BassField.Layer roomLate = room.solve(0, lx, ly, lz, 1, WaveGrid.SERIAL, true);
        BassField inRoom = new BassField(lx, ly, lz, roomLate).withBlast(roomLate);
        double[] shares = inRoom.late(lx + 5, floor + 0.5, lz);
        check("blast: a stone room keeps the bass coming", shares != null && shares[0] > 0.3 && shares[3] > 0.2,
                shares == null ? "(nothing)" : String.format("(%.2f %.2f %.2f %.2f)", shares[0], shares[1], shares[2], shares[3]));
        float[] made = BlastWave.copies(shares, 0.8, 1.0);
        double energy = 0;
        boolean capped = made.length == WaveGrid.LATE_ENDS.length;
        for (float c : made) {
            energy += c * c;
            capped &= c > 0 && c <= 0.8f + 1e-6;
        }
        check("blast: the room gets every copy, none louder than the bang's own bass", capped, java.util.Arrays.toString(made));
        check("blast: all copies together stay within the limit", energy <= BlastWave.MOST_ENERGY * 0.8 * 0.8 + 1e-6, String.format("(%.3f)", energy));
        check("blast: strength 0 gives none", BlastWave.copies(shares, 0.8, 0)[0] == 0f, "");
        check("blast: half strength gives quieter copies", BlastWave.copies(new double[]{0.4, 0, 0, 0}, 1.0, 0.5)[0] < BlastWave.copies(new double[]{0.4, 0, 0, 0}, 1.0, 1.0)[0], "");
        check("blast: an unknown spot gives none", BlastWave.copies(null, 0.8, 1.0).length == 0, "");

        check("blast: an explosion is a bang", BlastWave.isBlast("minecraft:entity.generic.explode", 4f, true), "");
        check("blast: thunder is a bang", BlastWave.isBlast("minecraft:entity.lightning_bolt.thunder", 10000f, true), "");
        check("blast: a firework blast is a bang", BlastWave.isBlast("minecraft:entity.firework_rocket.large_blast", 20f, true), "");
        check("blast: a footstep is not", !BlastWave.isBlast("minecraft:block.stone.step", 0.15f, true), "");
        check("blast: a bell is not", !BlastWave.isBlast("minecraft:block.bell.use", 2f, true), "");
        check("blast: an unknown sound from another mod counts if it is loud enough", BlastWave.isBlast("somemod:cannon.fire", 6f, true), "");
        check("blast: music never counts", !BlastWave.isBlast("minecraft:music_disc.cat", 4f, false), "");

        // ---- telling a bang by listening to it
        int rate = 44100;
        SoundShape.Measure boom = SoundShape.measure(tone(rate, 1.5, 60, 0.5, 0.3, 0), 1, rate);
        SoundShape.Measure click = SoundShape.measure(tone(rate, 0.3, 3000, 0.8, 0.005, 0), 1, rate);
        SoundShape.Measure swell = SoundShape.measure(tone(rate, 1.5, 60, 0.8, 100, 0.5), 1, rate);
        SoundShape.Measure thump = SoundShape.measure(tone(rate, 0.5, 100, 0.15, 0.08, 0), 1, rate);
        check("shape: a low boom is sudden and has bass", boom.sudden() > 0.99 && boom.bass() > 0.15 && boom.bass() < 0.35,
                String.format("sudden %.2f bass %.3f", boom.sudden(), boom.bass()));
        check("shape: a click is sudden but has no bass", click.sudden() > 0.99 && click.bass() < 0.01, String.format("bass %.4f", click.bass()));
        check("shape: a swelling tone has bass but is not sudden", swell.sudden() == 0.0 && swell.bass() > 0.1,
                String.format("attack %.0f ms bass %.3f", swell.attack() * 1000, swell.bass()));
        check("shape: silence measures as nothing", SoundShape.measure(new short[rate], 1, rate).bang(4f) == 0.0, "");
        check("shape: starting late makes no difference",
                Math.abs(SoundShape.measure(late(tone(rate, 1.5, 60, 0.5, 0.3, 0), rate / 5), 1, rate).bass() - boom.bass()) < 0.01, "");
        short[] both = new short[2 * rate * 3 / 2];
        short[] one = tone(rate, 1.5, 60, 0.5, 0.3, 0);
        for (int i = 0; i < one.length; i++) { both[2 * i] = one[i]; both[2 * i + 1] = one[i]; }
        check("shape: the same sound on two channels measures the same", Math.abs(SoundShape.measure(both, 2, rate).bass() - boom.bass()) < 0.005, "");
        check("shape: and so it does recorded at half the rate",
                Math.abs(SoundShape.measure(tone(rate / 2, 1.5, 60, 0.5, 0.3, 0), 1, rate / 2).bass() - boom.bass()) < 0.01, "");

        check("bang: the boom at an explosion's volume is a full bang", boom.bang(4f) == 1.0, "" + boom.bang(4f));
        check("bang: at a quarter of that volume it is none", boom.bang(1f) == 0.0, "" + boom.bang(1f));
        double part = boom.bang(2.5f);
        check("bang: in between it is a part-bang", part > 0.1 && part < 0.9, "" + part);
        check("bang: a click is none however loud", click.bang(64f) == 0.0, "");
        check("bang: a swelling horn is none however loud", swell.bang(64f) == 0.0, "");
        check("bang: a quiet thump is none", thump.bang(1f) == 0.0, "");
        // The raid horn recording that starts most suddenly, as measured from the game's files: attack 16 ms, bass 0.083.
        check("bang: a raid horn is none, even at its volume of 64", new SoundShape.Measure(0.9, 0.016, 0.083).bang(64f) == 0.0, "");
        // The game's four explosion recordings, as measured: bass 0.206, 0.240, 0.238, 0.252, all starting within 3 ms.
        check("bang: every one of the game's explosions is a full bang",
                new SoundShape.Measure(0.9, 0.001, 0.206).bang(4f) == 1.0 && new SoundShape.Measure(0.9, 0.003, 0.240).bang(4f) == 1.0, "");
        check("bang: measured, a loud horn from another mod no longer counts", BlastWave.bang("somemod:horn", 16f, true, swell) == 0.0, "");
        check("bang: measured, a cannon from another mod counts", BlastWave.bang("somemod:cannon.fire", 6f, true, boom) == 1.0, "");
        check("bang: not measured, the cannon still counts by loudness", BlastWave.bang("somemod:cannon.fire", 6f, true, null) == 1.0, "");
        check("bang: thunder counts by name even though it swells", BlastWave.bang("minecraft:entity.lightning_bolt.thunder", 10000f, true, swell) == 1.0, "");
        check("bang: a smaller bang makes a smaller blast wave",
                BlastWave.copies(new double[]{0.9, 0.9, 0.9, 0.9}, 0.8, 1.0 * 0.5)[0] < BlastWave.copies(new double[]{0.9, 0.9, 0.9, 0.9}, 0.8, 1.0)[0], "");
        check("bang: music never counts, measured or not", BlastWave.bang("somemod:song", 6f, false, boom) == 0.0, "");
    }

    /** Automatic Quality: steps down fast, up slowly, and learns when stepping up was a mistake. */
    static void autoQualityChecks() {
        wavefront.config.AutoQuality.Second fine = new wavefront.config.AutoQuality.Second(0.4, 1.0, 0.02, 60, 60);
        wavefront.config.AutoQuality.Second heavy = new wavefront.config.AutoQuality.Second(4.0, 9.0, 0.05, 60, 60);
        wavefront.config.AutoQuality.Second spike = new wavefront.config.AutoQuality.Second(0.5, 20.0, 0.02, 60, 60);
        wavefront.config.AutoQuality.Second lowFpsNotUs = new wavefront.config.AutoQuality.Second(0.4, 1.0, 0.02, 25, 60);
        wavefront.config.AutoQuality.Second lowFpsBusy = new wavefront.config.AutoQuality.Second(0.4, 1.0, 0.30, 25, 60);
        wavefront.config.AutoQuality.Second middling = new wavefront.config.AutoQuality.Second(2.0, 4.0, 0.02, 60, 60);
        check("auto quality: time on the game thread counts as in the way", wavefront.config.AutoQuality.inTheWay(heavy), "");
        check("auto quality: so does one long tick", wavefront.config.AutoQuality.inTheWay(spike), "");
        check("auto quality: low frame rate with the mod idle does not", !wavefront.config.AutoQuality.inTheWay(lowFpsNotUs), "");
        check("auto quality: low frame rate with the mod busy does", wavefront.config.AutoQuality.inTheWay(lowFpsBusy), "");

        wavefront.config.AutoQuality auto = new wavefront.config.AutoQuality();
        for (int i = 0; i < 60; i++) auto.next(fine);
        check("auto quality: stays at full while all is well", auto.level() == 0, "");
        for (int i = 0; i < 60; i++) auto.next(lowFpsNotUs);
        check("auto quality: stays at full when the frame rate is low for another reason", auto.level() == 0, "");
        auto.next(heavy);
        check("auto quality: one bad second is not enough", auto.level() == 0, "");
        auto.next(heavy);
        check("auto quality: two bad seconds step down once", auto.level() == 1, "");
        for (int i = 0; i < 10; i++) auto.next(heavy);
        check("auto quality: it never goes below the lightest", auto.level() == 2, "");
        for (int i = 0; i < 30; i++) auto.next(middling);
        check("auto quality: neither bad nor calm leaves it where it is", auto.level() == 2, "");
        for (int i = 0; i < 9; i++) auto.next(fine);
        check("auto quality: nine calm seconds are not enough to step up", auto.level() == 2, "");
        auto.next(fine);
        check("auto quality: ten are", auto.level() == 1, "");
        auto.next(heavy);
        auto.next(heavy);
        check("auto quality: trouble straight after stepping up steps down again", auto.level() == 2, "");
        check("auto quality: and doubles the wait", auto.waitSeconds() == 20, "(" + auto.waitSeconds() + ")");
        for (int i = 0; i < 19; i++) auto.next(fine);
        check("auto quality: so nineteen calm seconds are now not enough", auto.level() == 2, "");
        auto.next(fine);
        check("auto quality: twenty are", auto.level() == 1, "");
        for (int i = 0; i < 100; i++) auto.next(fine);
        check("auto quality: left alone it climbs back to full", auto.level() == 0, "");
        check("auto quality: and a step up that held puts the wait back to normal", auto.waitSeconds() == 10, "(" + auto.waitSeconds() + ")");
        auto.next(heavy);
        auto.next(heavy);
        auto.reset();
        check("auto quality: switching it off goes straight back to full", auto.level() == 0, "");
    }

    static void waveChecks() {
        // ---- how blocks that are not full cubes sit in the grid
        double[][] door = {{0, 0, 0, 0.1875, 1, 1}}, pane = {{0.4375, 0, 0, 0.5625, 1, 1}}, slab = {{0, 0, 0, 1, 0.5, 1}};
        double[][] carpet = {{0, 0, 0, 1, 0.0625, 1}}, post = {{0.375, 0, 0.375, 0.625, 1, 0.625}}, stairs = {{0, 0, 0, 1, 0.5, 1}, {0.5, 0.5, 0, 1, 1, 1}};
        WaveGrid g = new WaveGrid(0, 0, 0, 3, 3, 3, 1);
        g.setShape(1, 1, 1, WaveShape.of(door, 1), STONE);
        g.build();
        check("a door fills no cell at 1 cell per block", g.isOpen(1.5, 1.5, 1.5), "");
        check("a door closes the way through it and leaves the other sides open", g.mask[(2 * 5 + 2) * 5 + 2] == (63 & ~1) && (g.mask[(2 * 5 + 2) * 5 + 1] & 2) == 0,
                "(mask " + g.mask[(2 * 5 + 2) * 5 + 2] + ")");
        g = new WaveGrid(0, 0, 0, 3, 3, 3, 2);
        g.setShape(1, 1, 1, WaveShape.of(pane, 2), STONE);
        g.build();
        check("a glass pane in the middle of a block closes the way across it", g.isOpen(1.25, 1.5, 1.5) && g.isOpen(1.75, 1.5, 1.5)
                && (g.mask[(3 * 8 + 3) * 8 + 3] & 2) == 0 && (g.mask[(3 * 8 + 3) * 8 + 4] & 1) == 0, "");
        check("a fence post leaves everything open", WaveShape.of(post, 1).open && WaveShape.of(post, 2).open, "");
        g = new WaveGrid(0, 0, 0, 3, 3, 3, 2);
        g.setShape(1, 1, 1, WaveShape.of(slab, 2), STONE);
        g.setShape(0, 1, 1, WaveShape.of(stairs, 2), STONE);
        g.setShape(2, 1, 1, WaveShape.of(carpet, 2), STONE);
        g.build();
        check("a slab fills its lower half and leaves the upper half open", !g.isOpen(1.25, 1.25, 1.25) && g.isOpen(1.25, 1.75, 1.25), "");
        check("stairs fill the step and leave the open quarter", !g.isOpen(0.75, 1.75, 1.25) && g.isOpen(0.25, 1.75, 1.25), "");
        check("a carpet takes up no room", g.isOpen(2.25, 1.25, 1.25) && (g.mask[(3 * 8 + 3) * 8 + 5] & 8) != 0, "");

        // ---- open air: the same at every distance and in every direction
        double worst = 0;
        for (int n = 1; n <= 2; n++) {
            WaveGrid open = new WaveGrid(0, 0, 0, 32, 20, 32, n);
            open.build();
            BassField field = open.solveAll(16.5, 10.5, 16.5, n, 1, WaveGrid.SERIAL);
            for (double[] p : new double[][]{{20.5, 10.5, 16.5}, {28.5, 10.5, 16.5}, {16.5, 3.5, 16.5}, {24.5, 16.5, 24.5}, {26.5, 10.5, 26.5}, {21.3, 13.1, 12.2}}) {
                for (double v : field.sample(p[0], p[1], p[2])) worst = Math.max(worst, Math.abs(db(v)));
            }
            if (n == 1) check("one cell per block gives one band", field.bands() == 1, "");
        }
        check("open air comes out as open air, within 2 dB at any distance and direction", worst < 2.0, String.format("(worst %.2f dB)", worst));

        WaveGrid nearGrid = new WaveGrid(0, 0, 0, 16, 16, 16, 2);
        nearGrid.build();
        double[] beside = nearGrid.solveAll(8.25, 8.25, 8.25, 2, 1, WaveGrid.SERIAL).sample(9.25, 8.75, 8.25);
        check("a source right beside the listener in open air comes out as open air", Math.abs(db(beside[0])) < 1.0 && Math.abs(db(beside[1])) < 1.0,
                String.format("(63 Hz %.2f dB, 125 Hz %.2f dB)", db(beside[0]), db(beside[1])));

        // ---- hard ground: the bounce off the ground adds to the direct sound
        BassField ground = waveRoom(2, 0, false, null).solveAll(8.5, 7.62, 16.5, 2, 1, WaveGrid.SERIAL);
        double[] onGround = ground.sample(16.5, 6.5, 16.5);
        check("over hard ground bass is 3.5 to 6.5 dB above open air", db(onGround[0]) > 3.5 && db(onGround[0]) < 6.5 && db(onGround[1]) > 3.5 && db(onGround[1]) < 6.5,
                String.format("(63 Hz %.1f dB, 125 Hz %.1f dB)", db(onGround[0]), db(onGround[1])));
        double[] coarseGround = waveRoom(1, 0, false, null).solveAll(8.5, 7.62, 16.5, 1, 1, WaveGrid.SERIAL).sample(16.5, 6.5, 16.5);
        near("the open-ground reference matches the coarse simulation at 63 Hz", db(coarseGround[0]), db(BassMix.OPEN_GROUND[0]), 1.0);
        near("the open-ground reference matches the simulation at 63 Hz", db(onGround[0]), db(BassMix.OPEN_GROUND[0]), 1.0);
        near("the open-ground reference matches the simulation at 125 Hz", db(onGround[1]), db(BassMix.OPEN_GROUND[1]), 1.0);
        // Room resonance: 250 Hz on quarter-block cells.
        WaveGrid quarterOpen = new WaveGrid(0, 0, 0, 16, 12, 16, 4);
        quarterOpen.build();
        BassField quarterAir = new BassField(8.5, 6.5, 8.5, null, null, quarterOpen.solve(2, 8.5, 6.5, 8.5, 1, WaveGrid.SERIAL));
        double quarterWorst = 0;
        for (double[] p : new double[][]{{11.5, 6.5, 8.5}, {14.5, 6.5, 8.5}, {8.5, 2.5, 8.5}, {12.5, 9.5, 12.5}, {10.3, 8.1, 5.2}}) {
            quarterWorst = Math.max(quarterWorst, Math.abs(db(quarterAir.sample(p[0], p[1], p[2])[2])));
        }
        check("250 Hz on quarter-block cells: open air comes out as open air, within 2 dB", quarterWorst < 2.0, String.format("(worst %.2f dB)", quarterWorst));
        double quarterGround = new BassField(8.5, 7.62, 16.5, null, null, waveRoom(4, 0, false, null).solve(2, 8.5, 7.62, 16.5, 1, WaveGrid.SERIAL)).sample(16.5, 6.5, 16.5)[2];
        near("the open-ground reference matches the simulation at 250 Hz", db(quarterGround), db(BassMix.OPEN_GROUND[2]), 1.0);

        // ---- a wall to the ceiling: sealed, then with a doorway, then with the doorway shut
        double[] src = {26.5, 6.5, 16.5};
        double[] lis = {14.5, 7.62, 16.5};
        check("behind a sealed wall nothing is known, so the wall figures stand",
                waveRoom(2, 14, false, null).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2]) == null, "");
        double[] through = waveRoom(2, 14, true, null).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2]);
        double[] openRoom = waveRoom(2, 0, false, null).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2]);
        check("a doorway lets bass through, less than with no wall", through != null && through[0] < openRoom[0] && through[1] < openRoom[1] && db(through[0]) > -20,
                String.format("(63 Hz %.1f dB, 125 Hz %.1f dB; no wall %.1f, %.1f)", db(through[0]), db(through[1]), db(openRoom[0]), db(openRoom[1])));
        check("the lower the note, the more of it gets through the doorway", through[0] > through[1], "");
        check("glass panes in the doorway seal it", waveRoom(2, 14, true, WaveShape.of(pane, 2)).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2]) == null, "");
        check("a door in the doorway seals it", waveRoom(1, 14, true, WaveShape.of(door, 1)).solveAll(lis[0], lis[1], lis[2], 1, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2]) == null, "");
        check("a fence in the doorway changes nothing", Math.abs(db(waveRoom(2, 14, true, WaveShape.of(post, 2)).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL).sample(src[0], src[1], src[2])[0]) - db(through[0])) < 0.01, "");
        double[] back = waveRoom(2, 14, true, null).solveAll(src[0], src[1], src[2], 2, 1, WaveGrid.SERIAL).sample(lis[0], lis[1], lis[2]);
        check("from A to B is the same as from B to A, within 1 dB", Math.abs(db(back[0]) - db(through[0])) < 1.0 && Math.abs(db(back[1]) - db(through[1])) < 1.0,
                String.format("(63 Hz %.1f against %.1f dB, 125 Hz %.1f against %.1f dB)", db(through[0]), db(back[0]), db(through[1]), db(back[1])));

        // ---- a wall 6 high: bass bends over the top
        BassField over = waveRoom(2, 6, false, null).solveAll(lis[0], lis[1], lis[2], 2, 1, WaveGrid.SERIAL);
        double[] close = over.sample(22.5, 6.5, 16.5), far = over.sample(29.5, 6.5, 16.5);
        check("behind a wall 6 high bass is at least 8 dB down on open ground", db(close[0]) < db(onGround[0]) - 8 && db(close[1]) < db(onGround[1]) - 8,
                String.format("(63 Hz %.1f dB, 125 Hz %.1f dB)", db(close[0]), db(close[1])));
        check("further behind the wall the shadow fills in", far[0] > close[0] && far[1] > close[1],
                String.format("(63 Hz %.1f then %.1f dB)", db(close[0]), db(far[0])));

        // ---- splitting the work over threads changes nothing
        WaveGrid.Runner two = (parts, body) -> java.util.stream.IntStream.range(0, parts).parallel().forEach(body::accept);
        double[] split = waveRoom(2, 6, false, null).solveAll(lis[0], lis[1], lis[2], 2, 4, two).sample(22.5, 6.5, 16.5);
        check("splitting the work over threads gives exactly the same answer", split[0] == close[0] && split[1] == close[1], "");

        // ---- odd places for the listener
        check("a listener outside the grid gets no field", waveRoom(1, 0, false, null).solveAll(40, 8, 16, 1, 1, WaveGrid.SERIAL) == null, "");
        check("a listener inside a solid block is moved to the nearest air", waveRoom(1, 0, false, null).solveAll(8.5, 5.8, 16.5, 1, 1, WaveGrid.SERIAL) != null, "");
        check("a source buried in stone has no wave result", ground.sample(16.5, 2.5, 16.5) == null, "");
        check("a block sound starts inside its own block and is read from the air round it", ground.sample(16.5, 5.5, 16.5) != null, "");

        // ---- turning the wave result into filter settings
        double[] ones = {1, 1, 1, 1, 1, 1, 1, 1};
        List<Propagation.Arrival> clear = Propagation.list();
        clear.add(Propagation.straight(new double[]{10, 0, 0}, 10, ones.clone()));
        Propagation.Result inView = Propagation.combine(new double[]{0, 0, 0}, new double[]{10, 0, 0}, clear);
        BassMix.Result plain = BassMix.mix(inView, ones, 10, 10, null, null, 1.0);
        check("a sound in plain view with no wave result is left alone", plain.gainLF == 1.0 && plain.send == 0.0 && !plain.usedWave, "");
        BassMix.Result onOpenGround = BassMix.mix(inView, ones, 10, 10, BassMix.OPEN_GROUND.clone(), null, 1.0);
        check("on open flat ground the wave result changes nothing", Math.abs(onOpenGround.gainLF - 1.0) < 1e-9 && onOpenGround.send < 1e-9 && onOpenGround.usedWave, "");
        BassMix.Result inTheAir = BassMix.mix(inView, ones, 10, 10, new double[]{1.0, 1.0}, null, 1.0);
        check("high in the air, away from any surface, there is less bass", inTheAir.gainLF < 0.9 && inTheAir.send == 0.0, String.format("(bass factor %.2f)", inTheAir.gainLF));
        BassMix.Result atWall = BassMix.mix(inView, ones, 10, 10, new double[]{12.0, 9.0}, null, 1.0);
        check("where the bass piles up, the extra goes to the bass channel", atWall.gainLF == 1.0 && atWall.send > 0.3 && atWall.send < 1.0, String.format("(extra %.2f)", atWall.send));
        BassMix.Result inTunnel = BassMix.mix(inView, ones, 10, 10, new double[]{100.0, 100.0}, new double[]{100.0, 100.0}, 1.0);
        check("in a tunnel, where everything is louder, a sound in view keeps its balance", Math.abs(inTunnel.gainLF - 1.0) < 1e-9 && inTunnel.send < 1e-9, "");
        BassMix.Result tunnelCorner = BassMix.mix(inView, ones, 10, 10, new double[]{25.0, 25.0}, new double[]{100.0, 100.0}, 1.0);
        check("a spot the tunnel's bass reaches less well has less bass", tunnelCorner.gainLF < 0.8, String.format("(bass factor %.2f)", tunnelCorner.gainLF));
        BassMix.Result quietPlace = BassMix.mix(inView, ones, 10, 10, BassMix.OPEN_GROUND.clone(), new double[]{0.5, 0.5}, 1.0);
        check("what is usual never counts for less than open ground", Math.abs(quietPlace.gainLF - 1.0) < 1e-9 && quietPlace.send < 1e-9, "");
        check("bass is never raised by more than 6 dB", BassMix.mix(inView, ones, 10, 10, new double[]{1000, 1000}, null, 1.0).bass[0] <= BassMix.MAX_BOOST, "");
        check("half strength lands half way in decibels", Math.abs(db(BassMix.mix(inView, ones, 10, 10, new double[]{BassMix.OPEN_GROUND[0] * 3.1623, 1.0}, null, 0.5).bass[0]) - 2.5) < 0.05, "");
        check("zero strength ignores the wave result", !BassMix.mix(inView, ones, 10, 10, new double[]{12.0, 9.0}, null, 0.0).usedWave, "");
        check("a band with no wave result keeps its wall figure", BassMix.mix(inView, ones, 10, 10, new double[]{Double.NaN, 9.0}, null, 1.0).bass[0] == 1.0, "");

        // behind a stone wall: the middle of the sound loses far more than the bass
        double[] wallLeak = {1e-3, 4e-4, 1e-4, 3e-5, 1e-5, 1e-5, 1e-5, 1e-5};
        List<Propagation.Arrival> blocked = Propagation.list();
        blocked.add(Propagation.straight(new double[]{10, 0, 0}, 10, wallLeak.clone()));
        Propagation.Result behind = Propagation.combine(new double[]{0, 0, 0}, new double[]{10, 0, 0}, blocked);
        BassMix.Result thump = BassMix.mix(behind, wallLeak, 10, 10, null, null, 1.0);
        check("behind a wall the bass that the filter cannot give goes to the bass channel", thump.gainLF == 1.0 && thump.send > behind.gain,
                String.format("(middle %.4f, extra bass %.4f)", behind.gain, thump.send));
        BassMix.Result leakPlusDoor = BassMix.mix(behind, wallLeak, 10, 10, new double[]{0.4, 0.2}, null, 1.0);
        check("what leaks through the wall is added to what the wave carries round it",
                Math.abs(leakPlusDoor.bass[0] - (0.4 / BassMix.OPEN_GROUND[0] + wallLeak[0])) < 1e-9, "");
    }

    static double max(double[] a) {
        double m = a[0];
        for (double v : a) m = Math.max(m, v);
        return m;
    }

    static double dist(double[] a, double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    static String describe(List<PathFinder.Route> routes) {
        StringBuilder sb = new StringBuilder("(");
        for (PathFinder.Route r : routes) {
            sb.append(String.format("len %.2f bends %d last [%.1f %.1f %.1f]; ", r.length, r.bends, r.lastBend()[0], r.lastBend()[1], r.lastBend()[2]));
        }
        return sb.append(")").toString();
    }
}
