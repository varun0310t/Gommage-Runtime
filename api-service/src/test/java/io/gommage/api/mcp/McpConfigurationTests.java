package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.session.SessionProperties.Environment;
import io.gommage.api.session.SessionProperties.Size;
import io.gommage.common.session.NetworkLevel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class McpConfigurationTests {

    @Test
    void eachSizeIsDescribedWithItsNumbersInItsOrder() {
        Map<String, Size> sizes = new LinkedHashMap<>();
        sizes.put("tiny", new Size(250, 128, 32, 16));
        sizes.put("odd", new Size(1500, 3000, 100, 100));

        assertThat(McpConfiguration.describeSizes(sizes)).isEqualTo(
                "tiny (0.25 CPU, 128 MB of memory, 32 MB of /workspace, 16 processes), "
                        + "odd (1.5 CPU, 3000 MB of memory, 100 MB of /workspace, 100 processes)");
    }

    @Test
    void eachEnvironmentIsALineWithItsLanguagesAndWhatItMayReach() {
        Map<String, Environment> environments = new LinkedHashMap<>();
        environments.put("python", new Environment(Set.of("shell", "python"), NetworkLevel.OFF, List.of()));
        environments.put("python-pip", new Environment(
                Set.of("python", "shell"), NetworkLevel.ALLOWLIST, List.of("pypi.org", "files.pythonhosted.org")));
        environments.put("docs", new Environment(
                Set.of("python"), NetworkLevel.ALLOWLIST, List.of("a.example.com", "b.example.com", "*.c.example.com")));
        environments.put("one-host", new Environment(Set.of("python"), NetworkLevel.ALLOWLIST, List.of("pypi.org")));
        environments.put("web", new Environment(Set.of("python"), NetworkLevel.PUBLIC, List.of()));

        assertThat(McpConfiguration.describeEnvironments(environments)).isEqualTo("""
                python (python, shell): no network
                python-pip (python, shell): only pypi.org and files.pythonhosted.org
                docs (python): only a.example.com, b.example.com and *.c.example.com
                one-host (python): only pypi.org
                web (python): any public host""");
    }
}
