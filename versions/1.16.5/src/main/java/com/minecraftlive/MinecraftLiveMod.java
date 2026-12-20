package com.minecraftlive;

import net.fabricmc.api.ModInitializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class MinecraftLiveMod implements ModInitializer {
    public static final String MOD_ID = "minecraftlive";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("MinecraftLive initialized");
    }
}
