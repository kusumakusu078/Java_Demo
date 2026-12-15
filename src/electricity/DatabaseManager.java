package electricity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.sqlite.SQLiteConfig;

public class DatabaseManager {

    private static final String DB_URL = "jdbc:sqlite:electricity.db";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final SQLiteConfig CONFIG = new SQLiteConfig();

    static {
        CONFIG.setJournalMode(SQLiteConfig.JournalMode.WAL);
        CONFIG.setBusyTimeout(5000);
        CONFIG.enforceForeignKeys(true);
        CONFIG.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
    }

    public static Connection getConnection() throws SQLException {
        return CONFIG.createConnection(DB_URL);
    }

    public static class User {
        private final int id;
        private final String username;
        private final String fullName;

        public User(int id, String username, String fullName) {
            this.id = id;
            this.username = username;
            this.fullName = fullName;
        }

        public int getId() { return id; }
        public String getUsername() { return username; }
        public String getFullName() { return fullName; }
    }

    public static class DbAppliance {
        private final int id;
        private final String name;
        private final double watts;
        private final double hoursPerDay;
        private final int quantity;

        public DbAppliance(int id, String name, double watts, double hoursPerDay, int quantity) {
            this.id = id;
            this.name = name;
            this.watts = watts;
            this.hoursPerDay = hoursPerDay;
            this.quantity = quantity;
        }

        public int getId() { return id; }
        public String getName() { return name; }
        public double getWatts() { return watts; }
        public double getHoursPerDay() { return hoursPerDay; }
        public int getQuantity() { return quantity; }

        public Appliance toAppliance() {
            return new Appliance(name, watts, hoursPerDay, quantity);
        }
    }

    public static class DbTariff {
        private final String limitsCsv;
        private final String ratesCsv;
        private final double fixedCharge;

        public DbTariff(String limitsCsv, String ratesCsv, double fixedCharge) {
            this.limitsCsv = limitsCsv;
            this.ratesCsv = ratesCsv;
            this.fixedCharge = fixedCharge;
        }

        public String getLimitsCsv() { return limitsCsv; }
        public String getRatesCsv() { return ratesCsv; }
        public double getFixedCharge() { return fixedCharge; }
    }

    public static class BillLog {
        private final int id;
        private final String monthYear;
        private final double units;
        private final double bill;
        private final String createdAt;

        public BillLog(int id, String monthYear, double units, double bill, String createdAt) {
            this.id = id;
            this.monthYear = monthYear;
            this.units = units;
            this.bill = bill;
            this.createdAt = createdAt;
        }

        public int getId() { return id; }
        public String getMonthYear() { return monthYear; }
        public double getUnits() { return units; }
        public double getBill() { return bill; }
        public String getCreatedAt() { return createdAt; }
    }

    public static class AlertSettings {
        private final String email;
        private final double monthlyBudget;
        private final String budgetAlertMonth;

        public AlertSettings(String email, double monthlyBudget, String budgetAlertMonth) {
            this.email = email;
            this.monthlyBudget = monthlyBudget;
            this.budgetAlertMonth = budgetAlertMonth;
        }

        public String getEmail() { return email; }
        public double getMonthlyBudget() { return monthlyBudget; }
        /** The month ("yyyy-MM") a budget alert was last sent, or null. */
        public String getBudgetAlertMonth() { return budgetAlertMonth; }
    }

    public static synchronized void initialize() {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            System.err.println("SQLite JDBC Driver not found in classpath.");
        }

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL;");
            stmt.execute("PRAGMA busy_timeout = 5000;");
            stmt.execute("PRAGMA foreign_keys = ON;");

            // Users table
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS users (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  username TEXT UNIQUE NOT NULL COLLATE NOCASE," +
                "  password_hash TEXT NOT NULL," +
                "  salt TEXT NOT NULL," +
                "  full_name TEXT," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");"
            );

