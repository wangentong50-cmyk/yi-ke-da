package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.config.OssImageProperties;
import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.OSSClientBuilder;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Cached readiness; never invokes a model, exposes credentials, or ties liveness to dependencies. */
@Component("productionDependencies")
@ConditionalOnProperty(name="app.production-reliability.required", havingValue="true")
public class ProductionDependenciesHealthIndicator implements HealthIndicator {
    private final ObjectProvider<DataSource> sources;
    private final OssImageProperties images;
    private record Probe(Health health, java.time.Instant checkedAt) { }
    private volatile Probe snapshot = new Probe(Health.outOfService().build(), java.time.Instant.EPOCH);

    public ProductionDependenciesHealthIndicator(ObjectProvider<DataSource> sources, OssImageProperties images) {
        this.sources = sources; this.images = images;
    }
    @Override public Health health() {
        var result=snapshot;
        return result.checkedAt().plusSeconds(90).isBefore(java.time.Instant.now())
            ? Health.outOfService().build() : result.health();
    }
    private void update(Health health) { snapshot=new Probe(health, java.time.Instant.now()); }

    @Scheduled(initialDelay=1000, fixedDelayString="${app.production-reliability.probe-interval-ms:30000}")
    public synchronized void refresh() {
        try {
            var source = sources.getIfAvailable();
            if (source == null || !images.isConfigured()) { update(Health.down().build()); return; }
            try (var connection=source.getConnection()) {
                if (!connection.isValid(2)) { update(Health.down().build()); return; }
            }
            var settings=new ClientBuilderConfiguration(); settings.setConnectionTimeout(2000);
            settings.setSocketTimeout(2000); settings.setMaxErrorRetry(0);
            var client=new OSSClientBuilder().build(images.getEndpoint(), images.getAccessKeyId(), images.getAccessKeySecret(),settings);
            try { update(client.doesBucketExist(images.getBucketName())?Health.up().build():Health.down().build()); }
            finally { client.shutdown(); }
        } catch (RuntimeException | java.sql.SQLException unavailable) { update(Health.down().build()); }
    }
}
