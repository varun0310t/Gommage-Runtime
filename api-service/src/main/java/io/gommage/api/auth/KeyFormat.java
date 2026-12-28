package io.gommage.api.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.zip.CRC32;

/**
 * A key is its kind's prefix, then 40 random letters and digits, then a checksum of 6. As with
 * GitHub's tokens, the prefix says what a leaked key belongs to, and the checksum tells a real key
 * from a text that only looks like one. Programs that search code for leaked keys use both.
 */
enum KeyFormat {

    /** An account's. It opens everything in the account. */
    API_KEY("gmg_"),

    /** A session's. It opens only the session's files. */
    FILES_KEY("gmf_");

    private static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int RANDOM_LENGTH = 40;
    private static final int CHECKSUM_LENGTH = 6;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String prefix;

    KeyFormat(String prefix) {
        this.prefix = prefix;
    }

    String newKey() {
        StringBuilder key = new StringBuilder(prefix);
        for (int i = 0; i < RANDOM_LENGTH; i++) {
            key.append(DIGITS.charAt(RANDOM.nextInt(DIGITS.length())));
        }
        return key + checksum(key.toString());
    }

    /** Whether it can be a key of this kind at all. Anything else needs no look in the database. */
    boolean looksRight(String key) {
        int end = prefix.length() + RANDOM_LENGTH;
        return key.length() == end + CHECKSUM_LENGTH
                && key.startsWith(prefix)
                && key.substring(end).equals(checksum(key.substring(0, end)));
    }

    /**
     * What the database keeps instead of an API key. A password would need a slow hash, because people
     * choose passwords that can be guessed. Nobody can guess 40 random characters.
     */
    static String hash(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java has SHA-256", e);
        }
    }

    /** CRC-32, written with the same letters and digits as the rest of the key. */
    private static String checksum(String text) {
        CRC32 crc = new CRC32();
        crc.update(text.getBytes(StandardCharsets.UTF_8));
        long rest = crc.getValue();
        char[] checksum = new char[CHECKSUM_LENGTH];
        for (int i = CHECKSUM_LENGTH - 1; i >= 0; i--) {
            checksum[i] = DIGITS.charAt((int) (rest % DIGITS.length()));
            rest /= DIGITS.length();
        }
        return new String(checksum);
    }
}
