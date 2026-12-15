package electricity;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Properties;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocketFactory;

/**
 * Sends plain-text emails over SMTP using only the Java standard library.
 *
 * Settings are read from environment variables (SMTP_USER, SMTP_PASSWORD, ...)
 * or, if those are not set, from a "mail.properties" file in the folder the
 * app is started from. See mail.properties.example for the format.
 *
 * Default server: Gmail (smtp.gmail.com, port 465, SSL). Gmail needs an
 * "App password", not the normal account password.
 */
public class Mailer {

    private static final Path CONFIG_FILE = Paths.get("mail.properties");
    private static final int TIMEOUT_MS = 15000;

    // A simple, strict address check. It also rules out line breaks,
    // so nobody can inject extra mail headers through the address.
    private static final Pattern EMAIL =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final String host;
    private final int port;
    private final boolean ssl;
    private final String user;
    private final String password;
    private final String fromName;

    private Mailer(String host, int port, boolean ssl, String user, String password, String fromName) {
        this.host = host;
        this.port = port;
        this.ssl = ssl;
        this.user = user;
        this.password = password;
        this.fromName = fromName;
    }

    /** Loads the settings each time, so editing mail.properties needs no restart. */
    public static Mailer load() {
        Properties file = new Properties();
        if (Files.isRegularFile(CONFIG_FILE)) {
            try (InputStream in = Files.newInputStream(CONFIG_FILE)) {
                file.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            } catch (IOException e) {
                System.err.println("Could not read mail.properties: " + e.getMessage());
            }
        }

        String host = setting("SMTP_HOST", file, "smtp.host", "smtp.gmail.com");
        int port = Integer.parseInt(setting("SMTP_PORT", file, "smtp.port", "465"));
        boolean ssl = Boolean.parseBoolean(setting("SMTP_SSL", file, "smtp.ssl", "true"));
        String user = setting("SMTP_USER", file, "smtp.user", "");
        // Gmail shows app passwords in groups of four ("abcd efgh ..."); spaces are not part of it
        String password = setting("SMTP_PASSWORD", file, "smtp.password", "").replace(" ", "");
        String fromName = setting("SMTP_FROM_NAME", file, "smtp.fromName", "WattWise Alerts");

        return new Mailer(host, port, ssl, user, password, fromName);
    }

    private static String setting(String envName, Properties file, String key, String fallback) {
        String env = System.getenv(envName);
        if (env != null && !env.trim().isEmpty()) return env.trim();
        String value = file.getProperty(key);
        if (value != null && !value.trim().isEmpty()) return value.trim();
        return fallback;
    }

    public boolean isConfigured() {
        return !user.isEmpty() && !password.isEmpty();
    }

    public static boolean isValidAddress(String address) {
        return address != null && address.length() <= 254 && EMAIL.matcher(address).matches();
    }

    /** Sends one plain-text email. Throws IOException with a readable message on failure. */
    public void send(String to, String subject, String body) throws IOException {
        if (!isConfigured()) {
            throw new IOException("Email is not set up on this server (see mail.properties.example).");
        }
        if (!isValidAddress(to)) {
            throw new IOException("Invalid email address: " + to);
        }

        Socket socket = ssl
                ? SSLSocketFactory.getDefault().createSocket()
                : new Socket();
        socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
        socket.setSoTimeout(TIMEOUT_MS);

        try (Socket s = socket) {
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = s.getOutputStream();

            expect(in, 220, "connect");
            command(out, "EHLO wattwise.local");
            expect(in, 250, "EHLO");

            command(out, "AUTH LOGIN");
            expect(in, 334, "AUTH");
            command(out, b64(user));
            expect(in, 334, "AUTH user");
            command(out, b64(password));
            expect(in, 235, "login (check smtp.user and the app password)");

            command(out, "MAIL FROM:<" + user + ">");
            expect(in, 250, "MAIL FROM");
            command(out, "RCPT TO:<" + to + ">");
            expect(in, 250, "RCPT TO");
            command(out, "DATA");
            expect(in, 354, "DATA");

            out.write(buildMessage(to, subject, body).getBytes(StandardCharsets.US_ASCII));
            out.flush();
            command(out, ".");
            expect(in, 250, "sending the message");

            command(out, "QUIT");
        }
    }

    private String buildMessage(String to, String subject, String body) {
        String date = ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME);
        StringBuilder m = new StringBuilder();
        m.append("From: ").append(encodeWord(fromName)).append(" <").append(user).append(">\r\n");
        m.append("To: <").append(to).append(">\r\n");
        m.append("Subject: ").append(encodeWord(subject)).append("\r\n");
        m.append("Date: ").append(date).append("\r\n");
        m.append("MIME-Version: 1.0\r\n");
        m.append("Content-Type: text/plain; charset=UTF-8\r\n");
        m.append("Content-Transfer-Encoding: base64\r\n");
        m.append("\r\n");

        // Base64 body in 76-character lines (keeps ₹ and other symbols intact,
        // and no line can start with "." so the SMTP end marker is safe)
        String encoded = Base64.getEncoder()
                .encodeToString(body.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < encoded.length(); i += 76) {
            m.append(encoded, i, Math.min(encoded.length(), i + 76)).append("\r\n");
        }
        return m.toString();
    }

    // Header text with non-ASCII characters (like ₹) must be encoded
    private static String encodeWord(String text) {
        String clean = text.replace("\r", " ").replace("\n", " ");
        return "=?UTF-8?B?" + b64(clean) + "?=";
    }

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void command(OutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    // Reads a (possibly multi-line) SMTP reply and checks its status code
    private static void expect(BufferedReader in, int code, String step) throws IOException {
        String line;
        String last = "";
        do {
            line = in.readLine();
            if (line == null) {
                throw new IOException("Mail server closed the connection during " + step);
            }
            last = line;
        } while (line.length() > 3 && line.charAt(3) == '-');

        int got;
        try {
            got = Integer.parseInt(last.substring(0, 3));
        } catch (RuntimeException e) {
            throw new IOException("Unexpected reply from mail server during " + step + ": " + last);
        }
        if (got != code) {
            throw new IOException("Mail server refused " + step + ": " + last);
        }
    }
}
