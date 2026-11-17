package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.JobOutputMessage.Kind;
import io.gommage.sandbox.StdStream;
import io.gommage.worker.OutputPublisher.JobOutput;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * How output is batched into messages. No Kafka here: the messages go into a list. The timer is
 * set to an hour, so a message is only sent when a test flushes or closes, or when enough text
 * is waiting.
 */
class OutputPublisherTests {

    private static final UUID JOB = UUID.randomUUID();

    private final List<JobOutputMessage> sent = new CopyOnWriteArrayList<>();
    private boolean kafkaIsDown;

    private final OutputPublisher publisher = new OutputPublisher(
            message -> {
                if (kafkaIsDown) {
                    return CompletableFuture.failedFuture(new IllegalStateException("no broker"));
                }
                sent.add(message);
                return CompletableFuture.completedFuture(null);
            },
            Duration.ofHours(1));

    @AfterEach
    void stopTheTimer() {
        publisher.destroy();
    }

    @Test
    void outputOfOneStreamInARowBecomesOneMessage() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDOUT, bytes("one\n"));
        output.onOutput(StdStream.STDOUT, bytes("two\n"));

        output.flush();

        assertThat(sent).containsExactly(new JobOutputMessage(JOB, 1, Kind.STDOUT, "one\ntwo\n"));
    }

    @Test
    void stdoutAndStderrKeepTheOrderTheyWereWrittenIn() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDOUT, bytes("a"));
        output.onOutput(StdStream.STDERR, bytes("b"));
        output.onOutput(StdStream.STDERR, bytes("c"));
        output.onOutput(StdStream.STDOUT, bytes("d"));

        output.flush();

        assertThat(sent)
                .containsExactly(
                        new JobOutputMessage(JOB, 1, Kind.STDOUT, "a"),
                        new JobOutputMessage(JOB, 2, Kind.STDERR, "bc"),
                        new JobOutputMessage(JOB, 3, Kind.STDOUT, "d"));
    }

    @Test
    void theNumberingGoesOnAcrossFlushes() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDOUT, bytes("first"));
        output.flush();
        output.onOutput(StdStream.STDOUT, bytes("second"));
        output.flush();
        output.flush();

        assertThat(sent)
                .containsExactly(
                        new JobOutputMessage(JOB, 1, Kind.STDOUT, "first"),
                        new JobOutputMessage(JOB, 2, Kind.STDOUT, "second"));
    }

    @Test
    void aCharacterSplitAcrossTwoPiecesArrivesWhole() {
        byte[] euro = bytes("€"); // three bytes
        JobOutput output = publisher.open(JOB);

        output.onOutput(StdStream.STDOUT, new byte[] {'5', euro[0]});
        output.flush();
        output.onOutput(StdStream.STDOUT, new byte[] {euro[1], euro[2], '!'});
        output.flush();

        // The first byte of the euro sign is held back until the rest of it has come.
        assertThat(sent)
                .containsExactly(
                        new JobOutputMessage(JOB, 1, Kind.STDOUT, "5"), new JobOutputMessage(JOB, 2, Kind.STDOUT, "€!"));
    }

    @Test
    void bytesThatAreNotTextBecomeTheReplacementCharacter() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDOUT, new byte[] {'a', (byte) 0xff, 'b'});
        // The start of a character whose other bytes never come.
        output.onOutput(StdStream.STDOUT, new byte[] {bytes("€")[0]});

        output.close();

        assertThat(textOf(Kind.STDOUT)).isEqualTo("a�b�");
    }

    @Test
    void closeSendsWhatIsWaitingAndIgnoresWhatComesAfter() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDERR, bytes("last words"));

        output.close();
        output.onOutput(StdStream.STDERR, bytes("too late"));
        output.close();

        assertThat(sent).containsExactly(new JobOutputMessage(JOB, 1, Kind.STDERR, "last words"));
    }

    @Test
    void enoughWaitingTextIsSentWithoutWaitingForTheTimer() {
        JobOutput output = publisher.open(JOB);
        byte[] kilobyte = new byte[1024];
        Arrays.fill(kilobyte, (byte) 'x');

        for (int i = 0; i < 8; i++) {
            output.onOutput(StdStream.STDOUT, kilobyte);
        }

        await().atMost(Duration.ofSeconds(5)).until(() -> !sent.isEmpty());
        assertThat(sent.getFirst().data()).hasSize(OutputPublisher.MAX_PIECE_CHARS);
    }

    @Test
    void aLotOfTextIsCutIntoMessagesOfLimitedSize() {
        JobOutput output = publisher.open(JOB);
        String text = "x".repeat(OutputPublisher.MAX_PIECE_CHARS * 2 + 10);

        output.onOutput(StdStream.STDOUT, bytes(text));
        output.close();

        assertThat(sent).allSatisfy(message -> assertThat(message.data().length())
                .isLessThanOrEqualTo(OutputPublisher.MAX_PIECE_CHARS));
        assertThat(sent).extracting(JobOutputMessage::seq).containsExactly(1L, 2L, 3L);
        assertThat(textOf(Kind.STDOUT)).isEqualTo(text);
    }

    @Test
    void aCutNeverFallsBetweenTheTwoHalvesOfACharacter() {
        // An emoji is two Java chars. With one 'x' in front, every cut would fall inside one.
        String text = "x" + "😀".repeat(OutputPublisher.MAX_PIECE_CHARS);

        List<String> parts = OutputPublisher.split(text);

        assertThat(parts).hasSizeGreaterThan(1);
        assertThat(parts).allSatisfy(part -> {
            assertThat(part.length()).isLessThanOrEqualTo(OutputPublisher.MAX_PIECE_CHARS);
            assertThat(Character.isHighSurrogate(part.charAt(part.length() - 1))).isFalse();
        });
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    @Test
    void afterAPieceIsLostNothingMoreOfThatJobIsSent() {
        JobOutput output = publisher.open(JOB);
        output.onOutput(StdStream.STDOUT, bytes("arrives"));
        output.flush();

        kafkaIsDown = true;
        output.onOutput(StdStream.STDOUT, bytes("is lost"));
        output.flush();
        kafkaIsDown = false;
        output.onOutput(StdStream.STDOUT, bytes("would leave a hole"));
        output.close();

        assertThat(sent).containsExactly(new JobOutputMessage(JOB, 1, Kind.STDOUT, "arrives"));
    }

    @Test
    void theEndOfAJobIsAnnouncedWithAnEndMessage() {
        publisher.publishEnd(JOB);

        assertThat(sent).containsExactly(new JobOutputMessage(JOB, 0, Kind.END, null));
    }

    @Test
    void announcingTheEndNeverThrowsEvenWhenKafkaIsDown() {
        kafkaIsDown = true;

        publisher.publishEnd(JOB);

        assertThat(sent).isEmpty();
    }

    private String textOf(Kind kind) {
        return sent.stream()
                .filter(message -> message.kind() == kind)
                .map(JobOutputMessage::data)
                .collect(Collectors.joining());
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
