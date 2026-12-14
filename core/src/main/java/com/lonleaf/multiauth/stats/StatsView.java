package com.lonleaf.multiauth.stats;

/**
 * 玩家统计展示快照（命令 / PlaceholderAPI 共用）。
 * <p>
 * 时长单位为秒；时间戳为毫秒。连续在线时长只累计在线秒数，不含离线宽限。
 */
public record StatsView(
        long firstLogin,
        long lastLogout,
        long totalSeconds,
        long todaySeconds,
        int statsDay,
        long streakSeconds,
        long streakOfflineSeconds,
        long streakStart,
        boolean online,
        boolean known) {
}
