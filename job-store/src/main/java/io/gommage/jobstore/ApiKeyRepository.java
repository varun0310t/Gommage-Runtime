package io.gommage.jobstore;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    /** Runs for every request to the API. */
    Optional<ApiKey> findByHashAndRevokedAtIsNull(String hash);

    /** Whether any key works. */
    boolean existsByRevokedAtIsNull();

    boolean existsByAccountIdAndName(UUID accountId, String name);

    boolean existsByAccountIdAndNameAndRevokedAtIsNull(UUID accountId, String name);

    /** Revoked ones too, the newest first. */
    List<ApiKey> findByAccountIdOrderByCreatedAtDesc(UUID accountId);

    /** @return 0 if there is no such key, or it was revoked before */
    @Modifying
    @Transactional
    @Query("""
            update ApiKey k set k.revokedAt = :now
            where k.accountId = :accountId and k.name = :name and k.revokedAt is null
            """)
    int revoke(UUID accountId, String name, Instant now);

    /** Every account's keys, revoked ones too, the oldest of each account first. */
    @Query("""
            select a.name as account, k.name as name, k.createdAt as createdAt, k.revokedAt as revokedAt
            from ApiKey k join Account a on a.id = k.accountId
            order by a.name, k.createdAt
            """)
    List<ListedKey> findAllWithAccount();
}
