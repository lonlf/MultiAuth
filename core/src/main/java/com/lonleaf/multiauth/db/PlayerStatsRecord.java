package com.lonleaf.multiauth.db;

/**
 * 玩家游玩统计汇总行。
 * <p>
 * 时间戳均为毫秒时间戳；时长均为秒。用户名统一为小写（与其它 DAO 方法一致）。
 * {@code todayEpochDay} 是“统计日”而非自然日，由 {@code stats.timezone} 与
 * {@code stats.day-boundary} 决定（见 stats.StatsClock）。
 */
public record PlayerStatsRecord(
        String username,
        long firstLogin,
        long lastLogout,
        long totalPlaytime,
        long todayPlaytime,
        int todayEpochDay,
        long streakPlaytime,
        long streakOfflineTotal,
        long streakStart,
        long sessionStart,
        long updatedAt) {
}
