package com.example.realweather;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.*;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LightningEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;

public class RealWeather implements ModInitializer {
    enum Season { SPRING, SUMMER, AUTUMN, WINTER, WET, DRY }
    enum Weather { SUNNY, CLOUDY, RAINY, WINDY, THUNDERSTORM, TYPHOON, FOGGY, SNOWY, HAIL, HEATWAVE, DROUGHT }

    private static final int DAYS_PER_SEASON = 8;
    private boolean tropical = false;
    private Weather weather = Weather.SUNNY;
    private long nextChange = 0;

    @Override
    public void onInitialize() {
        ServerTickEvents.END_WORLD_TICK.register(this::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> dispatcher.register(
            CommandManager.literal("rw").requires(s -> s.hasPermissionLevel(2))
                .then(CommandManager.literal("info").executes(c -> {
                    Season s = season(c.getSource().getServer().getOverworld());
                    c.getSource().sendFeedback(() -> Text.literal("Season: " + s + " | Weather: " + weather), false);
                    return 1;
                }))
                .then(CommandManager.literal("climate").then(CommandManager.argument("type", StringArgumentType.word()).executes(c -> {
                    tropical = StringArgumentType.getString(c, "type").equalsIgnoreCase("tropical");
                    nextChange = 0;
                    c.getSource().sendFeedback(() -> Text.literal("Climate: " + (tropical ? "tropical" : "temperate")), false);
                    return 1;
                })))
                .then(CommandManager.literal("set").then(CommandManager.argument("weather", StringArgumentType.word()).executes(c -> {
                    try {
                        weather = Weather.valueOf(StringArgumentType.getString(c, "weather").toUpperCase(java.util.Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        c.getSource().sendError(Text.literal("Unknown weather"));
                        return 0;
                    }
                    nextChange = c.getSource().getServer().getOverworld().getTime() + 6000;
                    c.getSource().sendFeedback(() -> Text.literal("Weather: " + weather), false);
                    return 1;
                })))
        ));
    }

    private Season season(ServerWorld world) {
        long day = world.getTimeOfDay() / 24000L;
        if (tropical) return (day / (DAYS_PER_SEASON * 2)) % 2 == 0 ? Season.WET : Season.DRY;
        return Season.values()[(int) ((day / DAYS_PER_SEASON) % 4)];
    }

    private Weather roll(Season season, Random random) {
        Weather[] pool = switch (season) {
            case SPRING -> new Weather[]{Weather.SUNNY, Weather.CLOUDY, Weather.RAINY, Weather.RAINY, Weather.WINDY};
            case SUMMER -> new Weather[]{Weather.SUNNY, Weather.SUNNY, Weather.THUNDERSTORM, Weather.HEATWAVE, Weather.DROUGHT, Weather.HAIL};
            case AUTUMN -> new Weather[]{Weather.CLOUDY, Weather.FOGGY, Weather.WINDY, Weather.RAINY, Weather.SUNNY};
            case WINTER -> new Weather[]{Weather.SNOWY, Weather.SNOWY, Weather.CLOUDY, Weather.FOGGY, Weather.SUNNY};
            case WET -> new Weather[]{Weather.RAINY, Weather.RAINY, Weather.THUNDERSTORM, Weather.TYPHOON, Weather.CLOUDY};
            case DRY -> new Weather[]{Weather.SUNNY, Weather.SUNNY, Weather.WINDY, Weather.HEATWAVE, Weather.DROUGHT};
        };
        return pool[random.nextInt(pool.length)];
    }

    private void tick(ServerWorld world) {
        if (world.getRegistryKey() != World.OVERWORLD || world.getTime() % 20 != 0) return;
        Season season = season(world);
        Random random = world.getRandom();
        if (world.getTime() >= nextChange) {
            weather = roll(season, random);
            nextChange = world.getTime() + 6000 + random.nextInt(6000);
            for (ServerPlayerEntity p : world.getPlayers())
                p.sendMessage(Text.literal(season + ": " + weather), true);
        }

        boolean rain = weather == Weather.RAINY || weather == Weather.THUNDERSTORM || weather == Weather.TYPHOON;
        boolean thunder = weather == Weather.THUNDERSTORM || weather == Weather.TYPHOON;
        world.setWeather(rain ? 0 : 12000, rain ? 12000 : 0, rain, thunder);

        for (ServerPlayerEntity player : world.getPlayers()) {
            if (player.isSpectator()) continue;
            affectPlayer(world, player, season, random);
            for (int i = 0; i < 40; i++) {
                BlockPos column = player.getBlockPos().add(random.nextInt(65) - 32, 0, random.nextInt(65) - 32);
                BlockPos air = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING, column);
                affectBlock(world, air, season, random);
            }
        }
    }

    private void affectPlayer(ServerWorld world, ServerPlayerEntity player, Season season, Random random) {
        BlockPos pos = player.getBlockPos();
        boolean outside = world.isSkyVisible(pos);
        boolean survival = !player.isCreative();
        boolean morning = world.getTimeOfDay() % 24000 < 4000;

        if (season == Season.AUTUMN) particles(world, player, ParticleTypes.CHERRY_LEAVES, 8, 4);
        if (season == Season.SPRING && outside && random.nextInt(60) == 0) {
            player.playSound(SoundEvents.ENTITY_PARROT_AMBIENT, SoundCategory.AMBIENT, 0.6f, 1.2f);
            player.sendMessage(Text.literal("Achoo! Pollen."), true);
        }
        if (season == Season.WET && outside && random.nextInt(30) == 0)
            player.playSound(SoundEvents.ENTITY_BEE_LOOP, SoundCategory.AMBIENT, 0.3f, 2.0f);

        switch (weather) {
            case SUNNY -> { if (season == Season.SUMMER && outside && survival) player.getHungerManager().addExhaustion(0.05f); }
            case WINDY, TYPHOON -> {
                particles(world, player, ParticleTypes.CLOUD, 10, 2);
                if (outside && survival) {
                    double force = weather == Weather.TYPHOON ? 0.3 : 0.08;
                    if (weather == Weather.TYPHOON && world.getBiome(pos).isIn(net.minecraft.registry.tag.BiomeTags.IS_OCEAN)) force = 0.5;
                    player.addVelocity(force, 0, force / 2);
                    player.velocityModified = true;
                }
                player.playSound(SoundEvents.ITEM_ELYTRA_FLYING, SoundCategory.WEATHER, 0.15f, 0.8f);
            }
            case FOGGY -> {
                if (morning) particles(world, player, ParticleTypes.CAMPFIRE_COSY_SMOKE, 25, 1);
            }
            case SNOWY -> particles(world, player, ParticleTypes.SNOWFLAKE, 150, 6);
            case HAIL -> {
                particles(world, player, ParticleTypes.ITEM_SNOWBALL, 100, 6);
                if (outside && survival && random.nextInt(4) == 0 && player.getEquippedStack(EquipmentSlot.HEAD).isEmpty())
                    player.damage(world.getDamageSources().generic(), 1.0f);
            }
            case HEATWAVE -> {
                if (outside && survival && world.isDay()) {
                    player.getHungerManager().addExhaustion(0.4f);
                    effect(player, StatusEffects.SLOWNESS);
                }
            }
            default -> {}
        }
        if (season == Season.WINTER && outside && survival && !world.isDay()
                && player.getEquippedStack(EquipmentSlot.CHEST).isEmpty())
            effect(player, StatusEffects.MINING_FATIGUE);
    }

    private void affectBlock(ServerWorld world, BlockPos air, Season season, Random random) {
        BlockPos ground = air.down();
        BlockState top = world.getBlockState(ground);
        BlockState here = world.getBlockState(air);
        boolean hot = weather == Weather.HEATWAVE || weather == Weather.DROUGHT;

        if ((weather == Weather.SNOWY) && here.isAir() && Blocks.SNOW.getDefaultState().canPlaceAt(world, air))
            world.setBlockState(air, Blocks.SNOW.getDefaultState());
        if ((season == Season.SPRING || season == Season.SUMMER || hot) && here.isOf(Blocks.SNOW))
            world.removeBlock(air, false);
        if (season == Season.WINTER && top.isOf(Blocks.WATER) && top.getFluidState().isStill() && random.nextInt(4) == 0)
            world.setBlockState(ground, Blocks.ICE.getDefaultState());
        if (season != Season.WINTER && top.isOf(Blocks.ICE) && random.nextInt(4) == 0)
            world.setBlockState(ground, Blocks.WATER.getDefaultState());

        // Crops sit on the surface without blocking motion, so they are found at "air"
        if (here.getBlock() instanceof CropBlock && (season == Season.SPRING || season == Season.WET))
            here.randomTick(world, air, random);
        if (here.getBlock() instanceof CropBlock && (weather == Weather.HAIL || weather == Weather.DROUGHT) && random.nextInt(20) == 0)
            world.breakBlock(air, false);

        BlockPos soil = here.getBlock() instanceof CropBlock ? ground : air.down();
        BlockState soilState = world.getBlockState(soil);
        if (soilState.isOf(Blocks.FARMLAND)) {
            if (hot) world.setBlockState(soil, soilState.with(FarmlandBlock.MOISTURE, 0));
            else if (season == Season.WET) world.setBlockState(soil, soilState.with(FarmlandBlock.MOISTURE, 7));
        }
        if (weather == Weather.DROUGHT && top.isOf(Blocks.GRASS_BLOCK) && random.nextInt(30) == 0)
            world.setBlockState(ground, Blocks.COARSE_DIRT.getDefaultState());
        if (weather == Weather.TYPHOON && top.isIn(BlockTags.LEAVES) && random.nextInt(15) == 0)
            world.breakBlock(ground, false);
        if (weather == Weather.THUNDERSTORM && random.nextInt(3000) == 0) {
            LightningEntity bolt = EntityType.LIGHTNING_BOLT.create(world);
            if (bolt != null) {
                bolt.refreshPositionAfterTeleport(Vec3d.ofBottomCenter(air));
                world.spawnEntity(bolt);
            }
        }
    }

    private static void particles(ServerWorld world, ServerPlayerEntity p, ParticleEffect type, int count, double height) {
        world.spawnParticles(p, type, false, p.getX(), p.getY() + height, p.getZ(), count, 10, 2, 10, 0.01);
    }

    private static void effect(ServerPlayerEntity p, StatusEffect effect) {
        p.addStatusEffect(new StatusEffectInstance(effect, 60, 0, true, false));
    }
}
