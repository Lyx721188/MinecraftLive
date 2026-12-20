package com.minecraftlive.compat;

import com.minecraftlive.ui.MinecraftLiveControlScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

public final class ModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return MinecraftLiveControlScreen::new;
    }
}
