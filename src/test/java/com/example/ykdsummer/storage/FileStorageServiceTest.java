package com.example.ykdsummer.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileStorageServiceTest {

    @Test
    void keepsSanitizationCollisionsInSeparateUserWorkspaces() throws Exception {
        FileStorageService storage = storage(Files.createTempDirectory("workspace-users"));

        Path colonUser = storage.createSession("managed:a:b", "session-one");
        Path underscoreUser = storage.createSession("managed:a_b", "session-one");

        assertThat(colonUser).isNotEqualTo(underscoreUser);
    }

    @Test
    void enforcesWorkspaceBoundaryForDirectReadAndWriteMethods() throws Exception {
        Path workspace = Files.createTempDirectory("workspace-root");
        Path outside = Files.createTempDirectory("outside-workspace");
        Path outsideFile = Files.write(outside.resolve("private.txt"), new byte[]{1});
        FileStorageService storage = storage(workspace);

        assertThatThrownBy(() -> storage.writeFile(outside, "created.txt", new byte[]{2}))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> storage.readFile(outsideFile))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void enforcesConfiguredTotalSessionSize() throws Exception {
        Path root = Files.createTempDirectory("workspace-quota");
        FileStorageProperties properties = new FileStorageProperties();
        properties.setRoot(root);
        properties.setMaxSessionBytes(1_048_576L);
        FileStorageService storage = new FileStorageService(properties);
        String sessionId = storage.createSession("user-a").sessionId();

        storage.writeInput("user-a", sessionId, "first.bin", new byte[700_000]);

        assertThatThrownBy(() -> storage.writeOutput("user-a", sessionId, "second.bin", new byte[700_000]))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("workspace size");
    }

    @Test
    void rejectsAmbiguousOrPathLikeSessionIds() throws Exception {
        FileStorageService storage = storage(Files.createTempDirectory("workspace-session"));

        assertThatThrownBy(() -> storage.createSession("user-a", "../session"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sessionId");
    }

    private static FileStorageService storage(Path root) {
        FileStorageProperties properties = new FileStorageProperties();
        properties.setRoot(root);
        return new FileStorageService(properties);
    }
}
