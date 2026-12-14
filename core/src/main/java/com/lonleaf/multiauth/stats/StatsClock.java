package com.lonleaf.multiauth.stats;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 统计日计算器：时区 + 日界（HH:mm）。
 * <p>
 * 统计日不是自然日：本地时间早于日界时归入前一天。例如日界 04:00，
 * 某日 03:59 属于前一个统计日，04:00 起属于当前统计日。
 * 使用本地日期/时间（而不是直接瞬时加减）以兼容 DST。
 */
public final class StatsClock {

    private static final DateTimeFormatter BOUNDARY_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter BOUNDARY_PARSER = DateTimeFormatter.ofPattern("H:mm");

    private final ZoneId zone;
    private final LocalTime boundary;

    public StatsClock(ZoneId zone, LocalTime boundary) {
        this.zone = zone;
        this.boundary = boundary;
    }

    public ZoneId zone() {
        return zone;
    }

    public LocalTime boundary() {
        return boundary;
    }

    /** 生效时区 ID（用于写入统计元数据） */
    public String zoneId() {
        return zone.getId();
    }

    /** 生效日界的规范文本 HH:mm */
    public String boundaryText() {
        return boundary.format(BOUNDARY_FORMATTER);
    }

    /**
     * 解析配置中的日界文本（接受 "4:00" 与 "04:00"）。
     *
     * @throws java.time.format.DateTimeParseException 格式非法
     */
    public static LocalTime parseBoundary(String text) {
        return LocalTime.parse(text.trim(), BOUNDARY_PARSER);
    }

    /** 给定时刻所属的统计日（LocalDate.toEpochDay） */
    public int statsDay(long epochMillis) {
        ZonedDateTime z = Instant.ofEpochMilli(epochMillis).atZone(zone);
        LocalDate date = z.toLocalDate();
        if (z.toLocalTime().isBefore(boundary)) {
            date = date.minusDays(1);
        }
        return (int) date.toEpochDay();
    }

    /** 某统计日开始的毫秒时间戳（日界时刻；DST 跳变时由 atZone 自动顺延） */
    public long dayStart(int epochDay) {
        return LocalDate.ofEpochDay(epochDay).atTime(boundary).atZone(zone).toInstant().toEpochMilli();
    }

    /** 当前统计日 */
    public int today() {
        return statsDay(System.currentTimeMillis());
    }

    /**
     * 区间 [fromMillis, toMillis) 中属于指定统计日的毫秒数。
     * 用于计算“今日游玩时间”的增量（不保留历史日数据）。
     */
    public long millisInStatsDay(long fromMillis, long toMillis, int epochDay) {
        if (toMillis <= fromMillis) {
            return 0;
        }
        long start = dayStart(epochDay);
        long end = dayStart(epochDay + 1);
        long from = Math.max(fromMillis, start);
        long to = Math.min(toMillis, end);
        return Math.max(0, to - from);
    }
}
