package org.example.village;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VillageGenerationSessionProgressionTest {

    @Test
    void firstTileSnapshotIsKeptAcrossLaterWrites() {
        World world = mock(World.class);
        Location location = new Location(world, 3, 64, -4);
        Block block = mock(Block.class);
        TileState snapshot = mock(TileState.class);
        BlockData original = mock(BlockData.class);
        BlockData copy = mock(BlockData.class);
        when(block.getLocation()).thenReturn(location);
        when(block.getState()).thenReturn(snapshot);
        when(snapshot.getBlockData()).thenReturn(original);
        when(original.clone()).thenReturn(copy);

        VillageGenerationSession session = new VillageGenerationSession(42);
        session.rememberOriginal(block, true);
        session.rememberOriginal(block, false);

        assertSame(snapshot, session.getOriginalTileStates().get(location));
        assertSame(copy, session.getOriginalBlocks().get(location));
        assertTrue(session.wasOriginalArtificial(location));
        verify(block).getState();
    }

    @Test
    void reservationIsIdempotentAndReleasedWithTheSession() {
        Plugin plugin = mock(Plugin.class);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        Chunk chunk = mock(Chunk.class);
        when(chunk.getWorld()).thenReturn(world);
        when(chunk.addPluginChunkTicket(plugin)).thenReturn(true);

        VillageGenerationSession session = new VillageGenerationSession(42);
        session.reserveChunk(plugin, chunk);
        session.reserveChunk(plugin, chunk);
        session.releaseChunks(plugin);
        session.releaseChunks(plugin);

        verify(chunk).addPluginChunkTicket(plugin);
        verify(chunk).removePluginChunkTicket(plugin);
    }

    @Test
    void firstArtificialStateIsPreservedForRollback() {
        World world = mock(World.class);
        BlockData first = mock(BlockData.class);
        BlockData firstCopy = mock(BlockData.class);
        BlockData second = mock(BlockData.class);
        BlockData secondCopy = mock(BlockData.class);
        when(first.clone()).thenReturn(firstCopy);
        when(second.clone()).thenReturn(secondCopy);

        VillageGenerationSession session =
                new VillageGenerationSession(42);
        Location location = new Location(world, 10.8D, 64.0D, -3.2D);

        session.rememberOriginal(location, first, true);
        session.rememberOriginal(location, second, false);

        assertEquals(1, session.getOriginalBlocks().size());
        assertTrue(session.wasOriginalArtificial(location));
        assertFalse(session.wasOriginalArtificial(
                new Location(world, 11.0D, 64.0D, -3.0D)));
    }
}
