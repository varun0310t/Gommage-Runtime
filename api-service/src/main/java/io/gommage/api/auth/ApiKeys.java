package io.gommage.api.auth;

import io.gommage.jobstore.Account;
import io.gommage.jobstore.AccountRepository;
import io.gommage.jobstore.ApiKey;
import io.gommage.jobstore.ApiKeyRepository;
import io.gommage.jobstore.ListedKey;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Makes and revokes keys, and finds out whose a key is. */
@Service
public class ApiKeys {

    /** Safe to type in a terminal and to show anywhere. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private final AccountRepository accounts;
    private final ApiKeyRepository keys;

    public ApiKeys(AccountRepository accounts, ApiKeyRepository keys) {
        this.accounts = accounts;
        this.keys = keys;
    }

    /**
     * Makes the account too, if there is none of that name.
     *
     * @return the key. Only its hash is kept, so nobody can read it again after this.
     * @throws ApiKeyException if a name is not allowed, or the account has had a key of that name
     */
    @Transactional
    public String create(String accountName, String keyName) {
        checkName("an account", accountName);
        checkName("a key", keyName);
        Account account = accounts.findByName(accountName).orElseGet(() -> accounts.save(new Account(accountName)));
        if (keys.existsByAccountIdAndName(account.getId(), keyName)) {
            throw new ApiKeyException("Account " + accountName + " already has a key called " + keyName
                    + ". A name is used only once, also after its key is revoked.");
        }
        String key = KeyFormat.API_KEY.newKey();
        keys.save(new ApiKey(account.getId(), keyName, KeyFormat.hash(key)));
        return key;
    }

    /**
     * The next request with the key gets 401.
     *
     * @throws ApiKeyException if there is no such key that still works
     */
    public void revoke(String accountName, String keyName) {
        int revoked = accounts.findByName(accountName)
                .map(account -> keys.revoke(account.getId(), keyName, Instant.now()))
                .orElse(0);
        if (revoked == 0) {
            throw new ApiKeyException("Account " + accountName + " has no key called " + keyName + " that still works.");
        }
    }

    /** Every account's keys, revoked ones too. */
    public List<ListedKey> list() {
        return keys.findAllWithAccount();
    }

    /** Whether any key works. */
    public boolean any() {
        return keys.existsByRevokedAtIsNull();
    }

    /** Empty for a key that was never made or has been revoked. */
    public Optional<Caller> callerOf(String key) {
        if (!KeyFormat.API_KEY.looksRight(key)) {
            return Optional.empty();
        }
        return keys.findByHashAndRevokedAtIsNull(KeyFormat.hash(key))
                .map(found -> new Caller(found.getAccountId(), found.getName()));
    }

    private static void checkName(String what, String name) {
        if (!NAME.matcher(name).matches()) {
            throw new ApiKeyException("'" + name + "' cannot be the name of " + what + ". A name has up to 64 letters, "
                    + "digits, dots, dashes and underscores, and starts with a letter or digit.");
        }
    }
}
