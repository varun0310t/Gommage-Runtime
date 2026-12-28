package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApiKeyFormatTests {

    @Test
    void aNewKeyHasThePrefixAndLooksRight() {
        String key = ApiKeyFormat.newKey();

        assertThat(key).matches("gmg_[0-9A-Za-z]{46}");
        assertThat(ApiKeyFormat.looksRight(key)).isTrue();
    }

    @Test
    void noTwoKeysAreTheSame() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            keys.add(ApiKeyFormat.newKey());
        }

        assertThat(keys).hasSize(1000);
    }

    /** The checksum is part of every key there is, so it may never change. The key is made up. */
    @Test
    void theChecksumStaysAsItIs() {
        String random = "gmg_0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcd";

        assertThat(ApiKeyFormat.looksRight(random + "1M0u3j")).isTrue();
    }

    @Test
    void aMistypedKeyDoesNotLookRight() {
        String key = ApiKeyFormat.newKey();
        char last = key.charAt(43);

        assertThat(ApiKeyFormat.looksRight(key.substring(0, 43) + (last == 'x' ? 'y' : 'x') + key.substring(44))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "gmg_", "nonsense", "ghp_0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcd000000"})
    void anythingElseDoesNotLookRightEither(String text) {
        assertThat(ApiKeyFormat.looksRight(text)).isFalse();
    }

    @Test
    void theHashIsSha256AndDoesNotShowTheKey() {
        // As printf gmg_test | sha256sum prints it.
        assertThat(ApiKeyFormat.hash("gmg_test")).isEqualTo("59b8d47231e7f8eeaab34c6ef7c509a0749adad4cfae2b273a3c613f0e78cfda");
    }
}
