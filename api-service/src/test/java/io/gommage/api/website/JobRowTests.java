package io.gommage.api.website;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class JobRowTests {

    @Test
    void aJobIsCalledByItsFirstLineAfterTheImports() {
        assertThat(JobRow.label("\n\nimport os\nfrom a import b\n\n  print(1)\nprint(2)")).isEqualTo("print(1)");
        assertThat(JobRow.label("# Count the words\nimport re")).isEqualTo("# Count the words");
        assertThat(JobRow.label("import this\nimport that")).isEqualTo("import this");
        assertThat(JobRow.label("x".repeat(60_000))).hasSize(200);
    }
}
