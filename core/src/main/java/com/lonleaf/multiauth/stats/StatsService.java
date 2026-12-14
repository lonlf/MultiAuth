package com.lonleaf.multiauth.stats;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.lonleaf.multiauth.Messages;
import com.lonleaf.multiauth.config.AuthConfig;
import com.lonleaf.multiauth.db.DatabaseManager;
import com.lonleaf.multiauth.db.PlayerStatsRecord;
import com.lonleaf.multiauth.db.StatsMetaRecord;

import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 玩家游玩统计服务：会话跟踪、定时落库、连续在线判定、展示缓存与配置元数据同步。
 * <p>
 * 记账端（proxy 模式为 Velocity，独立模式为 Spigot）负责写库；只读端（proxy 模式下的 Spigot）
 * 读取记账端写入的 {@code stats_meta}，保证时区/日界/离线阈值以其为准。
 * 所有会话与写库操作都在名为 {@code multiauth-stats-writer} 的单线程中执行，保证 join/quit 顺序。
 */
public final class StatsService {

    private static final int MAX_CACHE_SIZE = 10_000;
    private static final int CACHE_TTL_SECONDS = 120;
    private static final int META_REFRESH_SECONDS = 30;

    private final Logger logger;
    private final Cache<String, CacheEntry> cache = Caffeine.newBuilder()
            .expireAfterWrite(CACHE_TTL_SECONDS, TimeUnit.SECONDS)
            .maximumSize(MAX_CACHE_SIZE)
            .build();
    private final ExecutorService writer;
    private final ExecutorService reader;
    private final ScheduledExecutorService scheduler;
    private final AtomicLong tokenSequence = new AtomicLong();
    private final Set<String> loading = ConcurrentHashMap.newKeySet();

    /** 仅 writer 线程访问 */
    private final Map<String, ActiveSession> sessions = new HashMap<>();

    private volatile DatabaseManager database;
    private volatile AuthConfig config;
    private volatile boolean recorder;
    private volatile Settings settings;
    private volatile boolean running;
    private volatile ScheduledFuture<?> flushFuture;
    private volatile ScheduledFuture<?> metaFuture;

