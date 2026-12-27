package com.example.realweather;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.PersistentState;

/** Saved with the world: fallen leaves, flood water and burned ground. */
public class Memory extends PersistentState {
    final Long2IntOpenHashMap leaves = new Long2IntOpenHashMap();
    final LongOpenHashSet flood = new LongOpenHashSet();
    final LongOpenHashSet burned = new LongOpenHashSet();

    static Memory get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(Memory::read, Memory::new, "realweather");
    }

    private static Memory read(NbtCompound nbt) {
        Memory m = new Memory();
        long[] pos = nbt.getLongArray("leafPos");
        int[] ids = nbt.getIntArray("leafState");
        for (int i = 0; i < Math.min(pos.length, ids.length); i++) m.leaves.put(pos[i], ids[i]);
        for (long p : nbt.getLongArray("flood")) m.flood.add(p);
        for (long p : nbt.getLongArray("burned")) m.burned.add(p);
        return m;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt) {
        long[] pos = leaves.keySet().toLongArray();
        int[] ids = new int[pos.length];
        for (int i = 0; i < pos.length; i++) ids[i] = leaves.get(pos[i]);
        nbt.putLongArray("leafPos", pos);
        nbt.putIntArray("leafState", ids);
        nbt.putLongArray("flood", flood.toLongArray());
        nbt.putLongArray("burned", burned.toLongArray());
        return nbt;
    }
}
