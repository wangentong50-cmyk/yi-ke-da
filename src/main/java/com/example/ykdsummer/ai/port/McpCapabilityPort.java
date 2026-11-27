package com.example.ykdsummer.ai.port;

import java.time.Duration;
import java.util.Optional;

/** Optional external MCP boundary. Business services depend on this port, never on MCP SDK classes. */
public interface McpCapabilityPort {
    Optional<String> call(Capability capability, String toolName, String jsonArguments);

    enum Capability {
        RETRIEVAL(Duration.ofSeconds(30)),
        WEATHER(Duration.ofSeconds(15)),
        MEDIA_ANALYSIS(Duration.ofSeconds(90)),
        GARMENT_CUTOUT(Duration.ofSeconds(120)),
        VIRTUAL_TRY_ON(Duration.ofSeconds(180));

        private final Duration defaultDeadline;

        Capability(Duration defaultDeadline) {
            this.defaultDeadline = defaultDeadline;
        }

        public Duration defaultDeadline() {
            return defaultDeadline;
        }
    }
}
