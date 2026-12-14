package com.lonleaf.multiauth.papi;

import com.lonleaf.multiauth.MultiAuth;
import com.lonleaf.multiauth.stats.PlaytimeFormatter;
import com.lonleaf.multiauth.stats.StatsService;
import com.lonleaf.multiauth.stats.StatsView;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.Locale;

/**
 * PlaceholderAPI 扩展：%multiauth_stats_*%
 * <p>
 * 只读 StatsService 的内存缓存，未命中时触发异步加载，绝不阻塞主线程。
 */
public final class StatsPlaceholderExpansion extends PlaceholderExpansion {

    private final MultiAuth plugin;
    private final StatsService statsService;

    public StatsPlaceholderExpansion(MultiAuth plugin, StatsService statsService) {
        this.plugin = plugin;
        this.statsService = statsService;
    }

    @Override
    public String getIdentifier() {
        return "multiauth";
    }

    @Override
    public String getAuthor() {
        return String.join(", ", plugin.getDescription().getAuthors());
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (statsService == null || !statsService.isEnabled()) {
            return "";
        }
        String key = params == null ? "" : params.toLowerCase(Locale.ROOT);
        if ("stats_day".equals(key)) {
            return PlaytimeFormatter.formatDate(statsService.today());
        }
        if ("stats_timezone".equals(key)) {
            return statsService.zone().getId();
        }
        if (player == null || player.getName() == null) {
            return "";
        }
        StatsView view = statsService.getCachedView(player.getName());
        if (view == null) {
            return "";
        }
        return switch (key) {
            case "stats_first_login" -> PlaytimeFormatter.formatTimestamp(view.firstLogin(), statsService.zone());
            case "stats_last_logout" -> PlaytimeFormatter.formatTimestamp(view.lastLogout(), statsService.zone());
            case "stats_total_playtime" -> PlaytimeFormatter.formatDuration(view.totalSeconds());
            case "stats_today_playtime" -> PlaytimeFormatter.formatDuration(view.todaySeconds());
            case "stats_total_playtime_seconds" -> String.valueOf(view.totalSeconds());
            case "stats_today_playtime_seconds" -> String.valueOf(view.todaySeconds());
            case "stats_streak" -> PlaytimeFormatter.formatDuration(view.streakSeconds());
            case "stats_streak_seconds" -> String.valueOf(view.streakSeconds());
            case "stats_streak_offline_seconds" -> String.valueOf(view.streakOfflineSeconds());
            case "stats_streak_offline_limit_seconds" -> String.valueOf(statsService.maxTotalOfflineSeconds());
            case "stats_streak_start" -> PlaytimeFormatter.formatTimestamp(view.streakStart(), statsService.zone());
            case "stats_online" -> String.valueOf(view.online() || player.isOnline());
            default -> null;
        };
    }
}
