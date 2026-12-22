package patchsthosus;

import arc.struct.Seq;
import arc.util.Log;
import mindustry.content.Blocks;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.Tiles;
import mindustry.world.blocks.logic.MemoryBlock;

/**
 * Removes building overhead for completely black, converted wall interiors at map load.
 * Disabled by default: only useful with packs built using the converter's --building-conversion.
 */
public final class DarkWallFallbacks {
    /** Enable with the JVM flag -Dpatchsthosus.darkWallFallbacks=true. */
    public static final boolean ENABLED = Boolean.getBoolean("patchsthosus.darkWallFallbacks");

    private DarkWallFallbacks() {}

    /**
     * Call immediately after World.addDarkness, while the map is still generating. Only
     * static wall darkness counts: fog, map border and temporary lighting are not reasons
     * to permanently discard a building. Check the 3x3 neighbourhood because the darkness
     * texture is linearly filtered; a black centre beside a lighter pixel is not fully black.
     * Gather candidates before changing anything so the result cannot depend on iteration order.
     */
    public static int replace(Tiles tiles) {
        Seq<Tile> candidates = new Seq<>();
        for (Tile tile : tiles) {
            if (!isConvertedWall(tile.block()) || tile.build == null || !tile.isDarkened()) continue;
            boolean black = true;
            for (int dx = -1; dx <= 1 && black; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    int x = tile.x + dx, y = tile.y + dy;
                    // Conservatively keep map-edge tiles: texture sampling outside the map
                    // depends on renderer wrapping and border settings.
                    if (!tiles.in(x, y)) { black = false; break; }
                    Tile neighbour = tiles.get(x, y);
                    // BlockRenderer uses 1 - min((darkness + 0.5) / 4, 1).
                    if (neighbour == null || !neighbour.isDarkened() || neighbour.data < 4) {
                        black = false;
                        break;
                    }
                }
            }
            if (black) candidates.add(tile);
        }
        for (Tile tile : candidates) {
            byte darkness = tile.data;
            tile.setBlock(Blocks.stoneWall);
            // setBlock may reset tile data; preserve the already calculated darkness.
            tile.data = darkness;
        }
        if (!candidates.isEmpty()) {
            Log.info("[Patchsthosus] Replaced @ fully dark converted wall buildings with stone walls.", candidates.size);
        }
        return candidates.size;
    }

    /** Signature of the converter's zero-capacity, non-functional wall building. */
    static boolean isConvertedWall(Block block) {
        if (!(block instanceof MemoryBlock memory)) return false;
        return block.name != null && block.name.startsWith("dp-")
            && memory.memoryCapacity == 0 && block.size == 1
            && block.solid && block.fillsTile && block.forceDark
            && !block.targetable && block.underBullets
            && !block.breakable && !block.rebuildable;
    }
}
