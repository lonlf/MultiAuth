package com.lonleaf.multiauth.db;

/**
 * 统计配置元数据（单行，id=1），由记账端写入，只读端（proxy 模式的 Spigot）读取，
 * 保证两端阈值/时区/日界以 Velocity 为准。
 *
 * @param timezone            生效的时区 ID（已解析，非空）
 * @param dayBoundary         生效的统计日边界（HH:mm）
 * @param maxOfflineSeconds   单次可容许离线时间（秒）
 * @param maxTotalOfflineSeconds 本轮累计可容许离线时间（秒）
 * @param enabled             记账端 stats.enabled
 * @param updatedAt           写入时间（毫秒）
 */
public record StatsMetaRecord(
        String timezone,
        String dayBoundary,
        long maxOfflineSeconds,
        long maxTotalOfflineSeconds,
        boolean enabled,
        long updatedAt) {
}
