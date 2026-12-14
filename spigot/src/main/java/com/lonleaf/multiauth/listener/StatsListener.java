package com.lonleaf.multiauth.listener;

import com.lonleaf.multiauth.Core;
import com.lonleaf.multiauth.stats.StatsService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Spigot 端游玩统计监听器：进服即开始计时，退服结束会话。
 * 独立注册（不随 auth.enabled 关闭），proxy=true 时 StatsService 内部自动跳过记账。
 */
public class StatsListener implements Listener {

    private final Core core;
    private final ConcurrentMap<UUID, Long> tokens = new ConcurrentHashMap<>();

    public StatsListener(Core core) {
        this.core = core;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            return;
        }
        String name = event.getPlayer().getName();
        if (!stats.isRecorder()) {
            // 只读端（proxy 模式）刷新缓存，避免沿用上次下线前的旧值
            stats.prefetch(name);
        }
        long token = stats.beginSession(name);
        if (token > 0) {
            tokens.put(event.getPlayer().getUniqueId(), token);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            return;
        }
        Long token = tokens.remove(event.getPlayer().getUniqueId());
        stats.endSession(event.getPlayer().getName(), token != null ? token : 0L);
    }
}
