package com.minecraftlive.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class RoomConfigStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private Path configPath;

    public RoomConfigStore(Path configDir) {
        setConfigDir(configDir);
    }

    public void setConfigDir(Path configDir) {
        Path base = configDir == null ? Paths.get(".") : configDir;
        this.configPath = base.resolve("minecraftlive-room.json");
    }

    public RoomConfig load() {
        RoomConfig d = RoomConfig.defaults();
        if (configPath == null || !Files.exists(configPath)) {
            return d;
        }

        try {
            String raw = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);
            JsonElement root = GSON.fromJson(raw, JsonElement.class);
            if (root == null || !root.isJsonObject()) {
                return d;
            }
            JsonObject obj = root.getAsJsonObject();

            RoomConfig.HostMode hostMode = d.hostMode();
            if (hasNonNull(obj, "hostMode")) {
                try {
                    hostMode = RoomConfig.HostMode.valueOf(obj.get("hostMode").getAsString());
                } catch (IllegalArgumentException ignored) {
                }
            }

            return new RoomConfig(
                    hostMode,
                    readString(obj, "bindAddress", d.bindAddress()),
                    readString(obj, "remoteRelayHost", d.remoteRelayHost()),
                    readInt(obj, "remoteRelayPort", d.remoteRelayPort()),
                    readInt(obj, "port", d.port()),
                    readString(obj, "roomCode", d.roomCode()),
                    readString(obj, "passcode", d.passcode()),
                    readString(obj, "hostToken", d.hostToken()),
                    readInt(obj, "maxViewers", d.maxViewers()),
                    readInt(obj, "tickRate", d.tickRate()),
                    readBool(obj, "warnOnThirdPartyServer", d.warnOnThirdPartyServer()),
                    readBool(obj, "spectatorChatEnabled", d.spectatorChatEnabled()),
                    readBool(obj, "syncBiomes", d.syncBiomes()),
                    readBool(obj, "syncBlockEntities", d.syncBlockEntities()),
                    readBool(obj, "syncSounds", d.syncSounds()),
                    readBool(obj, "syncParticles", d.syncParticles())
            ).sanitized();
        } catch (Exception e) {
            return d;
        }
    }

    public void save(RoomConfig config) {
        if (configPath == null) {
            return;
        }
        try {
            if (configPath.getParent() != null) {
                Files.createDirectories(configPath.getParent());
            }
            String json = GSON.toJson(config.sanitized());
            Files.write(configPath, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static boolean hasNonNull(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull();
    }

    private static String readString(JsonObject obj, String key, String fallback) {
        return hasNonNull(obj, key) ? obj.get(key).getAsString() : fallback;
    }

    private static int readInt(JsonObject obj, String key, int fallback) {
        try {
            return hasNonNull(obj, key) ? obj.get(key).getAsInt() : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static boolean readBool(JsonObject obj, String key, boolean fallback) {
        try {
            return hasNonNull(obj, key) ? obj.get(key).getAsBoolean() : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
