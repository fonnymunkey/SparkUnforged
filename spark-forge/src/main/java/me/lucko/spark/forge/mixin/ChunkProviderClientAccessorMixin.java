package me.lucko.spark.forge.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkProviderClient.class)
public interface ChunkProviderClientAccessorMixin {
    @Accessor("loadedChunks")
    Long2ObjectMap<Chunk> spark$getLoadedChunks();
}
