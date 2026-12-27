package com.example.realweather;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.*;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LightningEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.projectile.thrown.SnowballEntity;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.Heightmap;
import net.minecraft.world.LightType;
import net.minecraft.world.World;

import java.util.*;

public class RealWeather implements ModInitializer {
    enum Season { SPRING, SUMMER, AUTUMN, WINTER }
    static final int DAYS = 8;
    static final Block LEAF_PILE = new CarpetBlock(AbstractBlock.Settings.copy(Blocks.MOSS_CARPET).replaceable());

    private int blizzardSeconds = 0;
    private final ArrayDeque<BlockPos> avalanche = new ArrayDeque<>();
    private final Set<BlockPos> fires = new HashSet<>();

    static Season season(long day) { return Season.values()[(int) ((day / DAYS) % 4)]; }
    static int dayInSeason(long day) { return (int) (day % DAYS); }

    @Override
    public void onInitialize() {
        Registry.register(Registries.BLOCK, new Identifier("realweather", "leaf_pile"), LEAF_PILE);
        ServerTickEvents.END_WORLD_TICK.register(this::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> dispatcher.register(
            CommandManager.literal("rw").requires(s -> s.hasPermissionLevel(2))
                .then(CommandManager.literal("info").executes(c -> {
                    long day = c.getSource().getServer().getOverworld().getTimeOfDay() / 24000L;
                    c.getSource().sendFeedback(() -> Text.literal(season(day) + ", day " + (dayInSeason(day) + 1)), false);
                    return 1;
                }))
                .then(CommandManager.literal("blizzard").executes(c -> {
                    blizzardSeconds = 180;
                    c.getSource().sendFeedback(() -> Text.literal("Blizzard (winter only)"), false);
                    return 1;
                }))
                .then(CommandManager.literal("season").then(CommandManager.argument("name", StringArgumentType.word()).executes(c -> {
                    Season target;
                    try {
                        target = Season.valueOf(StringArgumentType.getString(c, "name").toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        c.getSource().sendError(Text.literal("Use spring, summer, autumn or winter"));
                        return 0;
                    }
                    ServerWorld world = c.getSource().getServer().getOverworld();
                    long cycle = world.getTimeOfDay() / 24000L / (DAYS * 4) + 1;
                    world.setTimeOfDay((cycle * DAYS * 4 + target.ordinal() * DAYS) * 24000L + 1000);
                    c.getSource().sendFeedback(() -> Text.literal("Season: " + target), false);
                    return 1;
                })))
        ));
    }

    private void tick(ServerWorld world) {
        if (world.getRegistryKey() != World.OVERWORLD) return;
        Season season = season(world.getTimeOfDay() / 24000L);
        Random random = world.getRandom();
        boolean blizzard = season == Season.WINTER && blizzardSeconds > 0;

        for (ServerPlayerEntity player : world.getPlayers()) {
            if (player.isSpectator()) continue;
            if (season == Season.WINTER) cold(world, player, blizzard);
            checkSnowballs(world, player);
        }
        slideAvalanche(world);
        if (world.getTime() % 20 != 0) return;

        if (blizzardSeconds > 0) blizzardSeconds--;
        else if (season == Season.WINTER && random.nextInt(400) == 0) blizzardSeconds = 90;
        if (season == Season.WINTER) world.setWeather(0, 12000, true, false);
        else if (season == Season.SUMMER) world.setWeather(12000, 0, false, false);

        Memory memory = Memory.get(world);
        for (ServerPlayerEntity player : world.getPlayers()) {
            for (int i = 0; i < (blizzard ? 1000 : 500); i++) {
                int x = player.getBlockX() + random.nextInt(97) - 48;
                int z = player.getBlockZ() + random.nextInt(97) - 48;
                if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                column(world, memory, world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, new BlockPos(x, 0, z)), season, random);
            }
            if (season == Season.AUTUMN || blizzard)
                world.spawnParticles(player, blizzard ? ParticleTypes.SNOWFLAKE
                        : new BlockStateParticleEffect(ParticleTypes.BLOCK, Blocks.PODZOL.getDefaultState()),
                    false, player.getX(), player.getY() + 5, player.getZ(), blizzard ? 400 : 60, 12, 3, 12, 0.05);
        }
        if (season == Season.SPRING) regrow(world, memory, random);
        if (season == Season.SUMMER) {
            removeFlood(world, memory, random);
            summerFire(world, memory, random);
        }
        if (season == Season.AUTUMN || season == Season.SPRING) regrowForest(world, memory, random);
        memory.markDirty();
    }

