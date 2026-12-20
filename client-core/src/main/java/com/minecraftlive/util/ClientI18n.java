package com.minecraftlive.util;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.protocol.CloseReasonCode;
import com.minecraftlive.protocol.ErrorCode;
import com.minecraftlive.state.MinecraftLiveClientState;

import java.util.Locale;

public final class ClientI18n {
    private ClientI18n() {
    }

    public static String tr(String key, Object... args) {
        try {
            McClientBridge bridge = MinecraftLiveClientState.getInstance().bridge();
            if (bridge != null) {
                return bridge.translate(key, args);
            }
        } catch (Throwable ignored) {
        }
        if (args == null || args.length == 0) {
            return key;
        }
        StringBuilder sb = new StringBuilder(key);
        for (Object arg : args) {
            sb.append(' ').append(arg);
        }
        return sb.toString();
    }

    public static String trError(ErrorCode code, String detail) {
        if (code == null) {
            return detail == null ? "" : detail;
        }
        String key = "error.minecraftlive." + code.name().toLowerCase(Locale.ROOT);
        String base = tr(key);
        if (detail != null && !detail.trim().isEmpty()) {
            return base + " (" + detail + ")";
        }
        return base;
    }

    public static String trCloseReason(CloseReasonCode code, String detail) {
        if (code == null) {
            return detail == null ? "" : detail;
        }
        String key = "close.minecraftlive." + code.name().toLowerCase(Locale.ROOT);
        String base = tr(key);
        if (detail != null && !detail.trim().isEmpty()) {
            return base + " (" + detail + ")";
        }
        return base;
    }

    public static String formatDuration(long millis) {
        long totalSec = Math.max(0L, millis / 1000L);
        long minutes = totalSec / 60L;
        long seconds = totalSec % 60L;
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }
}
