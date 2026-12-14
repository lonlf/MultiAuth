package com.lonleaf.multiauth.papi;

import com.lonleaf.multiauth.MultiAuth;
import com.lonleaf.multiauth.stats.StatsService;
import org.bukkit.Bukkit;

/**
 * PlaceholderAPI 可选挂钩：仅在插件存在时加载 Expansion 类。
 */
public final class PapiHook {

    private final MultiAuth plugin;
    private final StatsService statsService;
    private StatsPlaceholderExpansion expansion;

    public PapiHook(MultiAuth plugin, StatsService statsService) {
        this.plugin = plugin;
        this.statsService = statsService;
    }

    public void register() {
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) {
            return;
        }
        expansion = new StatsPlaceholderExpansion(plugin, statsService);
        expansion.register();
    }

    public void unregister() {
        if (expansion != null) {
            expansion.unregister();
            expansion = null;
        }
    }
}
