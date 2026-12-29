package io.gommage.api.website;

import io.gommage.jobstore.Account;
import io.gommage.jobstore.AccountRepository;
import io.gommage.jobstore.User;
import io.gommage.jobstore.UserRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds a person's account, and makes it the first time they come. */
@Service
class SignUp {

    private static final Logger log = LoggerFactory.getLogger(SignUp.class);

    private final UserRepository users;
    private final AccountRepository accounts;

    SignUp(UserRepository users, AccountRepository accounts) {
        this.users = users;
        this.accounts = accounts;
    }

    @Transactional
    public Visitor visitor(long githubId, String githubName) {
        User user = users.findByGithubId(githubId).orElseGet(() -> newUser(githubId, githubName));
        user.setGithubName(githubName);
        UUID accountId = user.getAccountIds().iterator().next();
        return new Visitor(accountId, accounts.findById(accountId).orElseThrow().getName(), null);
    }

    /**
     * Never with an account that is there already, even one of the same name: whoever made that one
     * with a command need not be who has the name on GitHub.
     */
    private User newUser(long githubId, String githubName) {
        String name = githubName;
        for (int i = 2; accounts.existsByName(name); i++) {
            name = githubName + "-" + i;
        }
        Account account = accounts.save(new Account(name));
        log.info("{} signed in for the first time and got the account {}", githubName, name);
        return users.save(new User(githubId, githubName, account.getId()));
    }
}