            // Sessions table
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS sessions (" +
                "  token TEXT PRIMARY KEY," +
                "  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");"
            );

            // Appliances table
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS appliances (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE," +
                "  name TEXT NOT NULL," +
                "  watts REAL NOT NULL," +
                "  hours_per_day REAL NOT NULL," +
                "  quantity INTEGER NOT NULL DEFAULT 1," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");"
            );

            // Tariffs table
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS tariffs (" +
                "  user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE," +
                "  limits_csv TEXT NOT NULL," +
                "  rates_csv TEXT NOT NULL," +
                "  fixed_charge REAL DEFAULT 0.0," +
                "  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");"
            );

            // Bill History log table
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS bill_history (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE," +
                "  month_year TEXT NOT NULL," +
                "  units REAL NOT NULL," +
                "  bill REAL NOT NULL," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");"
            );

            // Password reset codes (one active code per user; stored hashed)
            stmt.execute(
                "CREATE TABLE IF NOT EXISTS password_resets (" +
                "  user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE," +
                "  code_hash TEXT NOT NULL," +
                "  salt TEXT NOT NULL," +
                "  expires_at INTEGER NOT NULL," +
                "  created_at INTEGER NOT NULL," +
                "  attempts INTEGER NOT NULL DEFAULT 0" +
                ");"
            );

            // Email alert settings (added later, so add the columns to older databases too)
            addColumnIfMissing(stmt, "users", "email", "TEXT");
            addColumnIfMissing(stmt, "users", "monthly_budget", "REAL DEFAULT 0");
            addColumnIfMissing(stmt, "users", "budget_alert_month", "TEXT");

            // Seed default demo user if not present
            if (findUserByUsername("demo") == null) {
                registerUser("demo", "demo123", "Demo Household");
                User demoUser = findUserByUsername("demo");
                if (demoUser != null) {
                    seedDefaultAppliances(demoUser.getId());
                }
            }

            System.out.println("SQLite Database initialized successfully at electricity.db");
        } catch (SQLException e) {
            System.err.println("Database initialization error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void addColumnIfMissing(Statement stmt, String table, String column, String type) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) return;
            }
        }
        stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
    }

    public static void main(String[] args) {
        initialize();
        System.out.println("Users test: " + findUserByUsername("demo").getFullName());
        System.out.println("Appliances test: " + getAppliancesForUser(1).size() + " appliances found.");
    }

    // ---------- User Registration & Auth ----------

    public static synchronized User registerUser(String username, String password, String fullName) throws SQLException {
        if (username == null || username.trim().length() < 3) {
            throw new IllegalArgumentException("Username must be at least 3 characters long.");
        }
        if (password == null || password.length() < 4) {
            throw new IllegalArgumentException("Password must be at least 4 characters long.");
        }

        byte[] saltBytes = new byte[16];
        RANDOM.nextBytes(saltBytes);
        String salt = Base64.getEncoder().encodeToString(saltBytes);
        String hash = hashPassword(password, salt);

        String sql = "INSERT INTO users (username, password_hash, salt, full_name) VALUES (?, ?, ?, ?)";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, username.trim().toLowerCase());
            pstmt.setString(2, hash);
            pstmt.setString(3, salt);
            pstmt.setString(4, fullName != null ? fullName.trim() : username.trim());
            pstmt.executeUpdate();

            try (ResultSet rs = pstmt.getGeneratedKeys()) {
                if (rs.next()) {
                    int id = rs.getInt(1);
                    return new User(id, username.trim(), fullName != null ? fullName.trim() : username.trim());
                }
            }
        }
        return null;
    }

    public static String authenticateUser(String username, String password) throws SQLException {
        if (username == null || password == null) return null;

        String sql = "SELECT id, password_hash, salt FROM users WHERE username = ? COLLATE NOCASE";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, username.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int userId = rs.getInt("id");
                    String storedHash = rs.getString("password_hash");
                    String salt = rs.getString("salt");

                    String testHash = hashPassword(password, salt);
                    if (storedHash.equals(testHash)) {
                        String token = UUID.randomUUID().toString();
                        createSession(userId, token);
                        return token;
                    }
                }
            }
        }
        return null;
    }

    /** Checks a user's password without creating a login session. */
    public static boolean verifyPassword(int userId, String password) {
        if (password == null) return false;
        String sql = "SELECT password_hash, salt FROM users WHERE id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getString("password_hash").equals(hashPassword(password, rs.getString("salt")));
                }
            }
        } catch (SQLException e) {
            System.err.println("Error checking password: " + e.getMessage());
        }
        return false;
    }

    /**
     * Permanently deletes a user and everything stored for them, in one
     * transaction: bill history, tariff, appliances, login sessions, and
     * finally the user row itself. Either all of it is deleted or none of it.
     */
    public static synchronized void deleteUser(int userId) throws SQLException {
        String[] statements = {
            "DELETE FROM password_resets WHERE user_id = ?",
            "DELETE FROM bill_history WHERE user_id = ?",
            "DELETE FROM tariffs WHERE user_id = ?",
            "DELETE FROM appliances WHERE user_id = ?",
            "DELETE FROM sessions WHERE user_id = ?",
            "DELETE FROM users WHERE id = ?"
        };
        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                for (String sql : statements) {
                    try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
                        pstmt.setInt(1, userId);
                        pstmt.executeUpdate();
                    }
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    // ---------- Forgot Password ----------

    public static final long RESET_CODE_MINUTES = 15;
    public static final int RESET_MAX_ATTEMPTS = 5;

    /** Creates a new 6-digit reset code (replacing any older one) and returns it. */
    public static synchronized String createResetCode(int userId) throws SQLException {
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        byte[] saltBytes = new byte[16];
        RANDOM.nextBytes(saltBytes);
        String salt = Base64.getEncoder().encodeToString(saltBytes);
        long now = System.currentTimeMillis();

        String sql = "INSERT INTO password_resets (user_id, code_hash, salt, expires_at, created_at, attempts) " +
                     "VALUES (?, ?, ?, ?, ?, 0) ON CONFLICT(user_id) DO UPDATE SET " +
                     "code_hash = excluded.code_hash, salt = excluded.salt, expires_at = excluded.expires_at, " +
                     "created_at = excluded.created_at, attempts = 0";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, hashPassword(code, salt));
            pstmt.setString(3, salt);
            pstmt.setLong(4, now + RESET_CODE_MINUTES * 60_000);
            pstmt.setLong(5, now);
            pstmt.executeUpdate();
        }
        return code;
    }

    /**
     * Checks a reset code. Counts every wrong try; after too many tries or
     * once expired, the code stops working. Returns null if the code is
     * correct, otherwise a message explaining why it was refused.
     */
    public static synchronized String checkResetCode(int userId, String code) {
        String sql = "SELECT code_hash, salt, expires_at, attempts FROM password_resets WHERE user_id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (!rs.next()) return "That code is not valid. Ask for a new one.";
                if (System.currentTimeMillis() > rs.getLong("expires_at")) {
                    return "That code has expired. Ask for a new one.";
                }
                if (rs.getInt("attempts") >= RESET_MAX_ATTEMPTS) {
                    return "Too many wrong tries. Ask for a new code.";
                }
                if (code != null && rs.getString("code_hash").equals(hashPassword(code.trim(), rs.getString("salt")))) {
                    return null;
                }
            }
            try (PreparedStatement up = conn.prepareStatement(
                    "UPDATE password_resets SET attempts = attempts + 1 WHERE user_id = ?")) {
                up.setInt(1, userId);
                up.executeUpdate();
            }
        } catch (SQLException e) {
            System.err.println("Error checking reset code: " + e.getMessage());
        }
        return "That code is not correct.";
    }

    /** Sets a new password, removes the used reset code and logs out all sessions. */
    public static synchronized void resetPassword(int userId, String newPassword) throws SQLException {
        if (newPassword == null || newPassword.length() < 4) {
            throw new IllegalArgumentException("Password must be at least 4 characters long.");
        }
        byte[] saltBytes = new byte[16];
        RANDOM.nextBytes(saltBytes);
        String salt = Base64.getEncoder().encodeToString(saltBytes);

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement p = conn.prepareStatement(
                        "UPDATE users SET password_hash = ?, salt = ? WHERE id = ?")) {
                    p.setString(1, hashPassword(newPassword, salt));
                    p.setString(2, salt);
                    p.setInt(3, userId);
                    p.executeUpdate();
                }
                for (String sql : new String[] {
                        "DELETE FROM password_resets WHERE user_id = ?",
                        "DELETE FROM sessions WHERE user_id = ?" }) {
                    try (PreparedStatement p = conn.prepareStatement(sql)) {
                        p.setInt(1, userId);
                        p.executeUpdate();
                    }
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    private static void createSession(int userId, String token) throws SQLException {
        String sql = "INSERT INTO sessions (token, user_id) VALUES (?, ?)";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, token);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        }
    }

    public static void deleteSession(String token) {
        if (token == null) return;
        String sql = "DELETE FROM sessions WHERE token = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, token);
            pstmt.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public static User getUserByToken(String token) {
        if (token == null || token.trim().isEmpty()) return null;

        String sql = "SELECT u.id, u.username, u.full_name FROM users u " +
                     "JOIN sessions s ON u.id = s.user_id WHERE s.token = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, token.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new User(rs.getInt("id"), rs.getString("username"), rs.getString("full_name"));
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching user by token: " + e.getMessage());
        }
        return null;
    }

    public static User findUserByUsername(String username) {
        if (username == null) return null;
        String sql = "SELECT id, username, full_name FROM users WHERE username = ? COLLATE NOCASE";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, username.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new User(rs.getInt("id"), rs.getString("username"), rs.getString("full_name"));
                }
            }
        } catch (SQLException ignored) {}
        return null;
    }

    private static String hashPassword(String password, String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt.getBytes(StandardCharsets.UTF_8));
            byte[] hashed = md.digest(password.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hashed);
        } catch (Exception e) {
            throw new RuntimeException("Error hashing password", e);
        }
    }

    // ---------- Appliances CRUD per User ----------

    public static List<DbAppliance> getAppliancesForUser(int userId) {
        List<DbAppliance> list = new ArrayList<>();
        String sql = "SELECT id, name, watts, hours_per_day, quantity FROM appliances WHERE user_id = ? ORDER BY id ASC";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    list.add(new DbAppliance(
                        rs.getInt("id"),
                        rs.getString("name"),
                        rs.getDouble("watts"),
                        rs.getDouble("hours_per_day"),
                        rs.getInt("quantity")
                    ));
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching appliances: " + e.getMessage());
        }
        return list;
    }

    public static synchronized DbAppliance addApplianceForUser(int userId, String name, double watts, double hours, int quantity) throws SQLException {
        String sql = "INSERT INTO appliances (user_id, name, watts, hours_per_day, quantity) VALUES (?, ?, ?, ?, ?)";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, name);
            pstmt.setDouble(3, watts);
            pstmt.setDouble(4, hours);
            pstmt.setInt(5, quantity);
            pstmt.executeUpdate();

            try (ResultSet rs = pstmt.getGeneratedKeys()) {
                if (rs.next()) {
                    return new DbAppliance(rs.getInt(1), name, watts, hours, quantity);
                }
            }
        }
        return null;
    }

    public static synchronized void removeApplianceForUser(int userId, int applianceId) {
        String sql = "DELETE FROM appliances WHERE id = ? AND user_id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, applianceId);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error removing appliance: " + e.getMessage());
        }
    }

    public static synchronized void clearAppliancesForUser(int userId) {
        String sql = "DELETE FROM appliances WHERE user_id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error clearing appliances: " + e.getMessage());
        }
    }

    private static synchronized void seedDefaultAppliances(int userId) {
        try {
            addApplianceForUser(userId, "Air conditioner", 1500, 4, 1);
            addApplianceForUser(userId, "Ceiling fan", 75, 10, 3);
            addApplianceForUser(userId, "Tube light", 40, 6, 4);
            addApplianceForUser(userId, "Refrigerator", 150, 8, 1);
            addApplianceForUser(userId, "Television", 100, 4, 1);
        } catch (SQLException ignored) {}
    }

    // ---------- Tariffs per User ----------

    public static DbTariff getTariffForUser(int userId) {
        String sql = "SELECT limits_csv, rates_csv, fixed_charge FROM tariffs WHERE user_id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new DbTariff(
                        rs.getString("limits_csv"),
                        rs.getString("rates_csv"),
                        rs.getDouble("fixed_charge")
                    );
                }
            }
        } catch (SQLException ignored) {}
        return null;
    }

    public static synchronized void saveTariffForUser(int userId, String limitsCsv, String ratesCsv, double fixedCharge) {
        String sql = "INSERT INTO tariffs (user_id, limits_csv, rates_csv, fixed_charge) VALUES (?, ?, ?, ?) " +
                     "ON CONFLICT(user_id) DO UPDATE SET limits_csv = excluded.limits_csv, " +
                     "rates_csv = excluded.rates_csv, fixed_charge = excluded.fixed_charge, " +
                     "updated_at = CURRENT_TIMESTAMP";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, limitsCsv);
            pstmt.setString(3, ratesCsv);
            pstmt.setDouble(4, fixedCharge);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error saving tariff: " + e.getMessage());
        }
    }

    public static synchronized void resetTariffForUser(int userId) {
        String sql = "DELETE FROM tariffs WHERE user_id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.executeUpdate();
        } catch (SQLException ignored) {}
    }

    // ---------- Email Alert Settings ----------

    public static AlertSettings getAlertSettings(int userId) {
        String sql = "SELECT email, monthly_budget, budget_alert_month FROM users WHERE id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new AlertSettings(
                        rs.getString("email"),
                        rs.getDouble("monthly_budget"),
                        rs.getString("budget_alert_month")
                    );
                }
            }
        } catch (SQLException e) {
            System.err.println("Error reading alert settings: " + e.getMessage());
        }
        return new AlertSettings(null, 0, null);
    }

    /** Saves email + budget. Clears the "already alerted" month so a new limit can alert again. */
    public static synchronized void saveAlertSettings(int userId, String email, double monthlyBudget) {
        String sql = "UPDATE users SET email = ?, monthly_budget = ?, budget_alert_month = NULL WHERE id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, email);
            pstmt.setDouble(2, monthlyBudget);
            pstmt.setInt(3, userId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error saving alert settings: " + e.getMessage());
        }
    }

    /** All users who have set a monthly budget (used by the automatic background check). */
    public static List<User> getUsersWithBudget() {
        List<User> users = new ArrayList<>();
        String sql = "SELECT id, username, full_name FROM users WHERE monthly_budget > 0";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                users.add(new User(rs.getInt("id"), rs.getString("username"), rs.getString("full_name")));
            }
        } catch (SQLException e) {
            System.err.println("Error listing users with a budget: " + e.getMessage());
        }
        return users;
    }

    public static synchronized void setBudgetAlertMonth(int userId, String month) {
        String sql = "UPDATE users SET budget_alert_month = ? WHERE id = ?";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, month);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error saving alert month: " + e.getMessage());
        }
    }

    // ---------- Bill History Log ----------

    public static synchronized void logBill(int userId, String monthYear, double units, double bill) {
        String sql = "INSERT INTO bill_history (user_id, month_year, units, bill) VALUES (?, ?, ?, ?)";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, monthYear);
            pstmt.setDouble(3, units);
            pstmt.setDouble(4, bill);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Error logging bill: " + e.getMessage());
        }
    }

    public static List<BillLog> getBillHistory(int userId) {
        List<BillLog> logs = new ArrayList<>();
        String sql = "SELECT id, month_year, units, bill, created_at FROM bill_history WHERE user_id = ? ORDER BY id DESC LIMIT 12";
        try (Connection conn = getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    logs.add(new BillLog(
                        rs.getInt("id"),
                        rs.getString("month_year"),
                        rs.getDouble("units"),
                        rs.getDouble("bill"),
                        rs.getString("created_at")
                    ));
                }
            }
        } catch (SQLException ignored) {}
        return logs;
    }
}
