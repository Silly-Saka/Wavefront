package wavefront.mc;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.data.IDhApiTerrainDataRepo;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiWorldProxy;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Ground heights from Distant Horizons, which keeps a simplified copy of the terrain far past the
 * render distance. Only ever loaded by {@link FarTerrain} after it has found Distant Horizons, so
 * none of these classes are looked for when it is not installed.
 */
final class DhGround implements FarTerrain.Ground {
    private volatile Level lastLevel;
    private volatile IDhApiLevelWrapper lastWrapper;

    @Override
    public double heightAt(Level level, int x, int z) {
        IDhApiTerrainDataRepo terrain = DhApi.Delayed.terrainRepo;
        IDhApiLevelWrapper wrapper = wrapperFor(level);
        if (terrain == null || wrapper == null) throw new IllegalStateException("Distant Horizons is not ready");
        DhApiResult<DhApiTerrainDataPoint[]> column = terrain.getColumnDataAtBlockPos(wrapper, x, z);
        if (column == null || !column.success || column.payload == null) return Double.NaN;
        // Top to bottom: the first thing that is not air, leaves or a plant is the ground. Water
        // counts: sound skims over a lake as over the ground.
        for (DhApiTerrainDataPoint point : column.payload) {
            if (point == null) continue;
            IDhApiBlockStateWrapper block = point.blockStateWrapper;
            if (block == null || block.isAir()) continue;
            if (block.isLiquid()) return point.topYBlockPos;
            if (!block.isSolid()) continue;
            Object state = block.getWrappedMcObject();
            if (state instanceof BlockState bs && bs.is(BlockTags.LEAVES)) continue; // a tree, not a hill
            return point.topYBlockPos;
        }
        return Double.NaN;
    }

    private IDhApiLevelWrapper wrapperFor(Level level) {
        if (level == lastLevel && lastWrapper != null) return lastWrapper;
        IDhApiWorldProxy world = DhApi.Delayed.worldProxy;
        if (world == null || !world.worldLoaded()) return null;
        IDhApiLevelWrapper found = null;
        for (IDhApiLevelWrapper w : world.getAllLoadedLevelWrappers()) {
            if (w != null && w.getWrappedMcObject() == level) {
                found = w;
                break;
            }
        }
        if (found != null) {
            lastWrapper = found;
            lastLevel = level;
        }
        return found;
    }
}
