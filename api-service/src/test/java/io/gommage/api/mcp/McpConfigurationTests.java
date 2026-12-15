package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.session.SessionProperties.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpConfigurationTests {

    @Test
    void eachSizeIsDescribedWithItsNumbersInItsOrder() {
        Map<String, Size> sizes = new LinkedHashMap<>();
        sizes.put("tiny", new Size(250, 128, 32, 16));
        sizes.put("odd", new Size(1500, 3000, 100, 100));

        assertThat(McpConfiguration.describe(sizes)).isEqualTo(
                "tiny (0.25 CPU, 128 MB of memory, 32 MB of /workspace, 16 processes), "
                        + "odd (1.5 CPU, 3000 MB of memory, 100 MB of /workspace, 100 processes)");
    }
}