    public StatsService(DatabaseManager database, AuthConfig config, Logger logger, boolean recorder) {
        this.database = database;
        this.config = config;
        this.logger = logger;
        this.recorder = recorder;
        this.writer = Executors.newSingleThreadExecutor(r -> daemon(r, "multiauth-stats-writer"));
        this.reader = Executors.newSingleThreadExecutor(r -> daemon(r, "multiauth-stats-reader"));
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "multiauth-stats-scheduler"));
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ==================== 生命周期 ====================

    /** 由 Core 在数据库就绪后调用 */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        try {
            if (recorder) {
                settings = buildFromConfig();
                persistMeta();
                invalidateCache();
                recoverSessions();
                scheduleFlush();
            } else {
                settings = loadMetaOrFallback();
                scheduleMetaRefresh();
            }
            logClock();
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_START_FAILED, String.valueOf(e.getMessage())), e);
        }
    }

    /** 由 Core 在关服/重载切库前调用；会等待写队列完成 */
    public void flushAll(boolean endSessions) {
        if (!running) {
            return;
        }
        try {
            writer.submit(() -> {
                long now = System.currentTimeMillis();
                if (endSessions) {
                    endAllSessions(now);
                } else {
                    flushAllSessions(now);
                }
            }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_FLUSH_FAILED, "all"), e);
        }
    }

    public void shutdown() {
        if (running) {
            running = false;
            if (scheduler != null) {
                scheduler.shutdownNow();
            }
            if (recorder) {
                try {
                    writer.submit(() -> endAllSessions(System.currentTimeMillis()))
                            .get(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    logger.log(Level.WARNING, Messages.get(Messages.STATS_FLUSH_FAILED, "shutdown"), e);
                }
            }
        }
        writer.shutdown();
        reader.shutdownNow();
        scheduler.shutdownNow();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        cache.invalidateAll();
        loading.clear();
    }

    /** 重载配置：记账端先按旧配置 flush 再切换；只读端重新读取元数据 */
    public synchronized void updateConfig(AuthConfig newConfig) {
        if (newConfig == null) {
            return;
        }
        this.config = newConfig;
        if (!running) {
            return;
        }
        if (recorder) {
            Settings old = settings;
            Settings updated = buildFromConfig();
            if (old != null && old.enabled()) {
                if (!updated.enabled()) {
                    flushAll(true);
                } else {
                    flushAll(false);
                }
            }
            settings = updated;
            persistMeta();
            scheduleFlush();
            invalidateCache();
            logClock();
        } else {
            refreshMeta();
        }
    }

    /** 数据库引用切换（reload 切库时）。旧库的 flush 由调用方先完成 */
    public synchronized void setDatabase(DatabaseManager newDatabase) {
        if (newDatabase == null) {
            return;
        }
        try {
            writer.submit(sessions::clear).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_FLUSH_FAILED, "database-switch"), e);
        }
        this.database = newDatabase;
        invalidateCache();
        if (!running) {
            return;
        }
        if (recorder) {
            settings = buildFromConfig();
            persistMeta();
            scheduleFlush();
        } else {
            refreshMeta();
        }
    }

    /** 平台切换记账角色（proxy 开关变化时） */
    public synchronized void setRecorder(boolean newRecorder) {
        if (this.recorder == newRecorder) {
            return;
        }
        if (running && this.recorder) {
            flushAll(false);
        }
        this.recorder = newRecorder;
        try {
            writer.submit(sessions::clear).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_FLUSH_FAILED, "role-switch"), e);
        }
        invalidateCache();
        if (!running) {
            return;
        }
        if (newRecorder) {
            cancelMetaRefresh();
            settings = buildFromConfig();
            persistMeta();
            recoverSessions();
            scheduleFlush();
        } else {
            cancelFlush();
            settings = loadMetaOrFallback();
            scheduleMetaRefresh();
        }
        logClock();
    }

    // ==================== 会话 ====================

    /**
     * 开始一次统计会话。非记账端或功能关闭时返回 0。
     *
     * @return 会话 token，用于 endSession 匹配，避免快速重连时旧 quit 误关新会话
     */
    public long beginSession(String username) {
        if (username == null || !running) {
            return 0;
        }
        Settings current = settings;
        if (current == null || !current.enabled() || !recorder) {
            return 0;
        }
        String key = normName(username);
        long token = tokenSequence.incrementAndGet();
        writer.execute(() -> beginSessionTask(key, token));
        return token;
    }

    /** 结束统计会话；token 为 0 时结束该用户名当前会话（兼容未保存 token 的调用方） */
    public void endSession(String username, long token) {
        if (username == null || !running) {
            return;
        }
        String key = normName(username);
        writer.execute(() -> endSessionTask(key, token));
    }

    private void beginSessionTask(String key, long token) {
        Settings current = settings;
        if (current == null || !current.enabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        ActiveSession previous = sessions.remove(key);
        if (previous != null) {
            finishSession(previous, now, true);
        }
        PlayerStatsRecord prev = database.getPlayerStats(key);
        StreakMath.Decision decision = StreakMath.onLogin(prev, now,
                current.maxOfflineSeconds(), current.maxTotalOfflineSeconds());
        int epochDay = current.clock().statsDay(now);
        database.beginPlayerSession(key, now, epochDay,
                decision.streakPlaytime(), decision.streakOfflineTotal(), decision.streakStart());

        long firstLogin = prev != null && prev.firstLogin() > 0 ? prev.firstLogin() : now;
        long lastLogout = prev != null ? prev.lastLogout() : 0;
        long total = prev != null ? prev.totalPlaytime() : 0;
        long today = prev != null && prev.todayEpochDay() == epochDay ? prev.todayPlaytime() : 0;
        ActiveSession session = new ActiveSession(key, token, now, now, firstLogin, lastLogout,
                total, today, decision.streakPlaytime(), decision.streakOfflineTotal(),
                decision.streakStart(), epochDay);
        sessions.put(key, session);
        cache.put(key, new CacheEntry(session.view(true), now));
    }

    private void endSessionTask(String key, long token) {
        ActiveSession session = sessions.get(key);
        if (session == null) {
            return;
        }
        if (token != 0 && session.token != token) {
            return;
        }
        finishSession(session, System.currentTimeMillis(), true);
        sessions.remove(key);
    }

    /**
     * 结算一个会话。
     *
     * @param end true=写 last_logout 并清 session_start；false=仅累加时长
     */
    private void finishSession(ActiveSession session, long now, boolean end) {
        Settings current = settings;
        if (current == null) {
            return;
        }
        long elapsedMillis = Math.max(0, now - session.lastFlushMillis);
        long pending = session.pendingMillis + elapsedMillis;
        long totalDelta = pending / 1000;
        long newPending = end ? 0 : pending % 1000;
        int epochDay = current.clock().statsDay(now);
        long todayMillis = current.clock().millisInStatsDay(session.lastFlushMillis, now, epochDay);
        long todayDelta = Math.min(totalDelta, todayMillis / 1000);

        if (!end && totalDelta == 0) {
            session.pendingMillis = newPending;
            session.lastFlushMillis = now;
            cache.put(session.username, new CacheEntry(session.view(true), now));
            return;
        }
        boolean ok;
        if (end) {
            ok = database.endPlayerSession(session.username, totalDelta, todayDelta, epochDay, now, now);
        } else {
            ok = database.addPlayerPlaytime(session.username, totalDelta, todayDelta, epochDay, now);
        }
        if (!ok) {
            // 失败时不推进时间，下一轮 flush 重试整段
            return;
        }
        session.pendingMillis = newPending;
        session.lastFlushMillis = now;
        session.total += totalDelta;
        session.streak += totalDelta;
        if (session.statsDay == epochDay) {
            session.today += todayDelta;
        } else {
            session.today = todayDelta;
            session.statsDay = epochDay;
        }
        if (end) {
            session.lastLogout = now;
            cache.put(session.username, new CacheEntry(session.view(false), now));
        } else {
            cache.put(session.username, new CacheEntry(session.view(true), now));
        }
    }

    private void flushAllSessions(long now) {
        for (ActiveSession session : new ArrayList<>(sessions.values())) {
            finishSession(session, now, false);
        }
    }

    private void endAllSessions(long now) {
        for (ActiveSession session : new ArrayList<>(sessions.values())) {
            finishSession(session, now, true);
        }
        sessions.clear();
    }

    // ==================== 查询与缓存 ====================

    /** 命令用查询：命中缓存返回实时值，否则同步读库 */
    public StatsView getView(String username) {
        if (username == null) {
            return null;
        }
        Settings current = settings;
        if (!running || current == null || !current.enabled()) {
            return null;
        }
        String key = normName(username);
        long now = System.currentTimeMillis();
        CacheEntry entry = cache.getIfPresent(key);
        // 记账端缓存包含实时增量；只读端每次直接读库保证拿到 Velocity 的最新落库值
        if (entry != null && recorder) {
            return entry.viewAt(current, now);
        }
        PlayerStatsRecord record = database.getPlayerStats(key);
        if (record == null) {
            return null;
        }
        StatsView view = viewOf(record, current, now);
        cache.put(key, new CacheEntry(view, now));
        return view;
    }

    /** PlaceholderAPI 用查询：绝不阻塞，未命中时触发异步加载并返回 null */
    public StatsView getCachedView(String username) {
        if (username == null) {
            return null;
        }
        Settings current = settings;
        if (!running || current == null || !current.enabled()) {
            return null;
        }
        String key = normName(username);
        CacheEntry entry = cache.getIfPresent(key);
        if (entry == null) {
            prefetch(username);
            return null;
        }
        return entry.viewAt(current, System.currentTimeMillis());
    }

    /** 异步预取玩家统计到缓存 */
    public void prefetch(String username) {
        if (username == null || !running) {
            return;
        }
        String key = normName(username);
        if (!loading.add(key)) {
            return;
        }
        reader.execute(() -> {
            try {
                Settings current = settings;
                if (current == null) {
                    return;
                }
                PlayerStatsRecord record = database.getPlayerStats(key);
                if (record != null) {
                    cache.put(key, new CacheEntry(viewOf(record, current, System.currentTimeMillis()), 0L));
                }
            } catch (RuntimeException e) {
                logger.log(Level.FINE, Messages.get(Messages.STATS_GET_FAILED, username), e);
            } finally {
                loading.remove(key);
            }
        });
    }

    private StatsView viewOf(PlayerStatsRecord record, Settings current, long now) {
        int day = current.clock().statsDay(now);
        long today = record.todayEpochDay() == day ? record.todayPlaytime() : 0;
        return new StatsView(record.firstLogin(), record.lastLogout(), record.totalPlaytime(), today,
                day, record.streakPlaytime(), record.streakOfflineTotal(), record.streakStart(),
                false, true);
    }

    public boolean isEnabled() {
        Settings current = settings;
        return running && current != null && current.enabled();
    }

    /** 是否为记账端（负责写库），只读端恒为 false */
    public boolean isRecorder() {
        return recorder;
    }

    public ZoneId zone() {
        Settings current = settings;
        return current != null ? current.clock().zone() : ZoneId.systemDefault();
    }

    public int today() {
        Settings current = settings;
        return current != null ? current.clock().today() : 0;
    }

    public long maxTotalOfflineSeconds() {
        Settings current = settings;
        return current != null ? current.maxTotalOfflineSeconds() : 0;
    }

    // ==================== 配置与调度 ====================

    private Settings buildFromConfig() {
        AuthConfig cfg = config;
        ZoneId zone;
        String tz = cfg.getStatsTimezone();
        if (tz == null || tz.isBlank()) {
            zone = ZoneId.systemDefault();
        } else {
            try {
                zone = ZoneId.of(tz.trim());
            } catch (DateTimeException e) {
                zone = ZoneId.systemDefault();
                logger.warning(Messages.get(Messages.STATS_TIMEZONE_INVALID, tz, zone.getId()));
            }
        }
        LocalTime boundary;
        String boundaryText = cfg.getStatsDayBoundary();
        try {
            boundary = StatsClock.parseBoundary(boundaryText);
        } catch (DateTimeParseException | NullPointerException e) {
            boundary = LocalTime.MIDNIGHT;
            logger.warning(Messages.get(Messages.STATS_BOUNDARY_INVALID, String.valueOf(boundaryText)));
        }
        long maxOffline = Math.max(0, cfg.getStatsMaxOfflineSeconds());
        long maxTotal = Math.max(0, cfg.getStatsMaxTotalOfflineSeconds());
        if (maxTotal < maxOffline) {
            logger.warning(Messages.get(Messages.STATS_CONTINUITY_TOTAL_LESS_THAN_SINGLE,
                    String.valueOf(maxTotal), String.valueOf(maxOffline)));
        }
        int interval = Math.max(10, Math.min(3600, cfg.getStatsFlushIntervalSeconds()));
        return new Settings(cfg.isStatsEnabled(), interval, new StatsClock(zone, boundary), maxOffline, maxTotal);
    }

    private Settings loadMetaOrFallback() {
        StatsMetaRecord meta = database.getStatsMeta();
        if (meta == null) {
            return buildFromConfig();
        }
        try {
            ZoneId zone = ZoneId.of(meta.timezone());
            LocalTime boundary = StatsClock.parseBoundary(meta.dayBoundary());
            int interval = Math.max(10, Math.min(3600, config.getStatsFlushIntervalSeconds()));
            return new Settings(meta.enabled(), interval, new StatsClock(zone, boundary),
                    Math.max(0, meta.maxOfflineSeconds()), Math.max(0, meta.maxTotalOfflineSeconds()));
        } catch (RuntimeException e) {
            logger.warning(Messages.get(Messages.STATS_META_FALLBACK, String.valueOf(e.getMessage())));
            return buildFromConfig();
        }
    }

    private void refreshMeta() {
        if (!running || recorder) {
            return;
        }
        StatsMetaRecord meta = database.getStatsMeta();
        if (meta == null) {
            return;
        }
        Settings current = settings;
        try {
            ZoneId zone = ZoneId.of(meta.timezone());
            LocalTime boundary = StatsClock.parseBoundary(meta.dayBoundary());
            long maxOffline = Math.max(0, meta.maxOfflineSeconds());
            long maxTotal = Math.max(0, meta.maxTotalOfflineSeconds());
            boolean changed = current == null
                    || !current.clock().zone().equals(zone)
                    || !current.clock().boundary().equals(boundary)
                    || current.maxOfflineSeconds() != maxOffline
                    || current.maxTotalOfflineSeconds() != maxTotal
                    || current.enabled() != meta.enabled();
            if (changed) {
                int interval = current != null ? current.flushIntervalSeconds()
                        : Math.max(10, Math.min(3600, config.getStatsFlushIntervalSeconds()));
                settings = new Settings(meta.enabled(), interval, new StatsClock(zone, boundary),
                        maxOffline, maxTotal);
                invalidateCache();
                logClock();
            }
        } catch (RuntimeException e) {
            logger.fine(Messages.get(Messages.STATS_META_FALLBACK, String.valueOf(e.getMessage())));
        }
    }

    private void persistMeta() {
        Settings current = settings;
        if (current == null) {
            return;
        }
        StatsMetaRecord meta = new StatsMetaRecord(current.clock().zoneId(), current.clock().boundaryText(),
                current.maxOfflineSeconds(), current.maxTotalOfflineSeconds(), current.enabled(),
                System.currentTimeMillis());
        database.saveStatsMeta(meta);
    }

    private void recoverSessions() {
        int recovered = database.recoverStatsSessions(System.currentTimeMillis());
        if (recovered > 0) {
            logger.info(Messages.get(Messages.STATS_RECOVERED, String.valueOf(recovered)));
        }
    }

    private void scheduleFlush() {
        cancelFlush();
        Settings current = settings;
        if (!running || !recorder || current == null || !current.enabled()) {
            return;
        }
        long period = current.flushIntervalSeconds();
        flushFuture = scheduler.scheduleAtFixedRate(this::submitFlushTick, period, period, TimeUnit.SECONDS);
    }

    private void cancelFlush() {
        ScheduledFuture<?> future = flushFuture;
        if (future != null) {
            future.cancel(false);
            flushFuture = null;
        }
    }

    private void submitFlushTick() {
        if (!running || !recorder) {
            return;
        }
        Settings current = settings;
        if (current == null || !current.enabled()) {
            return;
        }
        writer.execute(() -> {
            Settings active = settings;
            if (active != null && active.enabled()) {
                flushAllSessions(System.currentTimeMillis());
            }
        });
    }

    private void scheduleMetaRefresh() {
        cancelMetaRefresh();
        if (!running || recorder) {
            return;
        }
        metaFuture = scheduler.scheduleAtFixedRate(this::refreshMeta,
                META_REFRESH_SECONDS, META_REFRESH_SECONDS, TimeUnit.SECONDS);
    }

    private void cancelMetaRefresh() {
        ScheduledFuture<?> future = metaFuture;
        if (future != null) {
            future.cancel(false);
            metaFuture = null;
        }
    }

    private void logClock() {
        Settings current = settings;
        if (current == null) {
            return;
        }
        logger.info(Messages.get(Messages.STATS_CLOCK_INFO, current.clock().zoneId(),
                current.clock().boundaryText(), String.valueOf(current.maxOfflineSeconds()),
                String.valueOf(current.maxTotalOfflineSeconds())));
    }

    private void invalidateCache() {
        cache.invalidateAll();
        loading.clear();
    }

    private static String normName(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    // ==================== 内部类型 ====================

    private record Settings(boolean enabled, int flushIntervalSeconds, StatsClock clock,
                            long maxOfflineSeconds, long maxTotalOfflineSeconds) {
    }

    private record CacheEntry(StatsView base, long liveSinceMillis) {
        StatsView viewAt(Settings current, long now) {
            if (!base.online()) {
                return base;
            }
            long elapsedMillis = Math.max(0, now - liveSinceMillis);
            long addSeconds = elapsedMillis / 1000;
            if (addSeconds <= 0) {
                return base;
            }
            int day = current.clock().statsDay(now);
            long todayMillis = current.clock().millisInStatsDay(liveSinceMillis, now, day);
            long today = (base.statsDay() == day ? base.todaySeconds() : 0) + todayMillis / 1000;
            return new StatsView(base.firstLogin(), base.lastLogout(),
                    base.totalSeconds() + addSeconds, today, day,
                    base.streakSeconds() + addSeconds, base.streakOfflineSeconds(), base.streakStart(),
                    true, true);
        }
    }

    private static final class ActiveSession {
        final String username;
        final long token;
        final long joinMillis;
        long lastFlushMillis;
        long pendingMillis;
        long firstLogin;
        long lastLogout;
        long total;
        long today;
        long streak;
        long offlineTotal;
        long streakStart;
        int statsDay;

        ActiveSession(String username, long token, long joinMillis, long lastFlushMillis,
                      long firstLogin, long lastLogout, long total, long today, long streak,
                      long offlineTotal, long streakStart, int statsDay) {
            this.username = username;
            this.token = token;
            this.joinMillis = joinMillis;
            this.lastFlushMillis = lastFlushMillis;
            this.firstLogin = firstLogin;
            this.lastLogout = lastLogout;
            this.total = total;
            this.today = today;
            this.streak = streak;
            this.offlineTotal = offlineTotal;
            this.streakStart = streakStart;
            this.statsDay = statsDay;
        }

        StatsView view(boolean online) {
            return new StatsView(firstLogin, lastLogout, total, today, statsDay,
                    streak, offlineTotal, streakStart, online, true);
        }
    }
}
