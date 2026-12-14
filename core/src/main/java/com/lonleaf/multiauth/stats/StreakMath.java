package com.lonleaf.multiauth.stats;

import com.lonleaf.multiauth.db.PlayerStatsRecord;

/**
 * 连续在线（streak）纯逻辑：只在登录时判定延续还是重置。
 * <p>
 * 连续在线时长只累计实际在线秒数，不包含离线宽限。
 */
public final class StreakMath {

    private StreakMath() {
    }

    /**
     * 登录时的连续在线判定结果。
     *
     * @param streakPlaytime      判定后的本轮连续在线秒数（不含离线宽限）
     * @param streakOfflineTotal  判定后的本轮已用离线宽限总秒数
     * @param streakStart         判定后的本轮连续起点（毫秒）
     */
    public record Decision(long streakPlaytime, long streakOfflineTotal, long streakStart) {
    }

    /**
     * 根据上一行判定登录后是否延续连续状态。
     * <p>
     * 若上一会话未正常闭合（{@code sessionStart > 0}），按启动恢复语义用
     * {@code updatedAt}（最后一次落库时间）近似上次离开时间。
     */
    public static Decision onLogin(PlayerStatsRecord prev, long now,
                                   long maxOfflineSeconds, long maxTotalOfflineSeconds) {
        if (prev == null) {
            return new Decision(0, 0, now);
        }
        long lastSeen = prev.sessionStart() > 0 ? prev.updatedAt() : prev.lastLogout();
        if (lastSeen <= 0) {
            return new Decision(0, 0, now);
        }
        // 上限配置单位是秒，gap 是毫秒：向下取整到秒（不足 1 秒的离线视为 0）
        long gapSeconds = Math.max(0, now - lastSeen) / 1000;
        long used = Math.max(0, prev.streakOfflineTotal());
        long totalLimit = Math.max(0, maxTotalOfflineSeconds);
        long singleLimit = Math.max(0, maxOfflineSeconds);
        if (gapSeconds <= singleLimit && gapSeconds <= totalLimit && used <= totalLimit - gapSeconds) {
            long start = prev.streakStart() > 0 ? prev.streakStart() : now;
            return new Decision(Math.max(0, prev.streakPlaytime()), used + gapSeconds, start);
        }
        return new Decision(0, 0, now);
    }
}
