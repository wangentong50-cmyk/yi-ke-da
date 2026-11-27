package com.example.ykdsummer.bot.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class ILinkDefaultConfigurationTest {

    @Test
    void applicationConfigurationKeepsILinkOptIn() throws IOException {
        Properties properties = new Properties();
        try (InputStream input = getClass().getResourceAsStream("/application.properties")) {
            assertThat(input).as("application.properties must be on the classpath").isNotNull();
            properties.load(input);
        }

        assertThat(properties.getProperty("ilink.enabled"))
                .isEqualTo("${ILINK_ENABLED:false}");
    }
}
