package com.lonleaf.multiauth.command.commands;

import com.lonleaf.multiauth.Core;
import com.lonleaf.multiauth.Messages;
import com.lonleaf.multiauth.stats.PlaytimeFormatter;
import com.lonleaf.multiauth.stats.StatsService;
import com.lonleaf.multiauth.stats.StatsView;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * /multiauth stats [玩家] —— 查看玩家游玩统计。
 * 权限：multiauth.stats（默认 true，查自己）/ multiauth.admin（查任意玩家）。
 */
public class StatsCommand implements Command {

    private final Core core;

    public StatsCommand(Core core) {
        this.core = core;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("stats")) {
            return false;
        }
        boolean isAdmin = sender.hasPermission("multiauth.admin");
        if (!isAdmin) {
            if (!(sender instanceof Player player) || !player.hasPermission("multiauth.stats")) {
                sender.sendMessage(Messages.GENERIC_PERMISSION_DENIED);
                return true;
            }
            if (args.length >= 2 && !args[1].equalsIgnoreCase(player.getName())) {
                sender.sendMessage(Messages.CMD_STATS_SELF_ONLY);
                return true;
            }
        }
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            sender.sendMessage(Messages.AUTH_SERVICE_NOT_INITIALIZED);
            return true;
        }
        if (!stats.isEnabled()) {
            sender.sendMessage(Messages.CMD_STATS_DISABLED);
            return true;
        }
        if (args.length < 2) {
            if (sender instanceof Player player) {
                args = new String[]{args[0], player.getName()};
            } else {
                sender.sendMessage(Messages.CMD_STATS_USAGE);
                return true;
            }
        }
        String target = args[1];
        StatsView view = stats.getView(target);
        if (view == null || !view.known()) {
            sender.sendMessage(Messages.get(Messages.CMD_STATS_NO_RECORD, target));
            return true;
        }
        sendStats(sender, stats, target, view);
        return true;
    }

    private void sendStats(CommandSender sender, StatsService stats, String target, StatsView view) {
        sender.sendMessage(Messages.get(Messages.CMD_STATS_HEADER, target));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_FIRST_LOGIN,
                PlaytimeFormatter.formatTimestamp(view.firstLogin(), stats.zone())));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_LAST_LOGOUT,
                PlaytimeFormatter.formatTimestamp(view.lastLogout(), stats.zone())));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_TOTAL_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.totalSeconds())));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_TODAY_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.todaySeconds()),
                PlaytimeFormatter.formatDate(view.statsDay())));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_STREAK_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.streakSeconds())));
        sender.sendMessage(Messages.get(Messages.CMD_STATS_STREAK_OFFLINE,
                PlaytimeFormatter.formatDuration(view.streakOfflineSeconds()),
                PlaytimeFormatter.formatDuration(stats.maxTotalOfflineSeconds())));
    }

    @Override
    public List<String> completeList(String[] args) {
        if (args.length == 2) {
            return null; // Bukkit 默认在线玩家补全
        }
        return List.of();
    }
}
