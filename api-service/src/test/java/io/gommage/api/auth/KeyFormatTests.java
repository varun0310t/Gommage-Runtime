package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class KeyFormatTests {

    @ParameterizedTest
    @CsvSource({"API_KEY, gmg_", "FILES_KEY, gmf_"})
    void aNewKeyHasThePrefixOfItsKindAndLooksRightForNoOther(KeyFormat kind, String prefix) {
        String key = kind.newKey();

        assertThat(key).matches(prefix + "[0-9A-Za-z]{46}");
        assertThat(KeyFormat.values()).filteredOn(any -> any.looksRight(key)).containsExactly(kind);
    }

    @Test
    void noTwoKeysAreTheSame() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            keys.add(KeyFormat.API_KEY.newKey());
        }

        assertThat(keys).hasSize(1000);
    }

    /** The checksum is part of every key there is, so it may never change. The key is made up. */
    @Test
    void theChecksumStaysAsItIs() {
        String random = "gmg_0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcd";

        assertThat(KeyFormat.API_KEY.looksRight(random + "1M0u3j")).isTrue();
    }

    @Test
    void aMistypedKeyDoesNotLookRight() {
        String key = KeyFormat.API_KEY.newKey();
        char last = key.charAt(43);

        String mistyped = key.substring(0, 43) + (last == 'x' ? 'y' : 'x') + key.substring(44);
        assertThat(KeyFormat.API_KEY.looksRight(mistyped)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "gmg_", "nonsense", "ghp_0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcd000000"})
    void anythingElseDoesNotLookRightEither(String text) {
        assertThat(KeyFormat.values()).noneMatch(kind -> kind.looksRight(text));
    }

    @Test
    void theHashIsSha256AndDoesNotShowTheKey() {
        // As printf gmg_test | sha256sum prints it.
        assertThat(KeyFormat.hash("gmg_test")).isEqualTo("59b8d47231e7f8eeaab34c6ef7c509a0749adad4cfae2b273a3c613f0e78cfda");
    }
}
