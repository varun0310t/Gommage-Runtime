package io.gommage.jobstore;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** A person who signs in to the website. Jobs, sessions and keys belong to their account, not to them. */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** GitHub's number for them, which never changes. */
    @Column(nullable = false)
    private long githubId;

    /** At their last sign-in. */
    @Column(nullable = false)
    private String githubName;

    @Column(nullable = false)
    private Instant createdAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "members", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "account_id", nullable = false)
    private Set<UUID> accountIds = new HashSet<>();

    protected User() {
        // for JPA
    }

    public User(long githubId, String githubName, UUID accountId) {
        this.githubId = githubId;
        this.githubName = githubName;
        this.createdAt = Instant.now();
        this.accountIds.add(accountId);
    }

    public UUID getId() {
        return id;
    }

    public long getGithubId() {
        return githubId;
    }

    public String getGithubName() {
        return githubName;
    }

    public void setGithubName(String githubName) {
        this.githubName = githubName;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Only one for now, their own. */
    public Set<UUID> getAccountIds() {
        return accountIds;
    }
}
