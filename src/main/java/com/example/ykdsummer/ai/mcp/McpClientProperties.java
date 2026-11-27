package com.example.ykdsummer.ai.mcp;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("app.mcp")
public class McpClientProperties {
    private boolean enabled;
    private String baseUrl = "";
    private String endpoint = "/mcp";
    private Duration connectTimeout = Duration.ofSeconds(10);
    private Duration maximumRequestTimeout = Duration.ofMinutes(3);

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl == null ? "" : baseUrl.strip(); }
    public String getEndpoint() { return endpoint; }
    public void setEndpoint(String endpoint) { this.endpoint = endpoint == null ? "/mcp" : endpoint.strip(); }
    public Duration getConnectTimeout() { return connectTimeout; }
    public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = positive(connectTimeout, Duration.ofSeconds(10)); }
    public Duration getMaximumRequestTimeout() { return maximumRequestTimeout; }
    public void setMaximumRequestTimeout(Duration timeout) {
        this.maximumRequestTimeout = positive(timeout, Duration.ofMinutes(3));
    }

    public boolean configured() {
        return enabled && !baseUrl.isBlank();
    }

    public Duration deadline(com.example.ykdsummer.ai.port.McpCapabilityPort.Capability capability) {
        Duration requested = capability == null
                ? com.example.ykdsummer.ai.port.McpCapabilityPort.Capability.RETRIEVAL.defaultDeadline()
                : capability.defaultDeadline();
        return requested.compareTo(maximumRequestTimeout) > 0 ? maximumRequestTimeout : requested;
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
