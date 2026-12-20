package com.minecraftlive.viewer;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.protocol.ChatSenderRole;
import com.minecraftlive.state.ChatEntry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;

import java.nio.file.Path;
import java.nio.file.Paths;

public final class Mc1165ClientBridge implements McClientBridge {
    @Override
    public String mcVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    @Override
    public Path configDirectory() {
        return FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public Path gameDirectory() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.gameDirectory != null ? mc.gameDirectory.toPath() : Paths.get(".");
    }

    @Override
    public String playerName() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.getUser() != null ? mc.getUser().getName() : "Player";
    }

    @Override
    public boolean isInWorld() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null && mc.player != null;
    }

    @Override
    public boolean isOnThirdPartyServer() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.getCurrentServer() != null && mc.getSingleplayerServer() == null;
    }

    @Override
    public String currentDimensionKey() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            return mc.level.dimension().location().toString();
        }
        return "minecraft:overworld";
    }

    @Override
    public String translate(String key, Object... args) {
        return I18n.get(key, args);
    }

    @Override
    public void showLocalChat(ChatEntry entry) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || entry == null) {
            return;
        }
        mc.execute(() -> {
            if (mc.gui == null) {
                return;
            }
            String roleBadge = entry.senderRole() == ChatSenderRole.HOST
                    ? I18n.get("chat.minecraftlive.badge.host")
                    : I18n.get("chat.minecraftlive.badge.viewer");
            ChatFormatting roleColor = entry.senderRole() == ChatSenderRole.HOST
                    ? ChatFormatting.GOLD
                    : ChatFormatting.AQUA;
            Component line = new TextComponent("[Live] ")
                    .withStyle(ChatFormatting.DARK_AQUA)
                    .append(new TextComponent("[" + roleBadge + "] " + entry.senderName() + ": ")
                            .withStyle(roleColor))
                    .append(new TextComponent(entry.content()).withStyle(ChatFormatting.WHITE));
            mc.gui.getChat().addMessage(line);
        });
    }
}
