package com.incidentradar.api.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Format, generation and hashing of ingestion keys.
 *
 * <p>Format: {@code ir_<prefix>_<secret>}, where the 8-character prefix is public (stored in clear,
 * used for lookup and shown in the UI) and the secret is 256 random bits. Because the secret is
 * long and random, a fast SHA-256 hash is enough: unlike passwords, it cannot be brute-forced.
 */
public final class IngestionKeyCodec {

    private static final Pattern FORMAT = Pattern.compile("ir_([a-z0-9]{8})_([A-Za-z0-9_-]{32,64})");
    private static final String PREFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private IngestionKeyCodec() {}

    public record ParsedKey(String prefix, String fullKey) {}

    public static String generate() {
        var prefix = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            prefix.append(PREFIX_ALPHABET.charAt(RANDOM.nextInt(PREFIX_ALPHABET.length())));
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return "ir_" + prefix + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    public static Optional<ParsedKey> parse(String key) {
        if (key == null) {
            return Optional.empty();
        }
        var matcher = FORMAT.matcher(key.strip());
        return matcher.matches() ? Optional.of(new ParsedKey(matcher.group(1), matcher.group())) : Optional.empty();
    }

    public static String hash(String fullKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(fullKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /** Constant-time comparison, so response time does not reveal how many characters matched. */
    public static boolean matches(String fullKey, String expectedHash) {
        return MessageDigest.isEqual(
                hash(fullKey).getBytes(StandardCharsets.US_ASCII), expectedHash.getBytes(StandardCharsets.US_ASCII));
    }
}
