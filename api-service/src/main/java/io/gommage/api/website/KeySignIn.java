package io.gommage.api.website;

import io.gommage.api.auth.ApiKeys;
import io.gommage.api.auth.Caller;
import io.gommage.jobstore.AccountRepository;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

/** For an account that was made with a command, and so has nobody who could come from GitHub. */
class KeySignIn implements AuthenticationProvider {

    private final ApiKeys keys;
    private final AccountRepository accounts;

    KeySignIn(ApiKeys keys, AccountRepository accounts) {
        this.keys = keys;
        this.accounts = accounts;
    }

    /** Spring Security's form login takes a name and a password. Here the key is the password. */
    @Override
    public Authentication authenticate(Authentication attempt) {
        String key = attempt.getCredentials().toString().strip();
        Caller caller = keys.callerOf(key).orElseThrow(() -> new BadCredentialsException("The key does not work"));
        String accountName = accounts.findById(caller.accountId()).orElseThrow().getName();
        Visitor visitor = new Visitor(caller.accountId(), accountName, caller.keyName());
        return UsernamePasswordAuthenticationToken.authenticated(visitor, null, visitor.getAuthorities());
    }

    @Override
    public boolean supports(Class<?> attempt) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(attempt);
    }
}
