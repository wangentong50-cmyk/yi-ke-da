package com.example.ykdsummer.ai.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.port.McpCapabilityPort;
import java.net.ConnectException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class McpConnectionManagerTest {

    @Test
    void disabledOrUnconfiguredMcpReturnsEmptyWithoutConnecting() {
        McpClientProperties properties = new McpClientProperties();
        properties.setEnabled(true);
        McpConnectionManager manager = new McpConnectionManager(properties);
        try {
            assertThat(manager.call(McpCapabilityPort.Capability.RETRIEVAL, "search", "{}"))
                    .isEmpty();
            assertThat(manager.connected()).isFalse();
        } finally {
            manager.close();
        }
    }

    @Test
    void capabilityDeadlineIsBoundedByDeploymentMaximum() {
        McpClientProperties properties = new McpClientProperties();
        properties.setMaximumRequestTimeout(Duration.ofSeconds(45));

        assertThat(properties.deadline(McpCapabilityPort.Capability.WEATHER))
                .isEqualTo(Duration.ofSeconds(15));
        assertThat(properties.deadline(McpCapabilityPort.Capability.VIRTUAL_TRY_ON))
                .isEqualTo(Duration.ofSeconds(45));
        assertThat(McpConnectionManager.endpointUrl("http://localhost:9000/", "mcp"))
                .isEqualTo("http://localhost:9000/mcp");
    }

    @Test
    void connectionFailureClassifierTraversesWrappedCauses() {
        assertThat(McpConnectionManager.isConnectionFailure(
                new IllegalStateException(new ConnectException("offline")))).isTrue();
        assertThat(McpConnectionManager.isConnectionFailure(
                new IllegalStateException(new TimeoutException("slow")))).isTrue();
        assertThat(McpConnectionManager.isConnectionFailure(
                new IllegalArgumentException("bad business arguments"))).isFalse();
    }
}