    private void cold(ServerWorld world, ServerPlayerEntity player, boolean blizzard) {
        if (player.isCreative()) return;
        BlockPos pos = player.getBlockPos();
        // Torches and fire keep you warm
        if (!blizzard || !world.isSkyVisible(pos) || world.getLightLevel(LightType.BLOCK, pos) >= 9) return;
        player.setFrozenTicks(Math.min(player.getFrozenTicks() + 3, player.getMinFreezeDamageTicks() + 3));
        if (world.getTime() % 20 == 0) {
            player.getHungerManager().addExhaustion(1.0f);
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 40, 1, true, false));
        }
    }

    private void column(ServerWorld world, Memory memory, BlockPos air, Season season, Random random) {
        BlockPos ground = air.down();
        BlockState top = world.getBlockState(ground);
        BlockState here = world.getBlockState(air);

        if (season == Season.WINTER) {
            if (top.isOf(Blocks.WATER) && top.getFluidState().isStill()) {
                if (random.nextInt(3) == 0) world.setBlockState(ground, Blocks.ICE.getDefaultState());
                return;
            }
            // Wind blows east: snow drifts against walls and leaves bare grass behind them
            if (solid(world, air.west()) && random.nextInt(5) != 0) return;
            addSnow(world, air);
            if (solid(world, air.east())) addSnow(world, air);
            collapseRoof(world, air);
            slide(world, air);
        } else {
            if (here.isOf(Blocks.SNOW) && world.isDay() && (season == Season.SUMMER || !shaded(world, air) || random.nextInt(6) == 0)) {
                int layers = here.get(SnowBlock.LAYERS);
                if (layers > 1) world.setBlockState(air, here.with(SnowBlock.LAYERS, layers - 1));
                else world.removeBlock(air, false);
                if (season == Season.SPRING) flood(world, memory, air, random);
            }
            if (top.isOf(Blocks.ICE) && random.nextInt(3) == 0) world.setBlockState(ground, Blocks.WATER.getDefaultState());
        }

        if (season == Season.SPRING) {
            flood(world, memory, air, random);
            if (here.isOf(LEAF_PILE)) world.removeBlock(air, false);
            if (here.getBlock() instanceof CropBlock) here.randomTick(world, air, random);
        }
        if (season == Season.SUMMER && top.isOf(Blocks.WATER) && random.nextInt(10) == 0 && smallPond(world, ground))
            world.setBlockState(ground, Blocks.AIR.getDefaultState());
        if (season == Season.AUTUMN && top.getBlock() instanceof LeavesBlock && !top.get(LeavesBlock.PERSISTENT)
                && !top.isOf(Blocks.SPRUCE_LEAVES) && random.nextInt(8) == 0) {
            memory.leaves.put(ground.asLong(), Block.getRawIdFromState(top));
            world.removeBlock(ground, false);
            dropLeaf(world, ground, random);
        }
    }

    private static boolean solid(ServerWorld world, BlockPos pos) {
        return world.getBlockState(pos).isSideSolidFullSquare(world, pos, Direction.UP);
    }

    private static void addSnow(ServerWorld world, BlockPos pos) {
        BlockState here = world.getBlockState(pos);
        if (here.isOf(Blocks.SNOW)) {
            int layers = here.get(SnowBlock.LAYERS);
            if (layers < 8) world.setBlockState(pos, here.with(SnowBlock.LAYERS, layers + 1));
        } else if (here.isReplaceable() && here.getFluidState().isEmpty() && Blocks.SNOW.getDefaultState().canPlaceAt(world, pos)) {
            world.setBlockState(pos, Blocks.SNOW.getDefaultState());
        }
    }

    // Flat wooden roofs cave in under eight layers
    private static void collapseRoof(ServerWorld world, BlockPos air) {
        BlockState snow = world.getBlockState(air);
        BlockState roof = world.getBlockState(air.down());
        if (snow.isOf(Blocks.SNOW) && snow.get(SnowBlock.LAYERS) == 8 && world.getBlockState(air.down(2)).isAir()
                && (roof.isIn(BlockTags.PLANKS) || roof.isIn(BlockTags.WOODEN_SLABS)) && world.getRandom().nextInt(10) == 0)
            world.breakBlock(air.down(), false);
    }

    // Surface height in snow layers (8 per block)
    private static int height(ServerWorld world, BlockPos column) {
        BlockPos air = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, column);
        BlockState here = world.getBlockState(air);
        return air.getY() * 8 + (here.isOf(Blocks.SNOW) ? here.get(SnowBlock.LAYERS) : 0);
    }

    // The one rule: a pile 5 or more layers above a neighbor slides down to it
    private static BlockPos slide(ServerWorld world, BlockPos from) {
        BlockState here = world.getBlockState(from);
        if (!here.isOf(Blocks.SNOW)) return null;
        int mine = from.getY() * 8 + here.get(SnowBlock.LAYERS);
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos side = from.offset(d);
            if (mine - height(world, side) < 5) continue;
            BlockPos to = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, side);
            BlockState there = world.getBlockState(to);
            if (!there.isOf(Blocks.SNOW) && !(there.isReplaceable() && there.getFluidState().isEmpty()
                    && Blocks.SNOW.getDefaultState().canPlaceAt(world, to))) continue;
            int layers = here.get(SnowBlock.LAYERS);
            if (layers > 1) world.setBlockState(from, here.with(SnowBlock.LAYERS, layers - 1));
            else world.removeBlock(from, false);
            addSnow(world, to);
            return to;
        }
        return null;
    }

    private void checkSnowballs(ServerWorld world, ServerPlayerEntity player) {
        for (SnowballEntity ball : world.getEntitiesByType(EntityType.SNOWBALL, new Box(player.getBlockPos()).expand(64), e -> true)) {
            BlockPos hit = BlockPos.ofFloored(ball.getPos().add(ball.getVelocity()));
            if (world.getBlockState(hit).isOf(Blocks.SNOW) && avalanche.isEmpty()) avalanche.add(hit);
        }
    }

    private void slideAvalanche(ServerWorld world) {
        for (int n = 0; n < 60 && !avalanche.isEmpty(); n++) {
            BlockPos pos = avalanche.poll();
            BlockPos to = slide(world, pos);
            if (to == null) continue;
            world.spawnParticles(ParticleTypes.SNOWFLAKE, to.getX(), to.getY() + 1, to.getZ(), 8, 0.6, 0.6, 0.6, 0.05);
            if (avalanche.size() > 4000) continue;
            avalanche.add(to);
            avalanche.add(pos);
            // Snow above loses its support and follows
            for (Direction d : Direction.Type.HORIZONTAL)
                avalanche.add(world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, pos.offset(d)));
        }
    }

    private static boolean shaded(ServerWorld world, BlockPos pos) {
        int dir = world.getTimeOfDay() % 24000 < 6000 ? 1 : -1; // sun is east, then west
        for (int i = 1; i <= 8; i++)
            if (!world.getBlockState(pos.add(dir * i, i, 0)).isAir()) return true;
        return false;
    }

    // Snowmelt raises water one block onto low banks
    private static void flood(ServerWorld world, Memory memory, BlockPos air, Random random) {
        if (air.getY() != world.getSeaLevel() || random.nextInt(3) != 0) return;
        if (!world.getBlockState(air).isReplaceable() || !world.getFluidState(air).isEmpty()) return;
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos side = air.offset(d);
            if (world.getBlockState(side).isOf(Blocks.WATER) || world.getBlockState(side.down()).isOf(Blocks.WATER)) {
                world.setBlockState(air, Blocks.WATER.getDefaultState());
                memory.flood.add(air.asLong());
                return;
            }
        }
    }

    private static void removeFlood(ServerWorld world, Memory memory, Random random) {
        for (long key : memory.flood.toLongArray()) {
            BlockPos pos = BlockPos.fromLong(key);
            if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4) || random.nextInt(5) != 0) continue;
            if (world.getBlockState(pos).isOf(Blocks.WATER)) world.removeBlock(pos, false);
            memory.flood.remove(key);
        }
    }

    private static boolean smallPond(ServerWorld world, BlockPos pos) {
        int water = 0;
        for (BlockPos p : BlockPos.iterate(pos.add(-5, 0, -5), pos.add(5, 0, 5)))
            if (world.getBlockState(p).isOf(Blocks.WATER)) water++;
        return water < 40;
    }

    private static void dropLeaf(ServerWorld world, BlockPos from, Random random) {
        // Wind carries the leaf east until something stops it
        BlockPos pos = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, from.add(random.nextInt(3) - 1, 0, random.nextInt(3) - 1));
        for (int i = 0; i < 6; i++) {
            BlockPos next = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, pos.east());
            if (next.getY() > pos.getY()) break;
            pos = next;
        }
        if (world.getBlockState(pos).isAir() && LEAF_PILE.getDefaultState().canPlaceAt(world, pos) && solid(world, pos.down()))
            world.setBlockState(pos, LEAF_PILE.getDefaultState());
    }

    private static void regrow(ServerWorld world, Memory memory, Random random) {
        for (long key : memory.leaves.keySet().toLongArray()) {
            BlockPos pos = BlockPos.fromLong(key);
            if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4) || random.nextInt(40) != 0) continue;
            if (world.getBlockState(pos).isReplaceable()) world.setBlockState(pos, Block.getStateFromRawId(memory.leaves.get(key)));
            memory.leaves.remove(key);
        }
    }

    private void summerFire(ServerWorld world, Memory memory, Random random) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            if (random.nextInt(240) != 0) continue;
            BlockPos pos = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING,
                player.getBlockPos().add(random.nextInt(65) - 32, 0, random.nextInt(65) - 32));
            LightningEntity bolt = EntityType.LIGHTNING_BOLT.create(world);
            if (bolt == null) continue;
            bolt.refreshPositionAfterTeleport(Vec3d.ofBottomCenter(pos));
            world.spawnEntity(bolt);
            if (world.getBlockState(pos).isReplaceable() && world.getFluidState(pos).isEmpty() && solid(world, pos.down())) {
                world.setBlockState(pos, Blocks.FIRE.getDefaultState());
                fires.add(pos);
            }
        }
        // Wind drives the fire east; water stops it
        for (BlockPos fire : new ArrayList<>(fires)) {
            if (world.getBlockState(fire.down()).isOf(Blocks.GRASS_BLOCK)) {
                world.setBlockState(fire.down(), Blocks.COARSE_DIRT.getDefaultState());
                memory.burned.add(fire.down().asLong());
            }
            BlockPos next = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, fire.add(1, 0, random.nextInt(3) - 1));
            BlockState ground = world.getBlockState(next.down());
            if (fires.size() < 200 && (ground.isOf(Blocks.GRASS_BLOCK) || ground.getBlock() instanceof LeavesBlock)
                    && world.getBlockState(next).isReplaceable() && world.getFluidState(next).isEmpty()) {
                world.setBlockState(next, Blocks.FIRE.getDefaultState());
                fires.add(next);
            }
            if (random.nextInt(4) == 0) {
                if (world.getBlockState(fire).isOf(Blocks.FIRE)) world.removeBlock(fire, false);
                fires.remove(fire);
            }
        }
    }

    // Burned ground grows trees fastest
    private static void regrowForest(ServerWorld world, Memory memory, Random random) {
        for (long key : memory.burned.toLongArray()) {
            BlockPos soil = BlockPos.fromLong(key);
            if (!world.isChunkLoaded(soil.getX() >> 4, soil.getZ() >> 4) || random.nextInt(30) != 0) continue;
            BlockPos above = soil.up();
            BlockState state = world.getBlockState(above);
            if (state.getBlock() instanceof SaplingBlock sapling) {
                sapling.generate(world, above, state.with(SaplingBlock.STAGE, 1), random);
                memory.burned.remove(key);
            } else if (state.isAir() && random.nextInt(8) == 0) {
                world.setBlockState(above, Blocks.OAK_SAPLING.getDefaultState());
            } else if (random.nextInt(8) == 0) {
                if (world.getBlockState(soil).isOf(Blocks.COARSE_DIRT)) world.setBlockState(soil, Blocks.GRASS_BLOCK.getDefaultState());
                memory.burned.remove(key);
            }
        }
    }
}
