package io.gommage.worker;

import io.gommage.jobstore.Account;
import io.gommage.jobstore.AccountRepository;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;

/** Every job and session belongs to an account. The worker never asks which one. */
@TestConfiguration(proxyBeanMethods = false)
public class TestAccount {

    private final UUID id;

    TestAccount(AccountRepository accounts) {
        id = accounts.save(new Account("tests")).getId();
    }

    public UUID id() {
        return id;
    }
}
