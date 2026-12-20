package com.minecraftlive;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MinecraftLiveMod implements ModInitializer {
    public static final String MOD_ID = "minecraftlive";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("MinecraftLive initialized");
    }
}
