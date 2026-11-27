package com.example.ykdsummer.common.security;

import com.example.ykdsummer.ai.port.RemoteMediaPort;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Shared SSRF, timeout, status, declared-type and streaming-size gate for remote images.
 * The response URL is revalidated so redirect-following clients cannot silently enter a private network.
 */
public final class SafeRemoteMediaClient implements RemoteMediaPort {
    private static final int BUFFER_SIZE = 8192;

    private final HttpClient client;
    private final boolean allowPrivateAddresses;

    public SafeRemoteMediaClient(HttpClient client, boolean allowPrivateAddresses) {
        this.client = client == null ? HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15)).build() : client;
        this.allowPrivateAddresses = allowPrivateAddresses;
    }

    public static SafeRemoteMediaClient production(HttpClient client) {
        return new SafeRemoteMediaClient(client, false);
    }

    public static SafeRemoteMediaClient testCompatible(HttpClient client) {
        return new SafeRemoteMediaClient(client, true);
    }

    @Override
    public RemoteImage downloadImage(
            String value,
            Duration timeout,
            int maxBytes,
            Set<String> trustedPrivateHosts
    ) throws IOException, InterruptedException {
        URI uri = validate(value, trustedPrivateHosts);
        Duration deadline = timeout == null || timeout.isZero() || timeout.isNegative()
                ? Duration.ofSeconds(60) : timeout;
        if (maxBytes < 1) throw new IOException("maximum image size must be positive");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("Accept", "image/*")
                .timeout(deadline)
                .GET()
                .build();
        HttpResponse<byte[]> response = BoundedHttpBody.send(client,request,maxBytes);
        validate(response.uri().toString(), trustedPrivateHosts);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("image URL returned HTTP " + response.statusCode());
        }
        String contentType = response.headers().firstValue("Content-Type").orElse("")
                .split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (!contentType.isBlank() && !contentType.startsWith("image/")
                && !"application/octet-stream".equals(contentType)) {
            throw new IOException("remote content is not an image");
        }
        long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (declaredLength > maxBytes) {
            throw new IOException("image exceeds maximum size");
        }
        {
            byte[] bytes = response.body();
            if (bytes.length == 0) throw new IOException("image response is empty");
            return new RemoteImage(bytes, contentType, response.uri().toString());
        }
    }

    URI validate(String value, Set<String> trustedPrivateHosts) throws IOException {
        URI uri;
        try {
            uri = URI.create(value == null ? "" : value.strip());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid image URL", invalid);
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new IOException("unsupported image URL scheme");
        }
        if (uri.getHost() == null || uri.getHost().isBlank() || uri.getUserInfo() != null) {
            throw new IOException("image URL host is invalid");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean trustedPrivate = trustedPrivateHosts != null && trustedPrivateHosts.stream()
                .filter(valueHost -> valueHost != null)
                .map(valueHost -> valueHost.toLowerCase(Locale.ROOT))
                .anyMatch(host::equals);
        if (!allowPrivateAddresses && !trustedPrivate) {
            for (InetAddress address : resolve(host)) {
                if (isBlocked(address)) throw new IOException("image URL resolves to a private address");
            }
        }
        int port = uri.getPort();
        if (!allowPrivateAddresses && !trustedPrivate && port != -1 && port != 80 && port != 443) {
            throw new IOException("image URL uses a non-standard port");
        }
        return uri;
    }

    private static InetAddress[] resolve(String host) throws IOException {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException failure) {
            throw new IOException("image URL host cannot be resolved", failure);
        }
    }

    static boolean isBlocked(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return true;
        byte[] raw = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = raw[0] & 0xff;
            int second = raw[1] & 0xff;
            return first == 0 || first == 127 || first >= 224
                    || (first == 100 && second >= 64 && second <= 127)
                    || (first == 169 && second == 254)
                    || (first == 198 && (second == 18 || second == 19));
        }
        return address instanceof Inet6Address && (raw[0] & 0xfe) == 0xfc;
    }

    private static void closeQuietly(InputStream body) {
        if (body == null) return;
        try {
            body.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
