package io.gommage.worker.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class CappedOutputStreamTests {

    @Test
    void passesOnTheFirstBytesAndDropsTheRest() throws IOException {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        CappedOutputStream capped = new CappedOutputStream(target, 5);

        capped.write(new byte[] {1, 2, 3});
        capped.write(4);
        capped.write(new byte[] {5, 6, 7}, 0, 3);
        capped.write(8);

        assertThat(target.toByteArray()).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    void passesOnEverythingUnderTheCap() throws IOException {
        ByteArrayOutputStream target = new ByteArrayOutputStream();

        new CappedOutputStream(target, 10).write(new byte[] {1, 2, 3});

        assertThat(target.toByteArray()).containsExactly(1, 2, 3);
    }
}
