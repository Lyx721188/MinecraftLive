package com.minecraftlive.config;

import com.minecraftlive.protocol.ProtocolModelsKt;

import java.util.Objects;

public final class RoomConfig {
    public enum HostMode {
        LOCAL_RELAY,
        CLOUD_RELAY
    }

    private final HostMode hostMode;
    private final String bindAddress;
    private final String remoteRelayHost;
    private final int remoteRelayPort;
    private final int port;
    private final String roomCode;
    private final String passcode;
    private final String hostToken;
    private final int maxViewers;
    private final int tickRate;
    private final boolean warnOnThirdPartyServer;
    private final boolean spectatorChatEnabled;
    private final boolean syncBiomes;
    private final boolean syncBlockEntities;
    private final boolean syncSounds;
    private final boolean syncParticles;

    public RoomConfig(
            HostMode hostMode,
            String bindAddress,
            String remoteRelayHost,
            int remoteRelayPort,
            int port,
            String roomCode,
            String passcode,
            String hostToken,
            int maxViewers,
            int tickRate,
            boolean warnOnThirdPartyServer,
            boolean spectatorChatEnabled,
            boolean syncBiomes,
            boolean syncBlockEntities,
            boolean syncSounds,
            boolean syncParticles
    ) {
        this.hostMode = hostMode;
        this.bindAddress = bindAddress;
        this.remoteRelayHost = remoteRelayHost;
        this.remoteRelayPort = remoteRelayPort;
        this.port = port;
        this.roomCode = roomCode;
        this.passcode = passcode;
        this.hostToken = hostToken;
        this.maxViewers = maxViewers;
        this.tickRate = tickRate;
        this.warnOnThirdPartyServer = warnOnThirdPartyServer;
        this.spectatorChatEnabled = spectatorChatEnabled;
        this.syncBiomes = syncBiomes;
        this.syncBlockEntities = syncBlockEntities;
        this.syncSounds = syncSounds;
        this.syncParticles = syncParticles;
    }

    public HostMode hostMode() { return hostMode; }
    public String bindAddress() { return bindAddress; }
    public String remoteRelayHost() { return remoteRelayHost; }
    public int remoteRelayPort() { return remoteRelayPort; }
    public int port() { return port; }
    public String roomCode() { return roomCode; }
    public String passcode() { return passcode; }
    public String hostToken() { return hostToken; }
    public int maxViewers() { return maxViewers; }
    public int tickRate() { return tickRate; }
    public boolean warnOnThirdPartyServer() { return warnOnThirdPartyServer; }
    public boolean spectatorChatEnabled() { return spectatorChatEnabled; }
    public boolean syncBiomes() { return syncBiomes; }
    public boolean syncBlockEntities() { return syncBlockEntities; }
    public boolean syncSounds() { return syncSounds; }
    public boolean syncParticles() { return syncParticles; }

    public static RoomConfig defaults() {
        return new RoomConfig(
                HostMode.LOCAL_RELAY,
                "0.0.0.0",
                "127.0.0.1",
                25580,
                25580,
                ProtocolModelsKt.DEFAULT_ROOM_CODE,
                "",
                "",
                8,
                20,
                true,
                true,
                true,
                true,
                true,
                true
        );
    }

    public RoomConfig sanitized() {
        HostMode safeMode = hostMode == null ? HostMode.LOCAL_RELAY : hostMode;
        String safeBind = isBlank(bindAddress) ? "0.0.0.0" : bindAddress.trim();
        String safeRemoteHost = isBlank(remoteRelayHost) ? "127.0.0.1" : remoteRelayHost.trim();
        int safeRemotePort = remoteRelayPort <= 0 ? 25580 : Math.max(1024, Math.min(65535, remoteRelayPort));
        int safePort = port <= 0 ? 25580 : Math.max(1024, Math.min(65535, port));
        String safeRoomCode = sanitizeLimit(roomCode, ProtocolModelsKt.DEFAULT_ROOM_CODE, 32);
        String safePasscode = sanitizeOptional(passcode, 32);
        String safeHostToken = sanitizeOptional(hostToken, 64);
        int safeMaxViewers = maxViewers <= 0 ? 8 : Math.max(1, Math.min(32, maxViewers));
        int safeTickRate = tickRate <= 0 ? 20 : Math.max(5, Math.min(20, tickRate));
        return new RoomConfig(
                safeMode,
                safeBind,
                safeRemoteHost,
                safeRemotePort,
                safePort,
                safeRoomCode,
                safePasscode,
                safeHostToken,
                safeMaxViewers,
                safeTickRate,
                warnOnThirdPartyServer,
                spectatorChatEnabled,
                syncBiomes,
                syncBlockEntities,
                syncSounds,
                syncParticles
        );
    }

    private static boolean isBlank(String raw) {
        return raw == null || raw.trim().isEmpty();
    }

    private static String sanitizeLimit(String raw, String fallback, int maxLen) {
        if (isBlank(raw)) {
            return fallback;
        }
        String trimmed = raw.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String sanitizeOptional(String raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RoomConfig)) return false;
        RoomConfig that = (RoomConfig) o;
        return remoteRelayPort == that.remoteRelayPort
                && port == that.port
                && maxViewers == that.maxViewers
                && tickRate == that.tickRate
                && warnOnThirdPartyServer == that.warnOnThirdPartyServer
                && spectatorChatEnabled == that.spectatorChatEnabled
                && syncBiomes == that.syncBiomes
                && syncBlockEntities == that.syncBlockEntities
                && syncSounds == that.syncSounds
                && syncParticles == that.syncParticles
                && hostMode == that.hostMode
                && Objects.equals(bindAddress, that.bindAddress)
                && Objects.equals(remoteRelayHost, that.remoteRelayHost)
                && Objects.equals(roomCode, that.roomCode)
                && Objects.equals(passcode, that.passcode)
                && Objects.equals(hostToken, that.hostToken);
    }

    @Override
    public int hashCode() {
        return Objects.hash(hostMode, bindAddress, remoteRelayHost, remoteRelayPort, port, roomCode, passcode,
                hostToken, maxViewers, tickRate, warnOnThirdPartyServer, spectatorChatEnabled,
                syncBiomes, syncBlockEntities, syncSounds, syncParticles);
    }
}
