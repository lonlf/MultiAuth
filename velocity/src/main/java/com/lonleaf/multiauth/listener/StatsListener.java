package com.lonleaf.multiauth.listener;

import com.lonleaf.multiauth.Core;
import com.lonleaf.multiauth.stats.StatsService;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.proxy.Player;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Velocity 端游玩统计监听器：代理登录成功即开始计时，真正断开代理时结束。
 * 跨服切换不会触发 DisconnectEvent，因此不会误写离线时间。
 */
public class StatsListener {

    private final Core core;
    private final ConcurrentMap<UUID, Long> tokens = new ConcurrentHashMap<>();

    public StatsListener(Core core) {
        this.core = core;
    }

    @Subscribe(order = PostOrder.LAST)
    public void onLogin(LoginEvent event) {
        if (!event.getResult().isAllowed()) {
            return;
        }
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            return;
        }
        Player player = event.getPlayer();
        String name = player.getUsername();
        if (!stats.isRecorder()) {
            stats.prefetch(name);
        }
        long token = stats.beginSession(name);
        if (token > 0) {
            tokens.put(player.getUniqueId(), token);
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onDisconnect(DisconnectEvent event) {
        StatsService stats = core == null ? null : core.getStatsService();
        if (stats == null) {
            return;
        }
        Player player = event.getPlayer();
        Long token = tokens.remove(player.getUniqueId());
        stats.endSession(player.getUsername(), token != null ? token : 0L);
    }
}
