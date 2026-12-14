package com.lonleaf.multiauth.db;

import com.lonleaf.multiauth.Messages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public class SQLiteManager implements DatabaseManager {

    private static final String TABLE_NAME = "multiauth_players";

    private static final String CREATE_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " (" +
            "username TEXT PRIMARY KEY, " +
            "is_premium INTEGER NOT NULL DEFAULT 0, " +
            "uuid TEXT NOT NULL, " +
            "updated_at INTEGER NOT NULL, " +
            "created_at INTEGER NOT NULL DEFAULT 0, " +
            "last_ip TEXT, " +
            "last_world TEXT, " +
            "last_x REAL, " +
            "last_y REAL, " +
            "last_z REAL, " +
            "last_yaw REAL, " +
            "last_pitch REAL)";

    private static final String CREATE_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS idx_" + TABLE_NAME + "_premium ON " + TABLE_NAME + " (is_premium, updated_at)";

    private static final String GET_PLAYER_SQL =
            "SELECT username, is_premium, uuid, updated_at, created_at, last_ip, last_world, last_x, last_y, last_z, last_yaw, last_pitch FROM " + TABLE_NAME + " WHERE username = ?";

    private static final String SAVE_PLAYER_SQL =
            "INSERT OR REPLACE INTO " + TABLE_NAME +
            " (username, is_premium, uuid, updated_at) VALUES (?, ?, ?, ?)";

    /** 条件 UPSERT：如果已有正版记录而新记录非正版，则不覆写；created_at 仅在首次插入时写入 */
    private static final String SAVE_PLAYER_SAFE_SQL =
            "INSERT INTO " + TABLE_NAME +
            " (username, is_premium, uuid, updated_at, created_at) VALUES (?, ?, ?, ?, ?)" +
            " ON CONFLICT(username) DO UPDATE SET" +
            " is_premium = CASE WHEN " + TABLE_NAME + ".is_premium = 1 AND excluded.is_premium = 0" +
            " THEN " + TABLE_NAME + ".is_premium ELSE excluded.is_premium END," +
            " uuid = CASE WHEN " + TABLE_NAME + ".is_premium = 1 AND excluded.is_premium = 0" +
            " THEN " + TABLE_NAME + ".uuid ELSE excluded.uuid END," +
            " updated_at = CASE WHEN " + TABLE_NAME + ".is_premium = 1 AND excluded.is_premium = 0" +
            " THEN " + TABLE_NAME + ".updated_at ELSE excluded.updated_at END," +
            " created_at = " + TABLE_NAME + ".created_at";

    private static final String EXISTS_SQL =
            "SELECT 1 FROM " + TABLE_NAME + " WHERE username = ?";

    private static final String SELECT_ALL_SQL =
            "SELECT username, is_premium, uuid, updated_at, created_at, last_ip FROM " + TABLE_NAME;

    private static final String UPDATE_PLAYER_LOCATION_SQL =
            "UPDATE " + TABLE_NAME + " SET last_world = ?, last_x = ?, last_y = ?, last_z = ?, " +
            "last_yaw = ?, last_pitch = ? WHERE username = ?";

    /** 更新玩家最后登录 IP（正版记录，/multiauth info 使用） */
    private static final String UPDATE_PLAYER_LAST_IP_SQL =
            "UPDATE " + TABLE_NAME + " SET last_ip = ? WHERE username = ?";

    /** 按最近一次登录 IP 反查关联账号（多账号检测）：离线账号表 + 正版玩家表（is_premium=1），UNION 去重 */
    private static final String GET_ACCOUNTS_BY_LAST_IP_SQL =
            "SELECT username FROM multiauth_auth WHERE last_ip = ? AND username IS NOT NULL " +
            "UNION " +
            "SELECT username FROM " + TABLE_NAME + " WHERE is_premium = 1 AND last_ip = ? AND username IS NOT NULL " +
            "ORDER BY username";

    private static final String CREATE_AUTH_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS multiauth_auth (" +
            "username TEXT PRIMARY KEY, " +
            "password_hash TEXT NOT NULL, " +
            "register_time INTEGER NOT NULL, " +
            "last_login_time INTEGER NOT NULL DEFAULT 0, " +
            "last_ip TEXT)";

    private static final String CREATE_AUTH_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS idx_multiauth_auth_username ON multiauth_auth (username)";

    private static final String GET_AUTH_ACCOUNT_SQL =
            "SELECT username, password_hash, register_time, last_login_time, last_ip FROM multiauth_auth WHERE username = ?";

    private static final String SAVE_AUTH_ACCOUNT_SQL =
            "INSERT OR REPLACE INTO multiauth_auth (username, password_hash, register_time, last_login_time, last_ip) VALUES (?, ?, ?, ?, ?)";

    private static final String UPDATE_AUTH_PASSWORD_SQL =
            "UPDATE multiauth_auth SET password_hash = ? WHERE username = ?";

    private static final String UPDATE_AUTH_LOGIN_SQL =
            "UPDATE multiauth_auth SET last_login_time = ?, last_ip = ? WHERE username = ?";

    private static final String DELETE_AUTH_ACCOUNT_SQL =
            "DELETE FROM multiauth_auth WHERE username = ?";

    private static final String AUTH_ACCOUNT_EXISTS_SQL =
            "SELECT 1 FROM multiauth_auth WHERE username = ?";

    private static final String CREATE_LOGIN_HISTORY_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS multiauth_login_history (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "username TEXT NOT NULL, " +
            "ip TEXT NOT NULL, " +
            "login_time INTEGER NOT NULL, " +
            "success INTEGER NOT NULL DEFAULT 1, " +
            "country TEXT, " +
            "city TEXT)";

    private static final String CREATE_LOGIN_HISTORY_INDEX_USER_TIME_SQL =
            "CREATE INDEX IF NOT EXISTS idx_multiauth_login_history_user_time ON multiauth_login_history (username, login_time DESC)";

    private static final String CREATE_LOGIN_HISTORY_INDEX_IP_SQL =
            "CREATE INDEX IF NOT EXISTS idx_multiauth_login_history_ip ON multiauth_login_history (ip)";

    private static final String RECORD_LOGIN_HISTORY_SQL =
            "INSERT INTO multiauth_login_history (username, ip, login_time, success, country, city) VALUES (?, ?, ?, ?, ?, ?)";

    private static final String GET_RECENT_LOGIN_HISTORY_SQL =
            "SELECT username, ip, login_time, success, country, city FROM multiauth_login_history WHERE username = ? AND success = 1 ORDER BY login_time DESC LIMIT ?";

    private static final String TRIM_LOGIN_HISTORY_SQL =
            "DELETE FROM multiauth_login_history WHERE username = ? AND id NOT IN (SELECT id FROM multiauth_login_history WHERE username = ? ORDER BY login_time DESC LIMIT ?)";

    private static final String CREATE_IP_STATS_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS multiauth_ip_stats (" +
            "ip TEXT PRIMARY KEY, " +
            "account_count INTEGER NOT NULL DEFAULT 0, " +
            "failed_attempts INTEGER NOT NULL DEFAULT 0, " +
            "last_failure_time INTEGER NOT NULL DEFAULT 0, " +
            "cooldown_until INTEGER NOT NULL DEFAULT 0)";

    private static final String GET_IP_STATS_SQL =
            "SELECT ip, account_count, failed_attempts, last_failure_time, cooldown_until FROM multiauth_ip_stats WHERE ip = ?";

    private static final String UPSERT_IP_ACCOUNT_COUNT_SQL =
            "INSERT INTO multiauth_ip_stats (ip, account_count, failed_attempts, last_failure_time, cooldown_until) VALUES (?, 1, 0, 0, 0) ON CONFLICT(ip) DO UPDATE SET account_count = account_count + 1";

    private static final String DECREMENT_IP_ACCOUNT_COUNT_SQL =
            "UPDATE multiauth_ip_stats SET account_count = account_count - 1 WHERE ip = ? AND account_count > 0";

    // ==================== 玩家游玩统计 ====================

    private static final String STATS_TABLE_NAME = "multiauth_player_stats";
    private static final String STATS_META_TABLE_NAME = "multiauth_stats_meta";

    private static final String CREATE_STATS_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS " + STATS_TABLE_NAME + " (" +
            "username TEXT PRIMARY KEY, " +
            "first_login INTEGER NOT NULL DEFAULT 0, " +
            "last_logout INTEGER NOT NULL DEFAULT 0, " +
            "total_playtime INTEGER NOT NULL DEFAULT 0, " +
            "today_playtime INTEGER NOT NULL DEFAULT 0, " +
            "today_epoch_day INTEGER NOT NULL DEFAULT 0, " +
            "streak_playtime INTEGER NOT NULL DEFAULT 0, " +
            "streak_offline_total INTEGER NOT NULL DEFAULT 0, " +
            "streak_start INTEGER NOT NULL DEFAULT 0, " +
            "session_start INTEGER NOT NULL DEFAULT 0, " +
            "updated_at INTEGER NOT NULL DEFAULT 0)";

    private static final String CREATE_STATS_META_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS " + STATS_META_TABLE_NAME + " (" +
            "id INTEGER PRIMARY KEY, " +
            "timezone TEXT NOT NULL, " +
            "day_boundary TEXT NOT NULL, " +
            "max_offline_seconds INTEGER NOT NULL DEFAULT 0, " +
            "max_total_offline_seconds INTEGER NOT NULL DEFAULT 0, " +
            "enabled INTEGER NOT NULL DEFAULT 1, " +
            "updated_at INTEGER NOT NULL DEFAULT 0)";

    private static final String GET_STATS_SQL =
            "SELECT username, first_login, last_logout, total_playtime, today_playtime, today_epoch_day, " +
            "streak_playtime, streak_offline_total, streak_start, session_start, updated_at " +
            "FROM " + STATS_TABLE_NAME + " WHERE username = ?";

    private static final String BEGIN_SESSION_SQL =
            "INSERT INTO " + STATS_TABLE_NAME +
            " (username, first_login, today_playtime, today_epoch_day, streak_playtime, streak_offline_total, " +
            "streak_start, session_start, updated_at) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?)" +
            " ON CONFLICT(username) DO UPDATE SET" +
            " first_login = CASE WHEN " + STATS_TABLE_NAME + ".first_login = 0" +
            " THEN excluded.first_login ELSE " + STATS_TABLE_NAME + ".first_login END," +
            " today_playtime = CASE WHEN " + STATS_TABLE_NAME + ".today_epoch_day <> excluded.today_epoch_day" +
            " THEN 0 ELSE " + STATS_TABLE_NAME + ".today_playtime END," +
            " today_epoch_day = excluded.today_epoch_day," +
            " streak_playtime = excluded.streak_playtime," +
            " streak_offline_total = excluded.streak_offline_total," +
            " streak_start = excluded.streak_start," +
            " session_start = excluded.session_start," +
            " updated_at = excluded.updated_at";

    private static final String ADD_PLAYTIME_SQL =
            "INSERT INTO " + STATS_TABLE_NAME +
            " (username, total_playtime, today_playtime, today_epoch_day, streak_playtime, updated_at)" +
            " VALUES (?, ?, ?, ?, ?, ?)" +
            " ON CONFLICT(username) DO UPDATE SET" +
            " total_playtime = " + STATS_TABLE_NAME + ".total_playtime + excluded.total_playtime," +
            " today_playtime = CASE WHEN " + STATS_TABLE_NAME + ".today_epoch_day = excluded.today_epoch_day" +
            " THEN " + STATS_TABLE_NAME + ".today_playtime + excluded.today_playtime" +
            " ELSE excluded.today_playtime END," +
            " today_epoch_day = excluded.today_epoch_day," +
            " streak_playtime = " + STATS_TABLE_NAME + ".streak_playtime + excluded.streak_playtime," +
            " updated_at = excluded.updated_at";

    private static final String END_SESSION_SQL =
            "INSERT INTO " + STATS_TABLE_NAME +
            " (username, total_playtime, today_playtime, today_epoch_day, streak_playtime, last_logout, " +
            "session_start, updated_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)" +
            " ON CONFLICT(username) DO UPDATE SET" +
            " total_playtime = " + STATS_TABLE_NAME + ".total_playtime + excluded.total_playtime," +
            " today_playtime = CASE WHEN " + STATS_TABLE_NAME + ".today_epoch_day = excluded.today_epoch_day" +
            " THEN " + STATS_TABLE_NAME + ".today_playtime + excluded.today_playtime" +
            " ELSE excluded.today_playtime END," +
            " today_epoch_day = excluded.today_epoch_day," +
            " streak_playtime = " + STATS_TABLE_NAME + ".streak_playtime + excluded.streak_playtime," +
            " last_logout = excluded.last_logout," +
            " session_start = 0," +
            " updated_at = excluded.updated_at";

    private static final String RECOVER_SESSIONS_SQL =
            "UPDATE " + STATS_TABLE_NAME +
            " SET last_logout = updated_at, session_start = 0, updated_at = ? WHERE session_start > 0";

    private static final String GET_STATS_META_SQL =
            "SELECT timezone, day_boundary, max_offline_seconds, max_total_offline_seconds, enabled, updated_at " +
            "FROM " + STATS_META_TABLE_NAME + " WHERE id = 1";

    private static final String SAVE_STATS_META_SQL =
            "INSERT INTO " + STATS_META_TABLE_NAME +
            " (id, timezone, day_boundary, max_offline_seconds, max_total_offline_seconds, enabled, updated_at)" +
            " VALUES (1, ?, ?, ?, ?, ?, ?)" +
            " ON CONFLICT(id) DO UPDATE SET" +
            " timezone = excluded.timezone," +
            " day_boundary = excluded.day_boundary," +
            " max_offline_seconds = excluded.max_offline_seconds," +
            " max_total_offline_seconds = excluded.max_total_offline_seconds," +
            " enabled = excluded.enabled," +
            " updated_at = excluded.updated_at";

    private static final String BACKFILL_STATS_PLAYERS_SQL =
            "INSERT INTO " + STATS_TABLE_NAME +
            " (username, first_login, last_logout, total_playtime, today_playtime, today_epoch_day," +
            " streak_playtime, streak_offline_total, streak_start, session_start, updated_at)" +
            " SELECT p.username," +
            " COALESCE(NULLIF(p.created_at, 0)," +
            " (SELECT MIN(h.login_time) FROM multiauth_login_history h" +
            "  WHERE h.username = p.username AND h.success = 1)," +
            " (SELECT a.register_time FROM multiauth_auth a WHERE a.username = p.username)," +
            " 0)," +
            " 0, 0, 0, 0, 0, 0, 0, 0, p.updated_at" +
            " FROM " + TABLE_NAME + " p" +
            " WHERE NOT EXISTS (SELECT 1 FROM " + STATS_TABLE_NAME + " s WHERE s.username = p.username)";

    private static final String BACKFILL_STATS_AUTH_SQL =
            "INSERT INTO " + STATS_TABLE_NAME +
            " (username, first_login, last_logout, total_playtime, today_playtime, today_epoch_day," +
            " streak_playtime, streak_offline_total, streak_start, session_start, updated_at)" +
            " SELECT a.username, a.register_time, 0, 0, 0, 0, 0, 0, 0, 0, a.last_login_time" +
            " FROM multiauth_auth a" +
            " WHERE NOT EXISTS (SELECT 1 FROM " + STATS_TABLE_NAME + " s WHERE s.username = a.username)";

    private final Path dbPath;
    private final Logger logger;
    private Connection connection;

    public SQLiteManager(Path dbPath, Logger logger) {
        this.dbPath = dbPath;
        this.logger = logger;
    }

    @Override
    public synchronized void connect() throws SQLException {
        // 重连前关闭旧连接，避免连接泄漏
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                logger.fine(Messages.get(Messages.DB_CLOSE_OLD_CONNECTION_FAILED, e.getMessage()));
            }
            connection = null;
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC driver not found", e);
        }
        Path parent = dbPath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                throw new SQLException("Could not create database directory: " + parent, e);
            }
        }
        String url = "jdbc:sqlite:" + dbPath.toAbsolutePath().toString().replace('\\', '/');
        connection = DriverManager.getConnection(url);
        try (Statement stmt = connection.createStatement()) {
            // 启用 WAL 模式提升并发读性能，busy_timeout 避免锁竞争直接报错
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA busy_timeout=5000;");
            stmt.execute("PRAGMA synchronous=NORMAL;");
            stmt.execute(CREATE_TABLE_SQL);
            stmt.execute(CREATE_INDEX_SQL);
            stmt.execute(CREATE_AUTH_TABLE_SQL);
            stmt.execute(CREATE_AUTH_INDEX_SQL);
            stmt.execute(CREATE_LOGIN_HISTORY_TABLE_SQL);
            stmt.execute(CREATE_LOGIN_HISTORY_INDEX_USER_TIME_SQL);
            stmt.execute(CREATE_LOGIN_HISTORY_INDEX_IP_SQL);
            stmt.execute(CREATE_IP_STATS_TABLE_SQL);
            // 迁移：为旧表添加 last_location 列（如不存在）
            addColumnIfNotExists(stmt, "last_world", "TEXT");
            addColumnIfNotExists(stmt, "last_x", "REAL");
            addColumnIfNotExists(stmt, "last_y", "REAL");
            addColumnIfNotExists(stmt, "last_z", "REAL");
            addColumnIfNotExists(stmt, "last_yaw", "REAL");
            addColumnIfNotExists(stmt, "last_pitch", "REAL");
            // 迁移：首次进入时间与最后登录 IP（如不存在）
            addColumnIfNotExists(stmt, "created_at", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfNotExists(stmt, "last_ip", "TEXT");
            // 玩家游玩统计表：首次创建时回填历史玩家的首次登录时间（依赖上面已补齐的 created_at）
            boolean statsTableExisted = statsTableExists(STATS_TABLE_NAME);
            stmt.execute(CREATE_STATS_TABLE_SQL);
            stmt.execute(CREATE_STATS_META_TABLE_SQL);
            if (!statsTableExisted) {
                backfillStats(stmt);
            }
        }
    }

    @Override
    public synchronized void disconnect() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                logger.log(Level.WARNING, Messages.DB_CLOSE_FAILED, e);
            } finally {
                connection = null;
            }
        }
    }

    @Override
    public synchronized boolean isConnected() {
        try {
            return connection != null && !connection.isClosed();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.DB_STATE_CHECK_FAILED, e);
            return false;
        }
    }

    @Override
    public synchronized boolean ping() {
        if (!isConnected()) {
            return false;
        }
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT 1")) {
            return rs.next();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.DB_PING_EXCEPTION, e);
            return false;
        }
    }

    @Override
    public synchronized PlayerRecord getPlayer(String username) {
        if (!isConnected()) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(GET_PLAYER_SQL)) {
            ps.setString(1, normName(username));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String name = rs.getString("username");
                    boolean isPremium = rs.getInt("is_premium") != 0;
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(rs.getString("uuid"));
                    } catch (IllegalArgumentException e) {
                        logger.warning(Messages.get(Messages.DB_PARSE_UUID_FAILED, username, e.getMessage()));
                        return null;
                    }
                    long updatedAt = rs.getLong("updated_at");
                    long createdAt = rs.getLong("created_at");
                    String lastIp = rs.getString("last_ip");
                    String lastWorld = rs.getString("last_world");
                    double lastX = rs.getDouble("last_x");
                    double lastY = rs.getDouble("last_y");
                    double lastZ = rs.getDouble("last_z");
                    float lastYaw = rs.getFloat("last_yaw");
                    float lastPitch = rs.getFloat("last_pitch");
                    return new PlayerRecord(name, isPremium, uuid, updatedAt, createdAt, lastIp,
                            lastWorld, lastX, lastY, lastZ, lastYaw, lastPitch);
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_GET_PLAYER_FAILED, username), e);
        }
        return null;
    }

    @Override
    public synchronized void savePlayer(String username, boolean isPremium, UUID uuid) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(SAVE_PLAYER_SQL)) {
            ps.setString(1, normName(username));
            ps.setInt(2, isPremium ? 1 : 0);
            ps.setString(3, uuid.toString());
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_SAVE_PLAYER_FAILED, username), e);
        }
    }

    @Override
    public synchronized void savePlayerSafe(String username, boolean isPremium, UUID uuid) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(SAVE_PLAYER_SAFE_SQL)) {
            ps.setString(1, normName(username));
            ps.setInt(2, isPremium ? 1 : 0);
            ps.setString(3, uuid.toString());
            ps.setLong(4, System.currentTimeMillis());
            // created_at 仅在首次插入时生效，UPSERT 冲突时保持原值
            ps.setLong(5, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_SAVE_PLAYER_SAFE_FAILED, username), e);
        }
    }

    @Override
    public synchronized void updatePlayerLastIp(String username, String ip) {
        if (!isConnected() || ip == null) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(UPDATE_PLAYER_LAST_IP_SQL)) {
            ps.setString(1, ip);
            ps.setString(2, normName(username));
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_UPDATE_LOCATION_FAILED, username), e);
        }
    }

    @Override
    public synchronized List<String> getAccountsByLastIp(String ip) {
        if (!isConnected() || ip == null) {
            return new ArrayList<>();
        }
        List<String> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(GET_ACCOUNTS_BY_LAST_IP_SQL)) {
            ps.setString(1, ip);
            ps.setString(2, ip);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString("username"));
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_GET_ACCOUNTS_BY_IP_FAILED, ip), e);
        }
        return result;
    }

    @Override
    public synchronized void updatePlayerLocation(String username, String world, double x, double y, double z, float yaw, float pitch) {
        if (!isConnected()) return;
        try (PreparedStatement ps = connection.prepareStatement(UPDATE_PLAYER_LOCATION_SQL)) {
            ps.setString(1, world);
            ps.setDouble(2, x);
            ps.setDouble(3, y);
            ps.setDouble(4, z);
            ps.setFloat(5, yaw);
            ps.setFloat(6, pitch);
            ps.setString(7, normName(username));
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_UPDATE_LOCATION_FAILED, username), e);
        }
    }

    @Override
    public synchronized boolean exists(String username) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(EXISTS_SQL)) {
            ps.setString(1, normName(username));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_EXISTS_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized int countRecords() {
        if (!isConnected()) {
            return -1;
        }
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + TABLE_NAME)) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.DB_COUNT_FAILED, e);
            return -1;
        }
    }

    @Override
    public synchronized int countPremiumRecords() {
        if (!isConnected()) {
            return -1;
        }
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + TABLE_NAME + " WHERE is_premium = 1")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.DB_COUNT_PREMIUM_FAILED, e);
            return -1;
        }
    }

    @Override
    public synchronized int migrateTo(DatabaseManager target) {
        if (!isConnected()) {
            return 0;
        }
        int count = 0;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(SELECT_ALL_SQL)) {
            while (rs.next()) {
                String name = rs.getString("username");
                boolean isPremium = rs.getInt("is_premium") != 0;
                UUID uuid;
                try {
                    uuid = UUID.fromString(rs.getString("uuid"));
                } catch (IllegalArgumentException e) {
                    logger.warning(Messages.get(Messages.DB_PARSE_UUID_FAILED, name, e.getMessage()));
                    continue;
                }
                // savePlayerSafe：条件 UPSERT，避免目标库中已有的正版记录被离线记录覆盖（#9）
                target.savePlayerSafe(name, isPremium, uuid);
                count++;
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.DB_MIGRATION_EXCEPTION, e);
        }
        return count;
    }

    @Override
    public synchronized void backup(Path target) throws SQLException, IOException {
        if (!isConnected()) {
            throw new SQLException("SQLite database is not connected");
        }
        // 执行 WAL checkpoint，将 WAL 日志合并到主数据库文件，确保备份文件包含所有数据
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA wal_checkpoint(FULL);");
        }
        // 复制数据库文件到目标路径
        Files.copy(dbPath, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Minecraft 用户名格式：1-16 字符，[A-Za-z0-9_] */
    static boolean isValidUsername(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    /** 检查表中列是否存在，不存在则添加（用于旧表迁移） */
    private void addColumnIfNotExists(Statement stmt, String columnName, String columnType) {
        try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + TABLE_NAME + ")")) {
            while (rs.next()) {
                if (columnName.equalsIgnoreCase(rs.getString("name"))) return;
            }
        } catch (SQLException e) {
            logger.fine(Messages.get(Messages.DB_COLUMN_EXISTS, e.getMessage()));
        }
        try {
            stmt.execute("ALTER TABLE " + TABLE_NAME + " ADD COLUMN " + columnName + " " + columnType);
        } catch (SQLException e) {
            logger.fine(Messages.get(Messages.DB_COLUMN_EXISTS, e.getMessage()));
        }
    }

    /** UUID 格式：8-4-4-4-12 hex */
    static boolean isValidUuid(String uuid) {
        return uuid != null && uuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }

    /** 规范化用户名：统一小写（Minecraft 用户名不区分大小写，DAO 层统一存储与查询语义） */
    private static String normName(String username) {
        return username == null ? null : username.toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public synchronized void createAuthTable() {
        if (!isConnected()) {
            return;
        }
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(CREATE_AUTH_TABLE_SQL);
            stmt.execute(CREATE_AUTH_INDEX_SQL);
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_CREATE_AUTH_TABLE_FAILED), e);
        }
    }

    @Override
    public synchronized AuthAccount getAuthAccount(String username) {
        if (!isConnected()) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(GET_AUTH_ACCOUNT_SQL)) {
            ps.setString(1, normName(username));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String name = rs.getString("username");
                    String passwordHash = rs.getString("password_hash");
                    long registerTime = rs.getLong("register_time");
                    long lastLoginTime = rs.getLong("last_login_time");
                    String lastIp = rs.getString("last_ip");
                    return new AuthAccount(name, passwordHash, registerTime, lastLoginTime, lastIp);
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_GET_AUTH_ACCOUNT_FAILED, username), e);
        }
        return null;
    }

    @Override
    public synchronized boolean saveAuthAccount(AuthAccount account) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(SAVE_AUTH_ACCOUNT_SQL)) {
            ps.setString(1, normName(account.username()));
            ps.setString(2, account.passwordHash());
            ps.setLong(3, account.registerTime());
            ps.setLong(4, account.lastLoginTime());
            ps.setString(5, account.lastIp());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_SAVE_AUTH_ACCOUNT_FAILED, account.username()), e);
            return false;
        }
    }

    @Override
    public synchronized boolean updateAuthPassword(String username, String passwordHash) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(UPDATE_AUTH_PASSWORD_SQL)) {
            ps.setString(1, passwordHash);
            ps.setString(2, normName(username));
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_UPDATE_AUTH_PASSWORD_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized void updateAuthLogin(String username, long loginTime, String ip) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(UPDATE_AUTH_LOGIN_SQL)) {
            ps.setLong(1, loginTime);
            ps.setString(2, ip);
            ps.setString(3, normName(username));
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_UPDATE_AUTH_LOGIN_FAILED, username), e);
        }
    }

    @Override
    public synchronized boolean deleteAuthAccount(String username) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(DELETE_AUTH_ACCOUNT_SQL)) {
            ps.setString(1, normName(username));
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_DELETE_AUTH_ACCOUNT_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized boolean authAccountExists(String username) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(AUTH_ACCOUNT_EXISTS_SQL)) {
            ps.setString(1, normName(username));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_AUTH_ACCOUNT_EXISTS_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized void createLoginHistoryTable() {
        if (!isConnected()) {
            return;
        }
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(CREATE_LOGIN_HISTORY_TABLE_SQL);
            stmt.execute(CREATE_LOGIN_HISTORY_INDEX_USER_TIME_SQL);
            stmt.execute(CREATE_LOGIN_HISTORY_INDEX_IP_SQL);
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_CREATE_LOGIN_HISTORY_TABLE_FAILED), e);
        }
    }

    @Override
    public synchronized void recordLoginHistory(String username, String ip, long loginTime, boolean success, String country, String city) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(RECORD_LOGIN_HISTORY_SQL)) {
            ps.setString(1, normName(username));
            ps.setString(2, ip);
            ps.setLong(3, loginTime);
            ps.setInt(4, success ? 1 : 0);
            ps.setString(5, country);
            ps.setString(6, city);
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_RECORD_LOGIN_HISTORY_FAILED, username), e);
        }
    }

    @Override
    public synchronized List<LoginHistoryRecord> getRecentLoginHistory(String username, int limit) {
        if (!isConnected()) {
            return new ArrayList<>();
        }
        List<LoginHistoryRecord> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(GET_RECENT_LOGIN_HISTORY_SQL)) {
            ps.setString(1, normName(username));
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("username");
                    String ip = rs.getString("ip");
                    long loginTime = rs.getLong("login_time");
                    boolean success = rs.getInt("success") != 0;
                    String country = rs.getString("country");
                    String city = rs.getString("city");
                    result.add(new LoginHistoryRecord(name, ip, loginTime, success, country, city));
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_GET_LOGIN_HISTORY_FAILED, username), e);
        }
        return result;
    }

    @Override
    public synchronized List<LoginHistoryRecord> getLoginHistoryChecked(String username, int limit) throws SQLException {
        if (!isConnected()) {
            throw new SQLException("database not connected");
        }
        List<LoginHistoryRecord> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(GET_RECENT_LOGIN_HISTORY_SQL)) {
            ps.setString(1, normName(username));
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("username");
                    String ip = rs.getString("ip");
                    long loginTime = rs.getLong("login_time");
                    boolean success = rs.getInt("success") != 0;
                    String country = rs.getString("country");
                    String city = rs.getString("city");
                    result.add(new LoginHistoryRecord(name, ip, loginTime, success, country, city));
                }
            }
        }
        return result;
    }

    @Override
    public synchronized void trimLoginHistory(String username, int maxRecords) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(TRIM_LOGIN_HISTORY_SQL)) {
            ps.setString(1, normName(username));
            ps.setString(2, normName(username));
            ps.setInt(3, maxRecords);
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_TRIM_LOGIN_HISTORY_FAILED, username), e);
        }
    }

    @Override
    public synchronized void createIpStatsTable() {
        if (!isConnected()) {
            return;
        }
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(CREATE_IP_STATS_TABLE_SQL);
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_CREATE_IP_STATS_TABLE_FAILED), e);
        }
    }

    @Override
    public synchronized IpStatsRecord getIpStats(String ip) {
        if (!isConnected()) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(GET_IP_STATS_SQL)) {
            ps.setString(1, ip);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String ipAddr = rs.getString("ip");
                    int accountCount = rs.getInt("account_count");
                    int failedAttempts = rs.getInt("failed_attempts");
                    long lastFailureTime = rs.getLong("last_failure_time");
                    long cooldownUntil = rs.getLong("cooldown_until");
                    return new IpStatsRecord(ipAddr, accountCount, failedAttempts, lastFailureTime, cooldownUntil);
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_GET_IP_STATS_FAILED, ip), e);
        }
        return null;
    }

    @Override
    public synchronized void incrementIpAccountCount(String ip) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_IP_ACCOUNT_COUNT_SQL)) {
            ps.setString(1, ip);
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_INCREMENT_IP_ACCOUNT_FAILED, ip), e);
        }
    }

    @Override
    public synchronized void decrementIpAccountCount(String ip) {
        if (!isConnected()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(DECREMENT_IP_ACCOUNT_COUNT_SQL)) {
            ps.setString(1, ip);
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.DB_DECREMENT_IP_ACCOUNT_FAILED, ip), e);
        }
    }

    // ==================== 玩家游玩统计 ====================

    private boolean statsTableExists(String tableName) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void backfillStats(Statement stmt) {
        try {
            stmt.execute(BACKFILL_STATS_PLAYERS_SQL);
            stmt.execute(BACKFILL_STATS_AUTH_SQL);
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_BACKFILL_FAILED, e.getMessage()), e);
        }
    }

    @Override
    public synchronized PlayerStatsRecord getPlayerStats(String username) {
        if (!isConnected()) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(GET_STATS_SQL)) {
            ps.setString(1, normName(username));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new PlayerStatsRecord(
                            rs.getString("username"),
                            rs.getLong("first_login"),
                            rs.getLong("last_logout"),
                            rs.getLong("total_playtime"),
                            rs.getLong("today_playtime"),
                            rs.getInt("today_epoch_day"),
                            rs.getLong("streak_playtime"),
                            rs.getLong("streak_offline_total"),
                            rs.getLong("streak_start"),
                            rs.getLong("session_start"),
                            rs.getLong("updated_at"));
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_GET_FAILED, username), e);
        }
        return null;
    }

    @Override
    public synchronized boolean beginPlayerSession(String username, long now, int epochDay,
                                                   long streakPlaytime, long streakOfflineTotal, long streakStart) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(BEGIN_SESSION_SQL)) {
            ps.setString(1, normName(username));
            ps.setLong(2, now);
            ps.setInt(3, epochDay);
            ps.setLong(4, streakPlaytime);
            ps.setLong(5, streakOfflineTotal);
            ps.setLong(6, streakStart);
            ps.setLong(7, now);
            ps.setLong(8, now);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_SAVE_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized boolean addPlayerPlaytime(String username, long totalDelta, long todayDelta,
                                                  int epochDay, long now) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(ADD_PLAYTIME_SQL)) {
            ps.setString(1, normName(username));
            ps.setLong(2, totalDelta);
            ps.setLong(3, todayDelta);
            ps.setInt(4, epochDay);
            ps.setLong(5, totalDelta);
            ps.setLong(6, now);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_FLUSH_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized boolean endPlayerSession(String username, long totalDelta, long todayDelta,
                                                 int epochDay, long logoutTime, long now) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(END_SESSION_SQL)) {
            ps.setString(1, normName(username));
            ps.setLong(2, totalDelta);
            ps.setLong(3, todayDelta);
            ps.setInt(4, epochDay);
            ps.setLong(5, totalDelta);
            ps.setLong(6, logoutTime);
            ps.setLong(7, now);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_SAVE_FAILED, username), e);
            return false;
        }
    }

    @Override
    public synchronized int recoverStatsSessions(long now) {
        if (!isConnected()) {
            return -1;
        }
        try (PreparedStatement ps = connection.prepareStatement(RECOVER_SESSIONS_SQL)) {
            ps.setLong(1, now);
            return ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.get(Messages.STATS_RECOVER_FAILED, e.getMessage()), e);
            return -1;
        }
    }

    @Override
    public synchronized StatsMetaRecord getStatsMeta() {
        if (!isConnected()) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(GET_STATS_META_SQL);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return new StatsMetaRecord(
                        rs.getString("timezone"),
                        rs.getString("day_boundary"),
                        rs.getLong("max_offline_seconds"),
                        rs.getLong("max_total_offline_seconds"),
                        rs.getInt("enabled") != 0,
                        rs.getLong("updated_at"));
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.STATS_META_LOAD_FAILED, e);
        }
        return null;
    }

    @Override
    public synchronized boolean saveStatsMeta(StatsMetaRecord meta) {
        if (!isConnected()) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement(SAVE_STATS_META_SQL)) {
            ps.setString(1, meta.timezone());
            ps.setString(2, meta.dayBoundary());
            ps.setLong(3, meta.maxOfflineSeconds());
            ps.setLong(4, meta.maxTotalOfflineSeconds());
            ps.setInt(5, meta.enabled() ? 1 : 0);
            ps.setLong(6, meta.updatedAt());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            logger.log(Level.WARNING, Messages.STATS_META_SAVE_FAILED, e);
            return false;
        }
    }
}
