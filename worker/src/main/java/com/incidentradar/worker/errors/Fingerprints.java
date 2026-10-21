package com.incidentradar.worker.errors;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides which ERROR logs are "the same error". With a stack trace: the exception class and the first frame of the
 * application's own code (not the JDK's or a framework's), so the same bug thrown with different data is one group.
 * Without: the message with what varies removed (ids, numbers, quoted values, addresses).
 */
public final class Fingerprints {

    /** Frames of these packages are libraries: the culprit is the first frame outside them. */
    static final List<String> LIBRARY_PREFIXES = List.of(
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "com.sun.",
            "kotlin.",
            "scala.",
            "org.springframework.",
            "org.apache.",
            "org.hibernate.",
            "jakarta.",
            "io.netty.",
            "reactor.",
            "com.fasterxml.",
            "tools.jackson.",
            "org.postgresql.",
            "com.zaxxer.",
            "io.micrometer.",
            "ch.qos.logback.",
            "org.slf4j.",
            "org.eclipse.jetty.",
            "io.undertow.",
            "net.bytebuddy.",
            "jdk.internal.",
            "org.junit.");

    private static final Pattern FRAME = Pattern.compile("^\\s*at\\s+([\\w$.<>/]+)\\.([\\w$<>]+)\\(.*\\)\\s*$");
    private static final Pattern UUID =
            Pattern.compile("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern HEX = Pattern.compile("\\b(0x)?[0-9a-fA-F]{12,}\\b");
    private static final Pattern EMAIL = Pattern.compile("\\b[\\w.+-]+@[\\w-]+\\.[\\w.-]+\\b");
    private static final Pattern URL = Pattern.compile("\\bhttps?://\\S+");
    private static final Pattern QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"");
    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b");
    private static final Pattern NUMBER = Pattern.compile("\\b\\d+([.,]\\d+)?\\b");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private Fingerprints() {}

    /** The group of one ERROR log. */
    public record Key(String fingerprint, String title, String culprit) {}

    public static Key of(String message, String exceptionType, String stackTrace) {
        String normalized = normalize(firstLine(message));
        if (exceptionType != null && !exceptionType.isBlank()) {
            String type = exceptionType.strip();
            String culprit = culprit(stackTrace);
            String basis = "exception\u0000" + type + "\u0000" + (culprit == null ? normalized : culprit);
            String simple = type.substring(type.lastIndexOf('.') + 1);
            return new Key(sha256(basis), clip(simple + " : " + normalized, 300), culprit);
        }
        return new Key(sha256("message\u0000" + normalized), clip(normalized, 300), null);
    }

    /** "com.shop.PaymentClient.charge" from the first application frame, or the first frame at all; null without. */
    static String culprit(String stackTrace) {
        if (stackTrace == null || stackTrace.isBlank()) {
            return null;
        }
        String first = null;
        for (String line : stackTrace.split("\\R")) {
            if (line.strip().startsWith("Caused by:")) {
                break; // the frames of the outer exception are where the application saw it
            }
            Matcher m = FRAME.matcher(line);
            if (!m.matches()) {
                continue;
            }
            String className = m.group(1);
            // "app//com.shop.X" or "java.base/java.util.X": drop the module or class loader prefix.
            className = className.substring(className.lastIndexOf('/') + 1);
            String frame = className + "." + m.group(2);
            if (first == null) {
                first = frame;
            }
            if (LIBRARY_PREFIXES.stream().noneMatch(className::startsWith)) {
                return clip(frame, 300);
            }
        }
        return first == null ? null : clip(first, 300);
    }

    /** The message without what changes from one occurrence to the next. */
    static String normalize(String message) {
        String s = message == null ? "" : message;
        s = URL.matcher(s).replaceAll("<url>");
        s = EMAIL.matcher(s).replaceAll("<email>");
        s = UUID.matcher(s).replaceAll("<id>");
        s = IP.matcher(s).replaceAll("<ip>");
        s = HEX.matcher(s).replaceAll("<hex>");
        s = QUOTED.matcher(s).replaceAll("<value>");
        s = NUMBER.matcher(s).replaceAll("<n>");
        s = SPACES.matcher(s).replaceAll(" ").strip();
        return s.isEmpty() ? "(message vide)" : clip(s, 500);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int end = message.indexOf('\n');
        return end < 0 ? message : message.substring(0, end);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
