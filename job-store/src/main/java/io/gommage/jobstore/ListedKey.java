package io.gommage.jobstore;

import java.time.Instant;

/** A row of {@link ApiKeyRepository#findAllWithAccount}. */
public interface ListedKey {

    /** The account's name. */
    String getAccount();

    String getName();

    Instant getCreatedAt();

    /** Null while the key works. */
    Instant getRevokedAt();
}
