package com.lonleaf.multiauth.command.commands;

import com.lonleaf.multiauth.Core;
import com.lonleaf.multiauth.Messages;
import com.lonleaf.multiauth.stats.PlaytimeFormatter;
import com.lonleaf.multiauth.stats.StatsService;
import com.lonleaf.multiauth.stats.StatsView;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;

import java.util.List;

/**
 * /vmultiauth stats [玩家] —— 查看游玩统计（Velocity 端根命令仅控制台可执行）。
 */
public class StatsCommand implements Command {

    private final Core core;

    public StatsCommand(Core core) {
        this.core = core;
    }

    @Override
    public boolean execute(CommandSource source, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("stats")) {
            return false;
        }
        boolean isAdmin = source.hasPermission("multiauth.admin");
        if (!isAdmin) {
            if (!(source instanceof Player player) || !player.hasPermission("multiauth.stats")) {
                source.sendMessage(Command.legacy(Messages.CMD_NO_PERMISSION));
                return true;
            }
            if (args.length >= 2 && !args[1].equalsIgnoreCase(player.getUsername())) {
                source.sendMessage(Command.legacy(Messages.CMD_STATS_SELF_ONLY));
                return true;
            }
        }
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            source.sendMessage(Command.legacy(Messages.CMD_CORE_NOT_INITIALIZED));
            return true;
        }
        if (!stats.isEnabled()) {
            source.sendMessage(Command.legacy(Messages.CMD_STATS_DISABLED));
            return true;
        }
        if (args.length < 2) {
            if (source instanceof Player player) {
                args = new String[]{args[0], player.getUsername()};
            } else {
                source.sendMessage(Command.legacy(Messages.CMD_STATS_USAGE));
                return true;
            }
        }
        String target = args[1];
        StatsView view = stats.getView(target);
        if (view == null || !view.known()) {
            source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_NO_RECORD, target)));
            return true;
        }
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_HEADER, target)));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_FIRST_LOGIN,
                PlaytimeFormatter.formatTimestamp(view.firstLogin(), stats.zone()))));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_LAST_LOGOUT,
                PlaytimeFormatter.formatTimestamp(view.lastLogout(), stats.zone()))));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_TOTAL_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.totalSeconds()))));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_TODAY_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.todaySeconds()),
                PlaytimeFormatter.formatDate(view.statsDay()))));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_STREAK_PLAYTIME,
                PlaytimeFormatter.formatDuration(view.streakSeconds()))));
        source.sendMessage(Command.legacy(Messages.get(Messages.CMD_STATS_STREAK_OFFLINE,
                PlaytimeFormatter.formatDuration(view.streakOfflineSeconds()),
                PlaytimeFormatter.formatDuration(stats.maxTotalOfflineSeconds()))));
        return true;
    }

    @Override
    public List<String> suggest(String[] args) {
        return List.of();
    }
}
