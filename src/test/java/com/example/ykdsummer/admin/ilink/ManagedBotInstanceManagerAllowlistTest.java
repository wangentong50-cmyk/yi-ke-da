package com.example.ykdsummer.admin.ilink;

import com.example.ykdsummer.bot.config.ILinkProperties;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ManagedBotInstanceManagerAllowlistTest {

    @Test
    void emptyAllowlistPreservesExistingAutoStartBehavior() {
        assertThat(ManagedBotInstanceManager.isAllowedInstance("instance-a", Set.of())).isTrue();
    }

    @Test
    void nonEmptyAllowlistAllowsOnlyExactInstanceIds() {
        Set<String> allowlist = Set.of("test-instance");

        assertThat(ManagedBotInstanceManager.isAllowedInstance("test-instance", allowlist)).isTrue();
        assertThat(ManagedBotInstanceManager.isAllowedInstance("other-instance", allowlist)).isFalse();
        assertThat(ManagedBotInstanceManager.isAllowedInstance(" test-instance ", allowlist)).isFalse();
        assertThat(ManagedBotInstanceManager.isAllowedInstance(null, allowlist)).isFalse();
    }

    @Test
    void propertiesNormalizeBlankAllowlistEntries() {
        ILinkProperties properties = new ILinkProperties();
        properties.setInstanceAllowlist(Set.of(" test-instance ", " ", ""));

        assertThat(properties.getInstanceAllowlist()).containsExactly("test-instance");
    }
}
