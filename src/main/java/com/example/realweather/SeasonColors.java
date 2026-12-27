package com.example.realweather;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.color.world.BiomeColors;
import net.minecraft.util.math.BlockPos;

public class SeasonColors implements ClientModInitializer {
    private long lastDay = -1;
    private static final int[] AUTUMN = {0xC8641E, 0xA8321E, 0xC89B28, 0x8C4A1C};

    @Override
    public void onInitializeClient() {
        ColorProviderRegistry.BLOCK.register((state, view, pos, tint) -> {
            if (view == null || pos == null) return 0x59AE30;
            if (RealWeather.season(day()) == RealWeather.Season.AUTUMN && turned(pos))
                return AUTUMN[Math.floorMod(pos.getX() / 4 * 7 + pos.getZ() / 4 * 13, 4)];
            return BiomeColors.getFoliageColor(view, pos);
        }, Blocks.OAK_LEAVES, Blocks.DARK_OAK_LEAVES, Blocks.ACACIA_LEAVES, Blocks.JUNGLE_LEAVES, Blocks.BIRCH_LEAVES);

        ColorProviderRegistry.BLOCK.register((state, view, pos, tint) -> {
            if (view == null || pos == null) return 0x79C05A;
            return switch (RealWeather.season(day())) {
                case SUMMER -> RealWeather.dayInSeason(day()) >= 2 ? 0xBFAE45 : BiomeColors.getGrassColor(view, pos);
                case AUTUMN -> 0x9A9440;
                default -> BiomeColors.getGrassColor(view, pos);
            };
        }, Blocks.GRASS_BLOCK, Blocks.GRASS, Blocks.TALL_GRASS, Blocks.FERN);

        // Redraw the world once per day so the colors update
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.world != null && day() != lastDay) {
                lastDay = day();
                client.worldRenderer.reload();
            }
        });
    }

    private static long day() {
        MinecraftClient c = MinecraftClient.getInstance();
        return c.world == null ? 0 : c.world.getTimeOfDay() / 24000L;
    }

    // Higher ground turns first
    private static boolean turned(BlockPos pos) {
        int noise = Math.floorMod(pos.getX() / 3 * 31 + pos.getZ() / 3 * 17, 8);
        return noise < RealWeather.dayInSeason(day()) + 2 + Math.max(0, pos.getY() - 70) / 8;
    }
}
