package dev.regnum.economy.npc;

import dev.sakhno.regnum.nations.api.v1.ApiResult;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * Wilderness positions for NPC tests. City fixtures from other tests stay founded in the test world
 * (Nations has no public way to dissolve a city), and the GameTest grid may place a test inside one
 * of their claims, where wilderness placement is refused. This finds unclaimed ground instead.
 */
final class NpcTestSites {
    private NpcTestSites() { }

    /** A position at y 64 above the test, or further west if that is claimed. The chunk is force-loaded. */
    static Vec3 wilderness(GameTestHelper h) {
        var level = h.getLevel();
        var api = NationsApi.get(level.getServer());
        var origin = h.absolutePos(BlockPos.ZERO);
        for (int step = 0; step < 16; step++) {
            var candidate = new Vec3(origin.getX() + 0.5 - 96 * step, 64, origin.getZ() + 0.5);
            var block = BlockPos.containing(candidate);
            // Room for players a few blocks around the NPC.
            boolean free = true;
            for (int dx = -8; dx <= 8 && free; dx += 8) {
                for (int dz = -8; dz <= 8 && free; dz += 8) {
                    free = api.territoryAt(level.dimension(), block.offset(dx, 0, dz)).status() == ApiResult.Status.MISSING;
                }
            }
            if (free) {
                if (step > 0) {
                    var chunk = new ChunkPos(block);
                    for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) level.setChunkForced(chunk.x + x, chunk.z + z, true);
                }
                return candidate;
            }
        }
        throw new IllegalStateException("No unclaimed ground near the test");
    }
}
