package io.gommage.jobstore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Lets a program in as its account. The key itself is not kept, only its hash. */
@Entity
@Table(name = "api_keys")
public class ApiKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID accountId;

    /** Unique in its account, also after it is revoked. */
    @Column(nullable = false)
    private String name;

    /** SHA-256, in hex. */
    @Column(nullable = false)
    private String hash;

    @Column(nullable = false)
    private Instant createdAt;

    /** Null while the key works. */
    private Instant revokedAt;

    protected ApiKey() {
        // for JPA
    }

    public ApiKey(UUID accountId, String name, String hash) {
        this.accountId = accountId;
        this.name = name;
        this.hash = hash;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getName() {
        return name;
    }

    public String getHash() {
        return hash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }
}
