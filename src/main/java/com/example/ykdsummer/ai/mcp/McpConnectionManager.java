package com.example.ykdsummer.ai.mcp;

import com.example.ykdsummer.ai.port.McpCapabilityPort;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpClientTransport;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.ai.tool.ToolCallback;

/** Lazy MCP connection with one reconnect attempt and capability-specific hard deadlines. */
@Component
@ConditionalOnProperty(prefix = "app.mcp", name = "enabled", havingValue = "true")
public class McpConnectionManager implements McpCapabilityPort {
    private static final Logger log = LoggerFactory.getLogger(McpConnectionManager.class);

    private final McpClientProperties properties;
    private final AtomicReference<SyncMcpToolCallbackProvider> provider = new AtomicReference<>();
    private final AtomicReference<List<McpSyncClient>> clients = new AtomicReference<>(List.of());
    private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();
    private final Object connectionLock = new Object();

    public McpConnectionManager(McpClientProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<String> call(Capability capability, String toolName, String jsonArguments) {
        if (toolName == null || toolName.isBlank() || !properties.configured()) return Optional.empty();
        Duration deadline = properties.deadline(capability);
        try {
            return invokeWithDeadline(toolName, jsonArguments, deadline);
        } catch (RuntimeException firstFailure) {
            if (!isConnectionFailure(firstFailure)) throw firstFailure;
            log.warn("MCP call interrupted; rebuilding once, tool={}, type={}",
                    toolName, firstFailure.getClass().getSimpleName());
            refresh();
            return invokeWithDeadline(toolName, jsonArguments, deadline);
        }
    }

    public void refresh() {
        synchronized (connectionLock) {
            rebuild();
        }
    }

    boolean connected() {
        return provider.get() != null;
    }

    private Optional<String> invokeWithDeadline(String toolName, String jsonArguments, Duration deadline) {
        Future<Optional<String>> future = calls.submit(() -> invoke(toolName, jsonArguments));
        try {
            return future.get(Math.max(1, deadline.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            throw new McpConnectionException("MCP capability deadline exceeded", timeout);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new McpConnectionException("MCP call interrupted", interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new McpConnectionException("MCP call failed", cause);
        }
    }

    private Optional<String> invoke(String toolName, String jsonArguments) {
        SyncMcpToolCallbackProvider current = currentProvider();
        if (current == null) return Optional.empty();
        for (ToolCallback callback : current.getToolCallbacks()) {
            if (toolName.equals(callback.getToolDefinition().name())) {
                return Optional.ofNullable(callback.call(jsonArguments == null ? "{}" : jsonArguments));
            }
        }
        return Optional.empty();
    }

    private SyncMcpToolCallbackProvider currentProvider() {
        SyncMcpToolCallbackProvider current = provider.get();
        if (current != null) return current;
        synchronized (connectionLock) {
            if (provider.get() == null) rebuild();
            return provider.get();
        }
    }

    private void rebuild() {
        closeClients(clients.getAndSet(List.of()));
        provider.set(null);
        if (!properties.configured()) return;
        try {
            String url = endpointUrl(properties.getBaseUrl(), properties.getEndpoint());
            McpClientTransport transport = HttpClientStreamableHttpTransport.builder(url)
                    .connectTimeout(properties.getConnectTimeout())
                    .customizeRequest(request -> request.timeout(properties.getMaximumRequestTimeout()))
                    .customizeClient(client -> client.version(java.net.http.HttpClient.Version.HTTP_1_1))
                    .build();
            McpSyncClient client = McpClient.sync(transport)
                    .requestTimeout(properties.getMaximumRequestTimeout())
                    .build();
            client.initialize();
            clients.set(List.of(client));
            provider.set(new SyncMcpToolCallbackProvider(List.of(client)));
            log.info("MCP connection established, host={}", URI.create(url).getHost());
        } catch (Exception failure) {
            log.warn("MCP lazy connection failed; next call can retry, type={}",
                    failure.getClass().getSimpleName());
        }
    }

    static String endpointUrl(String baseUrl, String endpoint) {
        String base = baseUrl == null ? "" : baseUrl.replaceFirst("/+$", "");
        String path = endpoint == null || endpoint.isBlank() ? "/mcp" : endpoint.strip();
        return base + (path.startsWith("/") ? path : "/" + path);
    }

    static boolean isConnectionFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof IOException || current instanceof ConnectException
                    || current instanceof HttpTimeoutException || current instanceof HttpConnectTimeoutException
                    || current instanceof TimeoutException || current instanceof McpConnectionException) return true;
        }
        return false;
    }

    private static void closeClients(List<McpSyncClient> values) {
        for (McpSyncClient client : values) {
            try {
                client.close();
            } catch (Exception ignored) {
                // best effort during reconnect/shutdown
            }
        }
    }

    @PreDestroy
    void close() {
        closeClients(clients.getAndSet(List.of()));
        provider.set(null);
        calls.close();
    }

    static final class McpConnectionException extends RuntimeException {
        McpConnectionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
