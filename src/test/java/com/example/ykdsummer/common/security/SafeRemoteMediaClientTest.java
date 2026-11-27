package com.example.ykdsummer.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.http.HttpClient;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SafeRemoteMediaClientTest {

    private final SafeRemoteMediaClient client = SafeRemoteMediaClient.production(HttpClient.newHttpClient());

    @Test
    void rejectsPrivateLoopbackMetadataAndCredentialedUrls() {
        assertThatThrownBy(() -> client.validate("http://127.0.0.1/internal.png", Set.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("private address");
        assertThatThrownBy(() -> client.validate("file:///etc/passwd", Set.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("scheme");
        assertThatThrownBy(() -> client.validate("https://user:pass@example.com/image.png", Set.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("host is invalid");
    }

    @Test
    void explicitlyConfiguredProviderHostCanUsePrivateAddressForLocalDeployment() throws Exception {
        assertThat(client.validate("http://127.0.0.1:9000/image.png", Set.of("127.0.0.1")))
                .hasHost("127.0.0.1").hasPort(9000);
    }

    @Test
    void blocksSpecialAddressRangesBeyondRfc1918() throws Exception {
        assertThat(SafeRemoteMediaClient.isBlocked(InetAddress.getByName("100.64.0.1"))).isTrue();
        assertThat(SafeRemoteMediaClient.isBlocked(InetAddress.getByName("169.254.169.254"))).isTrue();
        assertThat(SafeRemoteMediaClient.isBlocked(InetAddress.getByName("8.8.8.8"))).isFalse();
    }
}
