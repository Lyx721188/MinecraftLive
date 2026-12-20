package com.minecraftlive.viewer;

import com.mojang.serialization.Lifecycle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

public final class ViewerWorldBootstrapper {
    private static final String TEMP_LEVEL_PREFIX = "minecraftlive_viewer_tmp_";
    private static final String LEGACY_LEVEL_ID = "minecraftlive_viewer_void_room";
    private static final String VIEWER_LEVEL_NAME = "MinecraftLive Spectator Void";
    private static final long RETRY_INTERVAL_MS = 5000L;
    private static final long DELETE_RETRY_INTERVAL_MS = 800L;

    private long lastAttemptMs = 0L;
    private long lastDeleteAttemptMs = 0L;
    private volatile String lastError;

    private String activeTempLevelId;
    private String pendingDeleteLevelId;
    private boolean staleCleanupDone = false;

    public boolean isUsingTemporaryWorld() {
        return activeTempLevelId != null && !activeTempLevelId.isBlank();
    }

    public boolean isWorldReady(Minecraft minecraft) {
        return minecraft != null
                && minecraft.level != null
                && minecraft.player != null
                && minecraft.getSingleplayerServer() != null;
    }

    public boolean ensureWorldLoaded(Minecraft minecraft) {
        if (minecraft == null) {
            lastError = "minecraft instance is null";
            return false;
        }

        tickCleanup(minecraft);
        cleanupStaleTempWorlds(minecraft);

        if (minecraft.level != null && minecraft.player != null) {
            return true;
        }

        long now = System.currentTimeMillis();
        if (now - lastAttemptMs < RETRY_INTERVAL_MS) {
            return false;
        }
        lastAttemptMs = now;

        try {
            if (activeTempLevelId == null || activeTempLevelId.isBlank()) {
                activeTempLevelId = newTempLevelId();
            }

            WorldOpenFlows openFlows = minecraft.createWorldOpenFlows();
            LevelSettings levelSettings = new LevelSettings(
                    VIEWER_LEVEL_NAME,
                    GameType.SPECTATOR,
                    false,
                    Difficulty.PEACEFUL,
                    true,
                    createPassiveMirrorGameRules(),
                    DataPackConfig.DEFAULT
            );
            RegistryAccess.Frozen registryAccess = RegistryAccess.BUILTIN.get();
            Registry<DimensionType> dimRegistry = registryAccess.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY);
            Registry<Biome> biomeRegistry = registryAccess.registryOrThrow(Registry.BIOME_REGISTRY);
            Registry<StructureSet> structureRegistry = registryAccess.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);

            Holder<DimensionType> overworldType = dimRegistry.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD);
            Holder<DimensionType> netherType = dimRegistry.getHolderOrThrow(BuiltinDimensionTypes.NETHER);
            Holder<DimensionType> endType = dimRegistry.getHolderOrThrow(BuiltinDimensionTypes.END);

            FlatLevelSource overworldGen = voidFlatGenerator(structureRegistry, biomeRegistry, biomeRegistry.getHolderOrThrow(Biomes.THE_VOID));
            FlatLevelSource netherGen = voidFlatGenerator(structureRegistry, biomeRegistry, biomeRegistry.getHolderOrThrow(Biomes.NETHER_WASTES));
            FlatLevelSource endGen = voidFlatGenerator(structureRegistry, biomeRegistry, biomeRegistry.getHolderOrThrow(Biomes.THE_END));

            MappedRegistry<LevelStem> stems = new MappedRegistry<>(Registry.LEVEL_STEM_REGISTRY, Lifecycle.experimental(), null);
            stems.register(LevelStem.OVERWORLD, new LevelStem(overworldType, overworldGen), Lifecycle.stable());
            stems.register(LevelStem.NETHER, new LevelStem(netherType, netherGen), Lifecycle.stable());
            stems.register(LevelStem.END, new LevelStem(endType, endGen), Lifecycle.stable());

            WorldGenSettings worldGenSettings = new WorldGenSettings(new Random().nextLong(), false, false, stems);
            openFlows.createFreshLevel(activeTempLevelId, levelSettings, registryAccess, worldGenSettings);
            lastError = null;
        } catch (Throwable t) {
            String message = t.getMessage();
            lastError = message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
        }
        return false;
    }

    private static FlatLevelSource voidFlatGenerator(
            Registry<StructureSet> structureRegistry,
            Registry<Biome> biomeRegistry,
            Holder<Biome> biome
    ) {
        FlatLevelGeneratorSettings settings = new FlatLevelGeneratorSettings(Optional.empty(), biomeRegistry);
        settings.setBiome(biome);
        return new FlatLevelSource(structureRegistry, settings);
    }

    private static GameRules createPassiveMirrorGameRules() {
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        rules.getRule(GameRules.RULE_DOFIRETICK).set(false, null);
        rules.getRule(GameRules.RULE_MOBGRIEFING).set(false, null);
        rules.getRule(GameRules.RULE_DO_PATROL_SPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DO_TRADER_SPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DO_VINES_SPREAD).set(false, null);
        rules.getRule(GameRules.RULE_RANDOMTICKING).set(0, null);
        return rules;
    }

    public void releaseTemporaryWorld(Minecraft minecraft) {
        if (activeTempLevelId == null || activeTempLevelId.isBlank()) {
            return;
        }

        pendingDeleteLevelId = activeTempLevelId;
        activeTempLevelId = null;
        lastAttemptMs = 0L;

        if (minecraft != null && minecraft.level != null) {
            minecraft.clearLevel(new TitleScreen());
        }
        tickCleanup(minecraft);
    }

    public void tickCleanup(Minecraft minecraft) {
        if (pendingDeleteLevelId == null || pendingDeleteLevelId.isBlank() || minecraft == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastDeleteAttemptMs < DELETE_RETRY_INTERVAL_MS) {
            return;
        }
        lastDeleteAttemptMs = now;

        try {
            Path levelPath = minecraft.getLevelSource().getLevelPath(pendingDeleteLevelId);
            if (Files.notExists(levelPath)) {
                pendingDeleteLevelId = null;
                return;
            }
            deleteRecursively(levelPath);
            pendingDeleteLevelId = null;
        } catch (Throwable t) {
            String message = t.getMessage();
            lastError = message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
        }
    }

    public String consumeLastError() {
        String current = lastError;
        lastError = null;
        return current;
    }

    private void cleanupStaleTempWorlds(Minecraft minecraft) {
        if (staleCleanupDone || minecraft == null) {
            return;
        }
        staleCleanupDone = true;
        try {
            Path savesRoot = minecraft.getLevelSource().getBaseDir();
            if (Files.notExists(savesRoot)) {
                return;
            }
            try (var stream = Files.list(savesRoot)) {
                stream.filter(Files::isDirectory)
                        .filter(path -> {
                            String name = path.getFileName().toString();
                            return name.startsWith(TEMP_LEVEL_PREFIX) || name.equals(LEGACY_LEVEL_ID);
                        })
                        .forEach(path -> {
                            try {
                                deleteRecursively(path);
                            } catch (IOException ignored) {
                            }
                        });
            }
        } catch (Throwable ignored) {
        }
    }

    private String newTempLevelId() {
        return TEMP_LEVEL_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    private void deleteRecursively(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw e;
        }
    }
}
