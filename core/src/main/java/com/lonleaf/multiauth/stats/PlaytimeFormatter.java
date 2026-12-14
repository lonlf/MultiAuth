package com.lonleaf.multiauth.stats;

import com.lonleaf.multiauth.Messages;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 玩家统计的展示格式化。
 */
public final class PlaytimeFormatter {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private PlaytimeFormatter() {
    }

    /**
     * 秒 → 本地化文本（如“3天2小时5分钟”/“3d 2h 5m”）。
     */
    public static String formatDuration(long seconds) {
        if (seconds <= 0) {
            return Messages.get(Messages.STATS_DURATION_ZERO);
        }
        long days = seconds / 86400;
        long hours = (seconds % 86400) / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        if (days > 0) {
            return Messages.get(Messages.STATS_DURATION_DAYS,
                    String.valueOf(days), String.valueOf(hours), String.valueOf(minutes));
        }
        if (hours > 0) {
            return Messages.get(Messages.STATS_DURATION_HOURS,
                    String.valueOf(hours), String.valueOf(minutes));
        }
        if (minutes > 0) {
            return Messages.get(Messages.STATS_DURATION_MINUTES, String.valueOf(minutes));
        }
        return Messages.get(Messages.STATS_DURATION_SECONDS, String.valueOf(secs));
    }

    /**
     * 毫秒时间戳 → 指定时区的 yyyy-MM-dd HH:mm:ss；0 显示“未知”。
     */
    public static String formatTimestamp(long millis, ZoneId zone) {
        if (millis <= 0) {
            return Messages.get(Messages.STATS_UNKNOWN);
        }
        return TIMESTAMP.format(Instant.ofEpochMilli(millis).atZone(zone));
    }

    /**
     * 统计日 → yyyy-MM-dd。
     */
    public static String formatDate(int epochDay) {
        return DATE.format(LocalDate.ofEpochDay(epochDay));
    }
}
