package io.gommage.worker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/**
 * What a caller of the internal port has to show. Made up anew at every start and written to this
 * worker's row, so only those who can read the database can use the port, as the API does.
 */
@Component
public class AccessKey {

    private static final int BYTES = 32;

    private final String value;

    AccessKey() {
        byte[] random = new byte[BYTES];
        new SecureRandom().nextBytes(random);
        value = HexFormat.of().formatHex(random);
    }

    public String value() {
        return value;
    }

    /** @param authorization the request's header with that name, or null */
    boolean isIn(String authorization) {
        // Takes equally long wherever the two differ, so its time gives nothing away.
        return authorization != null && MessageDigest.isEqual(bytes(authorization), bytes("Bearer " + value));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
