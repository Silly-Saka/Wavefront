package wavefront.mc;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Draws lines, dots and block outlines in the world. It uses the game's own debug drawing
 * ("gizmos"), which Minecraft gained in 1.21.11. On older versions there is nothing to draw
 * with, so {@link #AVAILABLE} is false and the calls do nothing.
 */
public final class Draw {
    private Draw() {}

    /** Whether this Minecraft version can draw in the world at all. */
    public static final boolean AVAILABLE = /*? if >=1.21.11 {*/ true /*?} else {*/ /*false *//*?}*/;

    /** A line between two points. throughWalls: also seen when something is in front of it. */
    public static void line(Vec3 from, Vec3 to, int colour, float width, boolean throughWalls) {
        //? if >=1.21.11 {
        var drawn = net.minecraft.gizmos.Gizmos.line(from, to, colour, width);
        if (throughWalls) drawn.setAlwaysOnTop();
        //?}
    }

    /** A dot. */
    public static void point(Vec3 at, int colour, float size) {
        //? if >=1.21.11 {
        net.minecraft.gizmos.Gizmos.point(at, colour, size);
        //?}
    }

    /** The outline of one block, seen through walls. */
    public static void block(BlockPos pos, int colour) {
        //? if >=1.21.11 {
        net.minecraft.gizmos.Gizmos.cuboid(pos, net.minecraft.gizmos.GizmoStyle.stroke(colour)).setAlwaysOnTop();
        //?}
    }
}
