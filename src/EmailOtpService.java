import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public final class EmailOtpService {
    public static final String OTP_OK = "OTP_OK";
    public static final String CONFIG_MISSING = "CONFIG_MISSING";
    public static final String NETWORK_ERROR = "NETWORK_ERROR";
    public static final String PROVIDER_REJECTED = "PROVIDER_REJECTED";

    private static final String CRLF = "\r\n";
    private static final String DEFAULT_SENDER = "Quiz Game";
    private static final String SUBJECT = "Quiz Game Signup OTP";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int DEFAULT_PORT = 465;
    private static final int TIMEOUT_MS = 15_000;
    private static final Properties LOCAL_PROPS = loadLocalProps();

    private EmailOtpService() { }

    public static String generateOtp() {
        return String.valueOf(100000 + RANDOM.nextInt(900000));
    }

    public static String sendOtpStatus(String recipientEmail, String otp) {
        String smtpHost = value("SMTP_HOST");
        String smtpUser = value("SMTP_USERNAME");
        String smtpPass = value("SMTP_PASSWORD");
        String senderEmail = value("OTP_SENDER_EMAIL");
        String senderName = value("OTP_SENDER_NAME", DEFAULT_SENDER);

        if (smtpHost.isEmpty() || smtpUser.isEmpty() || smtpPass.isEmpty() || senderEmail.isEmpty()) {
            return CONFIG_MISSING;
        }
        String body = "Your Quiz Game OTP is: " + otp + ". It will expire in 5 minutes.";
        return sendViaSmtps(
                smtpHost,
                parsePort(value("SMTP_PORT")),
                smtpUser,
                smtpPass,
                senderEmail,
                senderName.isEmpty() ? DEFAULT_SENDER : senderName,
                recipientEmail,
                SUBJECT,
                body);
    }

    private static String value(String key) {
        return value(key, "");
    }

    private static String value(String key, String fallback) {
        String v = System.getenv(key);
        if (v != null && !v.trim().isEmpty()) return v.trim();
        v = LOCAL_PROPS.getProperty(key);
        if (v != null && !v.trim().isEmpty()) return v.trim();
        return fallback;
    }

    private static Properties loadLocalProps() {
        Properties p = new Properties();
        String[] candidates = {
                "smtp-config.properties",
                "config/smtp-config.properties",
                "resources/smtp-config.properties"
        };
        for (String path : candidates) {
            try (InputStream is = EmailOtpService.class.getClassLoader().getResourceAsStream(path)) {
                if (is != null) {
                    p.load(is);
                    return p;
                }
            } catch (IOException ignored) { }
            File file = new File(path);
            if (file.exists()) {
                try (InputStream fis = new java.io.FileInputStream(file)) {
                    p.load(fis);
                    return p;
                } catch (IOException ignored) { }
            }
        }
        return p;
    }

    private static int parsePort(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return DEFAULT_PORT;
        }
    }

    private static String sendViaSmtps(
            String host,
            int port,
            String username,
            String password,
            String senderEmail,
            String senderName,
            String recipientEmail,
            String subject,
            String body) {
        try (SSLSocket socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket(host, port);
             OutputStreamWriter writer = new OutputStreamWriter(socket.getOutputStream());
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {

            socket.setSoTimeout(TIMEOUT_MS);
            expectCode(reader, 220);
            sendLine(writer, "EHLO localhost");
            expectCode(reader, 250);

            sendLine(writer, "AUTH LOGIN");
            expectCode(reader, 334);
            sendLine(writer, b64(username));
            expectCode(reader, 334);
            sendLine(writer, b64(password));
            expectCode(reader, 235);

            sendLine(writer, "MAIL FROM:<" + senderEmail + ">");
            expectCode(reader, 250);
            sendLine(writer, "RCPT TO:<" + recipientEmail + ">");
            int code = readResponseCode(reader);
            if (code != 250 && code != 251) {
                return PROVIDER_REJECTED;
            }

            sendLine(writer, "DATA");
            expectCode(reader, 354);
            writer.write("From: " + senderName + " <" + senderEmail + ">" + CRLF);
            writer.write("To: <" + recipientEmail + ">" + CRLF);
            writer.write("Subject: " + subject + CRLF);
            writer.write("MIME-Version: 1.0" + CRLF);
            writer.write("Content-Type: text/plain; charset=UTF-8" + CRLF + CRLF);
            writer.write(body + CRLF + "." + CRLF);
            writer.flush();
            expectCode(reader, 250);

            sendLine(writer, "QUIT");
            return OTP_OK;
        } catch (IOException e) {
            return fail("SMTP error while sending OTP: ", e, NETWORK_ERROR);
        } catch (IllegalStateException e) {
            return fail("SMTP rejected OTP send: ", e, PROVIDER_REJECTED);
        }
    }

    private static String b64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes());
    }

    private static void sendLine(OutputStreamWriter writer, String line) throws IOException {
        writer.write(line + CRLF);
        writer.flush();
    }

    private static void expectCode(BufferedReader reader, int expectedCode) throws IOException {
        int actualCode = readResponseCode(reader);
        if (actualCode != expectedCode) {
            throw new IllegalStateException("Expected SMTP code " + expectedCode + ", got " + actualCode);
        }
    }

    private static int readResponseCode(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        if (line == null || line.length() < 3) {
            throw new IOException("Empty or invalid SMTP response");
        }
        String codeText = line.substring(0, 3);
        int code;
        try {
            code = Integer.parseInt(codeText);
        } catch (NumberFormatException ex) {
            throw new IOException("Non-numeric SMTP status: " + line);
        }
        while (line.length() > 3 && line.charAt(3) == '-') {
            String next = reader.readLine();
            if (next == null) {
                throw new IOException("SMTP multiline response ended unexpectedly");
            }
            line = next;
        }
        return code;
    }

    private static String fail(String prefix, Exception e, String status) {
        System.err.println(prefix + e.getMessage());
        return status;
    }
}
