package com.example.ykdsummer.testsupport;

import com.example.ykdsummer.ai.config.OssImageProperties;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;

/** Loads the same Spring property sources as the application for explicit live OSS probes. */
public final class OssLiveTestConfiguration {
    private OssLiveTestConfiguration() { }

    public static OssImageProperties imageProperties() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(ProbeConfiguration.class)
                .web(WebApplicationType.NONE)
                .logStartupInfo(false)
                .run()) {
            OssImageProperties source = context.getBean(OssImageProperties.class);
            if (!source.isConfigured()) {
                throw new IllegalStateException("OSS live probe requires complete application OSS configuration");
            }
            OssImageProperties copy = new OssImageProperties();
            copy.setEndpoint(source.getEndpoint());
            copy.setAccessKeyId(source.getAccessKeyId());
            copy.setAccessKeySecret(source.getAccessKeySecret());
            copy.setBucketName(source.getBucketName());
            copy.setPrefix(source.getPrefix());
            copy.setSignedUrlTtl(source.getSignedUrlTtl());
            copy.setMigrateLocalAssets(source.isMigrateLocalAssets());
            return copy;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OssImageProperties.class)
    static class ProbeConfiguration { }
}
