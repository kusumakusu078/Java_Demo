package electricity;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WebApp {

    private static final int FIRST_PORT = 8080;
    private static final Path WEB_DIR =
            Paths.get("web").toAbsolutePath().normalize();

    private static WhatIfResult lastWhatIf = null;
    private static String lastWhatIfText = "";

    private interface UserAction {
        String run(DatabaseManager.User user, Map<String, String> params) throws Exception;
    }

    public static void main(String[] args) {

        // Initialize SQLite Database
        DatabaseManager.initialize();

        if (!Files.isDirectory(WEB_DIR)) {
            System.out.println("Cannot find the web folder at: " + WEB_DIR);
            System.out.println(
                "Create a folder named 'web' and put index.html, style.css and app.js in it."
            );
            return;
        }

        HttpServer server = null;
        int port = FIRST_PORT;

        while (server == null && port < FIRST_PORT + 20) {
            try {
                server = HttpServer.create(
                    new InetSocketAddress(
                        InetAddress.getLoopbackAddress(), port
                    ), 0
                );
            } catch (IOException e) {
                port++;
            }
        }

        if (server == null) {
            System.out.println(
                "Could not start the web server: ports "
                + FIRST_PORT + " to " + (FIRST_PORT + 19)
                + " are all in use."
            );
            return;
        }

        server.createContext("/", WebApp::serveFile);

        // Core State & Calculator APIs
        server.createContext(
            "/api/state", ex -> api(ex, (u, p) -> stateJson(u))
        );

        server.createContext(
            "/api/add", ex -> api(ex, WebApp::addAppliance)
        );

        server.createContext(
            "/api/remove", ex -> api(ex, WebApp::removeAppliance)
        );

        server.createContext(
            "/api/clear", ex -> api(ex, (u, p) -> clearAll(u))
        );

        server.createContext(
            "/api/whatif", ex -> api(ex, WebApp::whatIf)
        );

        server.createContext(
            "/api/tariff", ex -> api(ex, WebApp::setTariff)
        );

        server.createContext(
            "/api/tariff/reset", ex -> api(ex, (u, p) -> resetTariff(u))
        );

        server.createContext(
            "/api/report", WebApp::report
        );

        // Seasonal consumption API
        server.createContext(
            "/api/seasonal", ex -> api(ex, WebApp::seasonalConsumption)
        );

        // Time of Day (ToD) consumption API
        server.createContext(
            "/api/tod", ex -> api(ex, WebApp::todConsumption)
        );

        // Carbon Footprint & Green Score API
        server.createContext(
            "/api/carbon", ex -> api(ex, WebApp::carbonFootprint)
        );

        // User Authentication APIs
        server.createContext(
            "/api/auth/register", ex -> api(ex, WebApp::register)
        );

        server.createContext(
            "/api/auth/login", ex -> api(ex, WebApp::login)
        );

        server.createContext(
            "/api/auth/logout", ex -> api(ex, WebApp::logout)
        );

        server.createContext(
            "/api/auth/me", ex -> api(ex, WebApp::me)
        );

        // Monthly Bill History Logging
        server.createContext(
            "/api/history/log", ex -> api(ex, WebApp::logBill)
        );

        // Email alerts: settings (email + monthly budget) and "email me my report"
        server.createContext(
            "/api/alerts/settings", ex -> api(ex, WebApp::saveAlertSettings)
        );

        server.createContext(
            "/api/alerts/send", ex -> api(ex, WebApp::sendAlertNow)
        );

        // Forgot password: email a code, then set a new password with it
        server.createContext(
            "/api/auth/forgot", ex -> api(ex, WebApp::forgotPassword)
        );

        server.createContext(
            "/api/auth/reset", ex -> api(ex, WebApp::resetPassword)
        );

        // Permanently delete the logged-in account and all its data
        server.createContext(
            "/api/auth/delete", ex -> api(ex, WebApp::deleteAccount)
        );

        server.start();
        startBudgetWatcher();

        String url = "http://localhost:" + port + "/";

        System.out.println(
            "Electricity Bill Calculator is running at " + url
        );

        System.out.println("Press Ctrl + C in the terminal to stop.");

        openBrowser(url);
    }

    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(
                        Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
                return;
            }
        } catch (Exception e) {
            // Open manually
        }
        System.out.println("Open this address in your browser: " + url);
    }

    // ---------- Calculator Building per User ----------

    private static BillCalculator getCalcForUser(DatabaseManager.User user) {
        Tariff tariff;
        DatabaseManager.DbTariff dbTariff = DatabaseManager.getTariffForUser(user.getId());
        if (dbTariff != null) {
            try {
                String[] lims = splitList(dbTariff.getLimitsCsv());
                String[] rts = splitList(dbTariff.getRatesCsv());
                double[] limits = new double[rts.length];
                double[] rates = new double[rts.length];

                for (int i = 0; i < lims.length; i++) {
                    limits[i] = Double.parseDouble(lims[i].trim());
                }
                limits[limits.length - 1] = Double.MAX_VALUE;
                for (int i = 0; i < rts.length; i++) {
                    rates[i] = Double.parseDouble(rts[i].trim());
                }
                tariff = new Tariff(limits, rates, dbTariff.getFixedCharge());
            } catch (Exception e) {
                tariff = new Tariff();
            }
        } else {
            tariff = new Tariff();
        }

        BillCalculator calc = new BillCalculator(tariff);
        List<DatabaseManager.DbAppliance> dbApps = DatabaseManager.getAppliancesForUser(user.getId());
        for (DatabaseManager.DbAppliance a : dbApps) {
            calc.addAppliance(a.toAppliance());
        }
        return calc;
    }

    // ---------- Appliance actions ----------

    private static String addAppliance(DatabaseManager.User user, Map<String, String> p) throws Exception {

        String name = p.getOrDefault("name", "").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Enter a name for the appliance");
        }
        if (name.length() > 40) {
            throw new IllegalArgumentException("The name can have at most 40 characters");
        }

        double watts = number(p, "watts", "Power (watts)", 1, 10000);
        double hours = number(p, "hours", "Hours per day", 0.1, 24);
        int quantity = whole(p, "quantity", "Quantity", 1, 100);

        // One entry per appliance: more of the same thing is what Quantity is for
        for (DatabaseManager.DbAppliance existing : DatabaseManager.getAppliancesForUser(user.getId())) {
            if (existing.getName().trim().equalsIgnoreCase(name)) {
                throw new IllegalArgumentException(
                    "\"" + existing.getName() + "\" is already in your list. "
                    + "Remove it and add it again with the right quantity, or use a different name "
                    + "(e.g. \"" + name + " - bedroom\").");
            }
        }

        DatabaseManager.addApplianceForUser(user.getId(), name, watts, hours, quantity);
        lastWhatIf = null;

        return withBudgetCheck(user);
    }

    private static String removeAppliance(DatabaseManager.User user, Map<String, String> p) {

        if (p.containsKey("id")) {
            int appId = whole(p, "id", "Appliance ID", 1, 10000000);
            DatabaseManager.removeApplianceForUser(user.getId(), appId);
        } else {
            int index = whole(p, "index", "Appliance", 0, 100000);
            List<DatabaseManager.DbAppliance> list = DatabaseManager.getAppliancesForUser(user.getId());
            if (index >= 0 && index < list.size()) {
                DatabaseManager.removeApplianceForUser(user.getId(), list.get(index).getId());
            }
        }

        lastWhatIf = null;
        return stateJson(user);
    }

    private static String clearAll(DatabaseManager.User user) {
        DatabaseManager.clearAppliancesForUser(user.getId());
        lastWhatIf = null;
        return stateJson(user);
    }

    // ---------- What-if analysis ----------

    private static String whatIf(DatabaseManager.User user, Map<String, String> p) {
        BillCalculator calc = getCalcForUser(user);
        if (calc.isEmpty()) {
            throw new IllegalArgumentException("Add an appliance first.");
        }

        int index = whole(p, "index", "Appliance", 0, 100000);
        double hours = number(p, "hours", "Hours per day", 0.1, 24);
        int quantity = whole(p, "quantity", "Quantity", 1, 100);

        WhatIfResult r = new SavingsAnalyzer(calc).whatIf(index, hours, quantity);
        Appliance a = calc.getAppliances().get(index);

        lastWhatIf = r;
        lastWhatIfText = a.getName() + " used " + fmt(hours) + " h/day, quantity " + quantity;

        return "{\"name\":" + quote(a.getName())
                + ",\"hours\":" + num(hours)
                + ",\"quantity\":" + quantity
                + ",\"oldUnits\":" + num(r.getOldUnits())
                + ",\"oldBill\":" + num(r.getOldBill())
                + ",\"newUnits\":" + num(r.getNewUnits())
                + ",\"newBill\":" + num(r.getNewBill())
                + ",\"savingMonth\":" + num(r.savingPerMonth())
                + ",\"savingYear\":" + num(r.savingPerYear())
                + "}";
    }

    // ---------- Tariff actions ----------

    private static String setTariff(DatabaseManager.User user, Map<String, String> p) {

        String[] limitParts = splitList(p.get("limits"));
        String[] rateParts = splitList(p.get("rates"));

        if (rateParts.length == 0 || rateParts.length != limitParts.length + 1) {
            throw new IllegalArgumentException("Every slab needs a rate, and the last slab has no limit");
        }
        if (rateParts.length > 8) {
            throw new IllegalArgumentException("Use at most 8 slabs");
        }

        for (int i = 0; i < limitParts.length; i++) {
            parse(limitParts[i], "Limit of slab " + (i + 1), 0.1, 100000);
        }
        for (int i = 0; i < rateParts.length; i++) {
            parse(rateParts[i], "Rate of slab " + (i + 1), 0, 100);
        }

        String fixedText = p.getOrDefault("fixed", "").trim();
        double fixed = fixedText.isEmpty() ? 0 : parse(fixedText, "Fixed charge", 0, 100000);

        DatabaseManager.saveTariffForUser(user.getId(), String.join(",", limitParts), String.join(",", rateParts), fixed);
        lastWhatIf = null;

        return withBudgetCheck(user);
    }

    private static String resetTariff(DatabaseManager.User user) {
        DatabaseManager.resetTariffForUser(user.getId());
        lastWhatIf = null;
        return withBudgetCheck(user);
    }

    // ---------- Email alerts ----------

    /**
     * Where alerts go: the login email (the username). Older accounts whose
     * username is not an email fall back to an email saved earlier, if any.
     */
    private static String alertEmailFor(DatabaseManager.User user, DatabaseManager.AlertSettings s) {
        if (Mailer.isValidAddress(user.getUsername())) return user.getUsername();
        String saved = s.getEmail();
        return (saved != null && Mailer.isValidAddress(saved)) ? saved : null;
    }

    private static String saveAlertSettings(DatabaseManager.User user, Map<String, String> p) {
        String budgetText = p.getOrDefault("budget", "").trim();
        double budget = budgetText.isEmpty() ? 0 : parse(budgetText, "Monthly budget", 0, 10000000);

        DatabaseManager.AlertSettings current = DatabaseManager.getAlertSettings(user.getId());
        DatabaseManager.saveAlertSettings(user.getId(), current.getEmail(), budget);
        return withBudgetCheck(user);
    }

    /** The "Send alert now" button: emails the short alert message straight away. */
    private static synchronized String sendAlertNow(DatabaseManager.User user, Map<String, String> p) throws Exception {
        DatabaseManager.AlertSettings s = DatabaseManager.getAlertSettings(user.getId());
        String email = alertEmailFor(user, s);
        if (email == null) {
            throw new IllegalArgumentException(
                "This account has no email address. Create an account with your email to get alerts.");
        }
        if (s.getMonthlyBudget() <= 0) {
            throw new IllegalArgumentException("Set your monthly limit first, then save.");
        }

        BillCalculator calc = getCalcForUser(user);
        if (calc.isEmpty()) {
            throw new IllegalArgumentException("Add at least one appliance first.");
        }

        Mailer mailer = Mailer.load();
        if (!mailer.isConfigured()) {
            throw new IllegalArgumentException(
                "Email sending is not set up on this server yet (see mail.properties.example).");
        }

        String[] mail = alertEmail(user, calc, s.getMonthlyBudget());
        try {
            mailer.send(email, mail[0], mail[1]);
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not send the email: " + e.getMessage());
        }

        // If they're over the limit, this counts as this month's alert (no automatic repeat)
        boolean over = calc.totalBill() > s.getMonthlyBudget();
        if (over) {
            DatabaseManager.setBudgetAlertMonth(user.getId(), java.time.YearMonth.now().toString());
        }

        return "{\"sentTo\":" + quote(email) + ",\"over\":" + over + "}";
    }

    // ---------- Forgot password ----------

    // Same reply whether or not the email has an account, so the form can't
    // be used to find out who is registered.
    private static final String FORGOT_REPLY =
        "If an account exists for this email, a 6-digit code has been sent to it. Check your inbox and spam folder.";

    // At most one code per email address per minute. Tracked per *email typed*
    // (not per account), so the wait is the same whether or not the account exists.
    private static final int RESEND_WAIT_SECONDS = 60;
    private static final Map<String, Long> lastResetRequest = new HashMap<>();

    private static synchronized String forgotPassword(DatabaseManager.User current, Map<String, String> p) throws Exception {
        String email = p.getOrDefault("email", "").trim().toLowerCase();
        if (!Mailer.isValidAddress(email)) {
            throw new IllegalArgumentException("Enter the email address you log in with.");
        }

        Mailer mailer = Mailer.load();
        if (!mailer.isConfigured()) {
            throw new IllegalArgumentException(
                "Password reset by email isn't available because email sending isn't set up on this server.");
        }

        long now = System.currentTimeMillis();
        Long last = lastResetRequest.get(email);
        if (last != null && now - last < RESEND_WAIT_SECONDS * 1000L) {
            long wait = RESEND_WAIT_SECONDS - (now - last) / 1000;
            return "{\"sent\":false,\"retryAfter\":" + wait
                + ",\"message\":" + quote("A code was sent less than a minute ago. "
                    + "Check your inbox and spam folder, or ask for a new code in " + wait + " seconds.") + "}";
        }
        lastResetRequest.put(email, now);

        DatabaseManager.User user = DatabaseManager.findUserByUsername(email);
        if (user != null) {
            String code = DatabaseManager.createResetCode(user.getId());
            String body = "Hi " + user.getFullName() + ",\n\n"
                + "Someone asked to reset the password for your WattWise account.\n\n"
                + "Your reset code is:  " + code + "\n\n"
                + "It works for " + DatabaseManager.RESET_CODE_MINUTES + " minutes. "
                + "Enter it on the WattWise login page with your new password.\n\n"
                + "If you didn't ask for this, ignore this email. Your password stays the same.\n";
            try {
                mailer.send(email, "Your WattWise password reset code: " + code, body);
            } catch (IOException e) {
                System.err.println("Reset email failed for " + email + ": " + e.getMessage());
                lastResetRequest.remove(email); // let them try again straight away
                throw new IllegalArgumentException("Could not send the email right now. Please try again.");
            }
        }

        return "{\"sent\":true,\"retryAfter\":" + RESEND_WAIT_SECONDS
            + ",\"message\":" + quote(FORGOT_REPLY) + "}";
    }

    private static synchronized String resetPassword(DatabaseManager.User current, Map<String, String> p) throws Exception {
        String email = p.getOrDefault("email", "").trim().toLowerCase();
        String code = p.getOrDefault("code", "").trim();
        String password = p.getOrDefault("password", "");

        if (code.isEmpty()) throw new IllegalArgumentException("Enter the 6-digit code from the email.");
        if (password.length() < 4) throw new IllegalArgumentException("Password must be at least 4 characters long.");

        DatabaseManager.User user = DatabaseManager.findUserByUsername(email);
        if (user == null) throw new IllegalArgumentException("That code is not valid. Ask for a new one.");

        String problem = DatabaseManager.checkResetCode(user.getId(), code);
        if (problem != null) throw new IllegalArgumentException(problem);

        DatabaseManager.resetPassword(user.getId(), password);
        System.out.println("Password reset for " + user.getUsername());
        return "{\"reset\":true}";
    }

    // ---------- Delete account ----------

    private static String deleteAccount(DatabaseManager.User user, Map<String, String> p) throws Exception {
        if ("demo".equalsIgnoreCase(user.getUsername())) {
            throw new IllegalArgumentException("The demo account can't be deleted.");
        }
        String password = p.getOrDefault("password", "");
        if (password.isEmpty()) {
            throw new IllegalArgumentException("Enter your password to confirm.");
        }
        if (!DatabaseManager.verifyPassword(user.getId(), password)) {
            throw new IllegalArgumentException("Wrong password. The account was not deleted.");
        }

        DatabaseManager.deleteUser(user.getId());
        lastWhatIf = null;
        System.out.println("Account deleted: " + user.getUsername());
        return "{\"deleted\":true}";
    }

    /** Returns the state JSON, plus a "notice" if a budget alert was just sent (or failed). */
    private static String withBudgetCheck(DatabaseManager.User user) {
        String[] notice = checkBudget(user);   // first, so the state below reflects a just-sent alert
        String json = stateJson(user);
        if (notice == null) return json;
        return json.substring(0, json.length() - 1)
                + ",\"notice\":" + quote(notice[0])
                + ",\"noticeError\":" + notice[1] + "}";
    }

    // How often the background check looks at every user's budget
    private static final long WATCH_EVERY_HOURS = 6;

    /**
     * Automatic budget alerts: runs one minute after start-up and then every
     * few hours, checking every user who has a budget. This catches users who
     * are still over budget when a new month begins, even if they don't open
     * the app. It never sends twice in a month (see checkBudget).
     */
    private static void startBudgetWatcher() {
        java.util.concurrent.ScheduledExecutorService timer =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "budget-watcher");
                t.setDaemon(true); // don't keep the app alive on Ctrl+C
                return t;
            });

        timer.scheduleAtFixedRate(() -> {
            try {
                if (!Mailer.load().isConfigured()) return;
                for (DatabaseManager.User u : DatabaseManager.getUsersWithBudget()) {
                    String[] result = checkBudget(u);
                    if (result != null) {
                        System.out.println("[budget-watcher] " + u.getUsername() + ": " + result[0]);
                    }
                }
            } catch (Exception e) {
                System.err.println("[budget-watcher] " + e.getMessage());
            }
        }, 1, WATCH_EVERY_HOURS * 60, java.util.concurrent.TimeUnit.MINUTES);

        System.out.println("Automatic budget alerts: checking every " + WATCH_EVERY_HOURS + " hours.");
    }

    /**
     * Sends one budget alert per user per calendar month, the first time the
     * estimated bill goes over the user's monthly budget.
     * Returns {message, isError} for the page, or null if nothing happened.
     * Synchronized so the background check and a web request can't both send.
     */
    private static synchronized String[] checkBudget(DatabaseManager.User user) {
        DatabaseManager.AlertSettings s = DatabaseManager.getAlertSettings(user.getId());
        String email = alertEmailFor(user, s);
        double budget = s.getMonthlyBudget();
        if (budget <= 0 || email == null) return null;

        BillCalculator calc = getCalcForUser(user);
        double bill = calc.totalBill();
        if (bill <= budget) return null;

        String month = java.time.YearMonth.now().toString();
        if (month.equals(s.getBudgetAlertMonth())) return null;

        Mailer mailer = Mailer.load();
        if (!mailer.isConfigured()) return null; // the Alerts page shows the setup warning

        // Mark first so a second request can't send a duplicate; undo if sending fails
        DatabaseManager.setBudgetAlertMonth(user.getId(), month);
        try {
            String[] mail = alertEmail(user, calc, budget);
            mailer.send(email, mail[0], mail[1]);
            return new String[] { "Over budget! Alert emailed to " + email, "false" };
        } catch (IOException e) {
            DatabaseManager.setBudgetAlertMonth(user.getId(), s.getBudgetAlertMonth());
            return new String[] { "You are over budget, but the alert email failed: " + e.getMessage(), "true" };
        }
    }

    /**
     * The alert email used by both the automatic check and the "Send alert now"
     * button: a short "your bill has crossed your limit" message plus a brief
     * summary. Returns {subject, body}.
     */
    private static String[] alertEmail(DatabaseManager.User user, BillCalculator calc, double limit) {
        double bill = calc.totalBill();
        boolean over = bill > limit;

        String subject = over
            ? "⚠ Alert: your electricity bill has crossed your limit of " + money(limit)
            : "Your electricity bill is within your limit of " + money(limit);

        StringBuilder b = new StringBuilder();
        b.append("Hi ").append(user.getFullName()).append(",\n\n");
        if (over) {
            b.append("ALERT: Your electricity bill has crossed the limit you set.\n\n");
            b.append(String.format("Your limit:       %s%n", money(limit)));
            b.append(String.format("Estimated bill:   %s%n", money(bill)));
            b.append(String.format("Over the limit:   %s (%.0f%% more)%n", money(bill - limit), (bill - limit) / limit * 100));
        } else {
            b.append("Good news: your electricity bill is still within the limit you set.\n\n");
            b.append(String.format("Your limit:       %s%n", money(limit)));
            b.append(String.format("Estimated bill:   %s%n", money(bill)));
            b.append(String.format("Left to spend:    %s%n", money(limit - bill)));
        }

        // Short summary
        b.append("\nSUMMARY\n");
        b.append(String.format("- Units used this month: %.1f kWh%n", calc.totalUnits()));
        b.append(String.format("- Appliances: %d%n", calc.getAppliances().size()));

        List<Appliance> apps = new ArrayList<>(calc.getAppliances());
        apps.sort((x, y) -> Double.compare(y.monthlyKwh(), x.monthlyKwh()));
        if (!apps.isEmpty() && calc.totalUnits() > 0) {
            Appliance top = apps.get(0);
            b.append(String.format("- Biggest user: %s (%.0f%% of your units)%n",
                    top.getName(), top.monthlyKwh() / calc.totalUnits() * 100));
        }

        List<Suggestion> tips = new SavingsAnalyzer(calc).suggestions();
        if (!tips.isEmpty()) {
            Suggestion best = tips.get(0);
            b.append(String.format("- Tip: %s (saves about %s a month)%n", best.getText(), money(best.getRupeesSaved())));
        }

        b.append("\nOpen WattWise to see the full details or change your limit.\n");
        return new String[] { subject, b.toString() };
    }

    private static String money(double amount) {
        return String.format("₹%,.2f", amount);
    }

    // ---------- Seasonal consumption ----------

    private static String seasonalConsumption(DatabaseManager.User user, Map<String, String> p) {
        BillCalculator calc = getCalcForUser(user);
        if (calc.isEmpty()) {
            throw new IllegalArgumentException("Add at least one appliance before calculating seasonal consumption.");
        }

        String seasonName = p.getOrDefault("season", "").trim();
        SeasonalConsumptionEstimator estimator = new SeasonalConsumptionEstimator(calc);
        SeasonalConsumptionEstimator.Season season = estimator.selectSeason(seasonName);

        StringBuilder sb = new StringBuilder();
        double dailyTotal = 0;
        double monthlyTotal = 0;

        sb.append("{\"season\":").append(quote(season.toString()));
        sb.append(",\"appliances\":[");

        List<Appliance> appliances = calc.getAppliances();
        for (int i = 0; i < appliances.size(); i++) {
            Appliance appliance = appliances.get(i);
            double hours = estimator.getSeasonalHours(appliance, season);
            double dailyUnits = estimator.calculateApplianceDailyUnits(appliance, season);
            double monthlyUnits = estimator.calculateApplianceSeasonalUnits(appliance, season);

            dailyTotal += dailyUnits;
            monthlyTotal += monthlyUnits;

            if (i > 0) sb.append(",");
            sb.append("{\"name\":").append(quote(appliance.getName()))
              .append(",\"hours\":").append(num(hours))
              .append(",\"dailyUnits\":").append(num(dailyUnits))
              .append(",\"monthlyUnits\":").append(num(monthlyUnits))
              .append("}");
        }

        double monthlyBill = estimator.calculateSeasonalBill(season);
        sb.append("]");
        sb.append(",\"dailyUnits\":").append(num(dailyTotal));
        sb.append(",\"monthlyUnits\":").append(num(monthlyTotal));
        sb.append(",\"monthlyBill\":").append(num(monthlyBill));

        sb.append(",\"comparison\":[");
        List<SeasonalConsumptionEstimator.SeasonalResult> results = estimator.compareSeasonalBills();
        for (int i = 0; i < results.size(); i++) {
            SeasonalConsumptionEstimator.SeasonalResult result = results.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"season\":").append(quote(result.getSeason().toString()))
              .append(",\"dailyUnits\":").append(num(result.getDailyUnits()))
              .append(",\"monthlyUnits\":").append(num(result.getMonthlyUnits()))
              .append(",\"monthlyBill\":").append(num(result.getMonthlyBill()))
              .append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    // ---------- Time of Day (ToD) consumption ----------

    private static String todConsumption(DatabaseManager.User user, Map<String, String> p) {
        BillCalculator calc = getCalcForUser(user);
        if (calc.isEmpty()) {
            throw new IllegalArgumentException("Add at least one appliance before analyzing Time-of-Day consumption.");
        }

        double peakPct = 20.0;
        double offPeakPct = 15.0;

        if (p.containsKey("peakSurcharge") && !p.get("peakSurcharge").trim().isEmpty()) {
            try {
                peakPct = Double.parseDouble(p.get("peakSurcharge").trim());
            } catch (NumberFormatException ignored) {}
        }
        if (p.containsKey("offPeakRebate") && !p.get("offPeakRebate").trim().isEmpty()) {
            try {
                offPeakPct = Double.parseDouble(p.get("offPeakRebate").trim());
            } catch (NumberFormatException ignored) {}
        }

        TodEstimator estimator = new TodEstimator(calc);
        estimator.setRates(peakPct, offPeakPct);

        List<TodEstimator.SlotHours> customSlots = null;
        String slotsParam = p.get("slots");
        if (slotsParam != null && !slotsParam.trim().isEmpty()) {
            customSlots = new ArrayList<>();
            String[] items = slotsParam.split(";");
            for (String item : items) {
                String[] parts = item.split(",");
                if (parts.length == 3) {
                    try {
                        customSlots.add(new TodEstimator.SlotHours(
                            Double.parseDouble(parts[0].trim()),
                            Double.parseDouble(parts[1].trim()),
                            Double.parseDouble(parts[2].trim())
                        ));
                    } catch (NumberFormatException ignored) {
                        customSlots.add(null);
                    }
                } else {
                    customSlots.add(null);
                }
            }
        }

        TodEstimator.TodSummary summary = estimator.analyze(customSlots);

        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"totalUnits\":").append(num(summary.getTotalUnits()));
        sb.append(",\"peakUnits\":").append(num(summary.getPeakUnits()));
        sb.append(",\"normalUnits\":").append(num(summary.getNormalUnits()));
        sb.append(",\"offPeakUnits\":").append(num(summary.getOffPeakUnits()));
        sb.append(",\"peakShare\":").append(num(summary.getPeakShare()));
        sb.append(",\"normalShare\":").append(num(summary.getNormalShare()));
        sb.append(",\"offPeakShare\":").append(num(summary.getOffPeakShare()));
        sb.append(",\"standardBill\":").append(num(summary.getStandardBill()));
        sb.append(",\"todBill\":").append(num(summary.getTodBill()));
        sb.append(",\"peakSurchargeAmount\":").append(num(summary.getPeakSurchargeAmount()));
        sb.append(",\"offPeakDiscountAmount\":").append(num(summary.getOffPeakDiscountAmount()));
        sb.append(",\"netDifference\":").append(num(summary.getNetDifference()));
        sb.append(",\"peakSurchargePct\":").append(num(summary.getPeakSurchargePct()));
        sb.append(",\"offPeakRebatePct\":").append(num(summary.getOffPeakRebatePct()));
        sb.append(",\"averageRatePerUnit\":").append(num(summary.getAverageRatePerUnit()));
        sb.append(",\"potentialShiftSavings\":").append(num(summary.getPotentialShiftSavings()));

        sb.append(",\"appliances\":[");
        List<TodEstimator.ApplianceTodResult> apps = summary.getApplianceResults();
        for (int i = 0; i < apps.size(); i++) {
            TodEstimator.ApplianceTodResult ar = apps.get(i);
            if (i > 0) sb.append(",");
            sb.append("{");
            sb.append("\"name\":").append(quote(ar.getAppliance().getName()));
            sb.append(",\"watts\":").append(num(ar.getAppliance().getWatts()));
            sb.append(",\"quantity\":").append(ar.getAppliance().getQuantity());
            sb.append(",\"totalHours\":").append(num(ar.getAppliance().getHoursPerDay()));
            sb.append(",\"peakHours\":").append(num(ar.getSlotHours().getPeakHours()));
            sb.append(",\"normalHours\":").append(num(ar.getSlotHours().getNormalHours()));
            sb.append(",\"offPeakHours\":").append(num(ar.getSlotHours().getOffPeakHours()));
            sb.append(",\"peakUnits\":").append(num(ar.getPeakUnits()));
            sb.append(",\"normalUnits\":").append(num(ar.getNormalUnits()));
            sb.append(",\"offPeakUnits\":").append(num(ar.getOffPeakUnits()));
            sb.append(",\"totalUnits\":").append(num(ar.getTotalUnits()));
            sb.append("}");
        }
        sb.append("]");

        sb.append(",\"shiftOpportunities\":[");
        List<TodEstimator.ShiftOpportunity> shifts = summary.getShiftOpportunities();
        for (int i = 0; i < shifts.size(); i++) {
            TodEstimator.ShiftOpportunity so = shifts.get(i);
            if (i > 0) sb.append(",");
            sb.append("{");
            sb.append("\"name\":").append(quote(so.getApplianceName()));
            sb.append(",\"shiftableHours\":").append(num(so.getShiftablePeakHours()));
            sb.append(",\"unitsShifted\":").append(num(so.getMonthlyUnitsShifted()));
            sb.append(",\"monthlySavings\":").append(num(so.getMonthlyRupeesSaved()));
            sb.append(",\"yearlySavings\":").append(num(so.getYearlyRupeesSaved()));
            sb.append(",\"recommendation\":").append(quote(so.getRecommendation()));
            sb.append("}");
        }
        sb.append("]");
        sb.append("}");
        return sb.toString();
    }

    // ---------- User Auth Handlers ----------

    private static String register(DatabaseManager.User currentUser, Map<String, String> p) throws Exception {
        // The email address is the username, and alerts are sent to it
        String username = p.getOrDefault("username", "").trim().toLowerCase();
        String password = p.getOrDefault("password", "").trim();
        String fullName = p.getOrDefault("fullName", "").trim();

        if (username.isEmpty()) throw new IllegalArgumentException("Email address is required.");
        if (!Mailer.isValidAddress(username)) {
            throw new IllegalArgumentException("Enter a valid email address, e.g. name@gmail.com");
        }
        if (password.isEmpty()) throw new IllegalArgumentException("Password is required.");
        if (DatabaseManager.findUserByUsername(username) != null) {
            throw new IllegalArgumentException("An account with this email already exists. Log in instead.");
        }

        DatabaseManager.User user = DatabaseManager.registerUser(username, password, fullName);
        if (user == null) {
            throw new IllegalArgumentException("Failed to create the account. Please try again.");
        }

        String token = DatabaseManager.authenticateUser(username, password);
        return "{\"token\":" + quote(token) + ",\"user\":{\"id\":" + user.getId()
                + ",\"username\":" + quote(user.getUsername())
                + ",\"fullName\":" + quote(user.getFullName()) + "}}";
    }

    private static String login(DatabaseManager.User currentUser, Map<String, String> p) throws Exception {
        String username = p.getOrDefault("username", "").trim();
        String password = p.getOrDefault("password", "").trim();

        if (username.isEmpty() || password.isEmpty()) {
            throw new IllegalArgumentException("Enter your email and password.");
        }

        String token = DatabaseManager.authenticateUser(username, password);
        if (token == null) {
            throw new IllegalArgumentException("Wrong email or password.");
        }

        DatabaseManager.User user = DatabaseManager.getUserByToken(token);
        return "{\"token\":" + quote(token) + ",\"user\":{\"id\":" + user.getId()
                + ",\"username\":" + quote(user.getUsername())
                + ",\"fullName\":" + quote(user.getFullName()) + "}}";
    }

    private static String logout(DatabaseManager.User currentUser, Map<String, String> p) {
        String token = p.get("token");
        if (token != null) {
            DatabaseManager.deleteSession(token);
        }
        return "{\"success\":true}";
    }

    private static String me(DatabaseManager.User user, Map<String, String> p) {
        return "{\"user\":{\"id\":" + user.getId()
                + ",\"username\":" + quote(user.getUsername())
                + ",\"fullName\":" + quote(user.getFullName()) + "}}";
    }

    // ---------- Bill History Log ----------

    private static String logBill(DatabaseManager.User user, Map<String, String> p) {
        String month = p.getOrDefault("monthYear", "").trim();
        if (month.isEmpty()) {
            month = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy"));
        }
        BillCalculator calc = getCalcForUser(user);
        DatabaseManager.logBill(user.getId(), month, calc.totalUnits(), calc.totalBill());
        return stateJson(user);
    }

    private static String carbonFootprint(DatabaseManager.User user, Map<String, String> p) {
        return stateJson(user);
    }

    // ---------- Report download ----------

    private static void report(HttpExchange ex) throws IOException {
        DatabaseManager.User user = resolveUser(ex, null);
        BillCalculator calc = getCalcForUser(user);

        if (calc.isEmpty()) {
            send(
                ex,
                400,
                "text/plain; charset=utf-8",
                "Add at least one appliance first."
                    .getBytes(StandardCharsets.UTF_8)
            );
            return;
        }

        ReportWriter writer = new ReportWriter(calc, new SavingsAnalyzer(calc));
        if (lastWhatIf != null) {
            writer.setWhatIf(lastWhatIfText, lastWhatIf);
        }

        ex.getResponseHeaders().set(
            "Content-Disposition",
            "attachment; filename=\"electricity-report-" + user.getUsername() + ".txt\""
        );

        send(
            ex,
            200,
            "text/plain; charset=utf-8",
            writer.buildReport().getBytes(StandardCharsets.UTF_8)
        );
    }

    // ---------- State JSON ----------

    private static String stateJson(DatabaseManager.User user) {
        BillCalculator calc = getCalcForUser(user);
        SavingsAnalyzer analyzer = new SavingsAnalyzer(calc);
        List<DatabaseManager.DbAppliance> dbApps = DatabaseManager.getAppliancesForUser(user.getId());

        StringBuilder sb = new StringBuilder("{");

        // User info
        sb.append("\"user\":{\"id\":").append(user.getId())
          .append(",\"username\":").append(quote(user.getUsername()))
          .append(",\"fullName\":").append(quote(user.getFullName()))
          .append("},\"db\":true");

        sb.append(",\"appliances\":[");
        for (int i = 0; i < dbApps.size(); i++) {
            DatabaseManager.DbAppliance da = dbApps.get(i);
            Appliance a = da.toAppliance();
            if (i > 0) sb.append(",");
            sb.append("{\"id\":").append(da.getId())
              .append(",\"index\":").append(i)
              .append(",\"name\":").append(quote(da.getName()))
              .append(",\"watts\":").append(num(da.getWatts()))
              .append(",\"hours\":").append(num(da.getHoursPerDay()))
              .append(",\"quantity\":").append(da.getQuantity())
              .append(",\"units\":").append(num(a.monthlyKwh()))
              .append(",\"share\":").append(num(analyzer.shareOf(a)))
              .append("}");
        }
        sb.append("],\"totalUnits\":").append(num(calc.totalUnits()));
        sb.append(",\"totalBill\":").append(num(calc.totalBill()));

        Tariff t = calc.getTariff();
        double[] limits = t.getSlabLimits();
        double[] rates = t.getRates();

        sb.append(",\"tariff\":{\"slabs\":[");
        double previous = 0;
        for (int i = 0; i < limits.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("{\"from\":").append(num(previous))
              .append(",\"to\":").append(limits[i] == Double.MAX_VALUE ? "null" : num(limits[i]))
              .append(",\"rate\":").append(num(rates[i]))
              .append("}");
            previous = limits[i];
        }
        sb.append("],\"fixedCharge\":").append(num(t.getFixedCharge())).append("}");

        sb.append(",\"suggestions\":[");
        List<Suggestion> tips = analyzer.suggestions();
        for (int i = 0; i < tips.size(); i++) {
            Suggestion s = tips.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"text\":").append(quote(s.getText()))
              .append(",\"units\":").append(num(s.getUnitsSaved()))
              .append(",\"perMonth\":").append(num(s.getRupeesSaved()))
              .append(",\"perYear\":").append(num(s.getRupeesSavedPerYear()))
              .append("}");
        }
        sb.append("]");

        // Recent Bill History Logs from Database
        List<DatabaseManager.BillLog> logs = DatabaseManager.getBillHistory(user.getId());
        sb.append(",\"history\":[");
        for (int i = 0; i < logs.size(); i++) {
            DatabaseManager.BillLog bl = logs.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"id\":").append(bl.getId())
              .append(",\"month\":").append(quote(bl.getMonthYear()))
              .append(",\"units\":").append(num(bl.getUnits()))
              .append(",\"bill\":").append(num(bl.getBill()))
              .append(",\"date\":").append(quote(bl.getCreatedAt()))
              .append("}");
        }
        sb.append("]");

        // Carbon Footprint & Green Score
        CarbonFootprintEstimator carbonEst = new CarbonFootprintEstimator(calc);
        CarbonFootprintEstimator.CarbonSummary cs = carbonEst.calculate();
        sb.append(",\"carbon\":{");
        sb.append("\"monthlyKwh\":").append(num(cs.getMonthlyKwh()));
        sb.append(",\"monthlyCo2Kg\":").append(num(cs.getMonthlyCo2Kg()));
        sb.append(",\"annualCo2Kg\":").append(num(cs.getAnnualCo2Kg()));
        sb.append(",\"annualCo2Tonnes\":").append(num(cs.getAnnualCo2Tonnes()));
        sb.append(",\"treesNeededAnnual\":").append(cs.getTreesNeededAnnual());
        sb.append(",\"carKmEquivalent\":").append(num(cs.getCarKmEquivalent()));
        sb.append(",\"phoneChargesEquivalent\":").append(cs.getPhoneChargesEquivalent());
        sb.append(",\"greenScore\":").append(cs.getGreenScore());
        sb.append(",\"grade\":").append(quote(cs.getGrade()));
        sb.append(",\"ratingTitle\":").append(quote(cs.getRatingTitle()));
        sb.append(",\"ratingDescription\":").append(quote(cs.getRatingDescription()));
        sb.append(",\"potentialCo2SavedKgMonth\":").append(num(cs.getPotentialCo2SavedKgMonth()));
        sb.append(",\"potentialCo2SavedKgYear\":").append(num(cs.getPotentialCo2SavedKgYear()));
        sb.append(",\"potentialTreesSaved\":").append(cs.getPotentialTreesSaved());
        sb.append(",\"applianceShares\":[");
        List<CarbonFootprintEstimator.ApplianceCarbonShare> cShares = cs.getApplianceShares();
        for (int i = 0; i < cShares.size(); i++) {
            CarbonFootprintEstimator.ApplianceCarbonShare acs = cShares.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"name\":").append(quote(acs.getName()))
              .append(",\"monthlyKwh\":").append(num(acs.getMonthlyKwh()))
              .append(",\"monthlyCo2Kg\":").append(num(acs.getMonthlyCo2Kg()))
              .append(",\"carbonSharePct\":").append(num(acs.getCarbonSharePct()))
              .append("}");
        }
        sb.append("]");
        sb.append("}");

        // Email alert settings
        DatabaseManager.AlertSettings alerts = DatabaseManager.getAlertSettings(user.getId());
        sb.append(",\"alerts\":{");
        String alertEmail = alertEmailFor(user, alerts);
        sb.append("\"email\":").append(alertEmail == null ? "null" : quote(alertEmail));
        sb.append(",\"budget\":").append(num(alerts.getMonthlyBudget()));
        sb.append(",\"alertSentThisMonth\":")
          .append(java.time.YearMonth.now().toString().equals(alerts.getBudgetAlertMonth()));
        sb.append(",\"mailConfigured\":").append(Mailer.load().isConfigured());
        sb.append("}");

        sb.append("}");
        return sb.toString();
    }

    // ---------- HTTP handling & Session Resolution ----------

    private static DatabaseManager.User resolveUser(HttpExchange ex, Map<String, String> params) {
        String token = null;
        if (params != null && params.containsKey("token") && !params.get("token").trim().isEmpty()) {
            token = params.get("token").trim();
        }
        if (token == null) {
            Headers headers = ex.getRequestHeaders();
            String auth = headers.getFirst("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                token = auth.substring(7).trim();
            } else if (headers.getFirst("X-Token") != null) {
                token = headers.getFirst("X-Token").trim();
            } else {
                String cookie = headers.getFirst("Cookie");
                if (cookie != null) {
                    for (String c : cookie.split(";")) {
                        String[] pair = c.trim().split("=");
                        if (pair.length == 2 && pair[0].equals("token")) {
                            token = pair[1].trim();
                            break;
                        }
                    }
                }
            }
        }

        if (token != null) {
            DatabaseManager.User u = DatabaseManager.getUserByToken(token);
            if (u != null) return u;
        }

        DatabaseManager.User demo = DatabaseManager.findUserByUsername("demo");
        if (demo != null) return demo;
        return new DatabaseManager.User(1, "demo", "Demo Household");
    }

    private static void api(HttpExchange ex, UserAction action) throws IOException {
        int status = 200;
        String body;

        try {
            String form = new String(
                ex.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8
            );
            Map<String, String> params = parseForm(form);
            DatabaseManager.User user = resolveUser(ex, params);

            body = action.run(user, params);

        } catch (IllegalArgumentException e) {
            status = 400;
            body = "{\"error\":" + quote(e.getMessage()) + "}";
        } catch (Exception e) {
            status = 500;
            body = "{\"error\":" + quote(e.getMessage() != null ? e.getMessage() : "Internal server error") + "}";
            e.printStackTrace();
        }

        send(
            ex,
            status,
            "application/json; charset=utf-8",
            body.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void serveFile(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) {
            path = "/index.html";
        }

        Path file;
        try {
            file = WEB_DIR.resolve(path.substring(1)).normalize();
        } catch (InvalidPathException e) {
            file = null;
        }

        if (file == null || !file.startsWith(WEB_DIR) || !Files.isRegularFile(file)) {
            send(
                ex,
                404,
                "text/plain; charset=utf-8",
                "Not found".getBytes(StandardCharsets.UTF_8)
            );
            return;
        }

        send(
            ex,
            200,
            contentType(file.getFileName().toString()),
            Files.readAllBytes(file)
        );
    }

    private static void send(HttpExchange ex, int status, String type, byte[] bytes) throws IOException {
        Headers headers = ex.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("Cache-Control", "no-store");

        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String contentType(String name) {
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    // ---------- Helper methods ----------

    private static Map<String, String> parseForm(String body) {
        Map<String, String> map = new HashMap<>();
        if (body.isEmpty()) return map;

        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            map.put(
                URLDecoder.decode(key, StandardCharsets.UTF_8),
                URLDecoder.decode(value, StandardCharsets.UTF_8)
            );
        }
        return map;
    }

    private static String[] splitList(String text) {
        if (text == null || text.trim().isEmpty()) return new String[0];
        return text.split(",", -1);
    }

    private static double parse(String text, String label, double min, double max) {
        double value;
        try {
            value = Double.parseDouble(text == null ? "" : text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a number");
        }
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(label + " must be between " + fmt(min) + " and " + fmt(max));
        }
        return value;
    }

    private static double number(Map<String, String> p, String key, String label, double min, double max) {
        return parse(p.get(key), label, min, max);
    }

    private static int whole(Map<String, String> p, String key, String label, int min, int max) {
        double value = number(p, key, label, min, max);
        if (value != Math.rint(value)) {
            throw new IllegalArgumentException(label + " must be a whole number");
        }
        return (int) value;
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static String num(double d) {
        return Double.isFinite(d) ? Double.toString(d) : "0";
    }

    private static String quote(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
