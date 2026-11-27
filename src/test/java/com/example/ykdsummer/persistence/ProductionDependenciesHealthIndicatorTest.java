package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.config.OssImageProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Status;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class ProductionDependenciesHealthIndicatorTest {
    @Test void healthReadNeverCallsExternalProvidersAndStartsNotReady() {
        ObjectProvider<DataSource> provider=mock(ObjectProvider.class);
        var health=new ProductionDependenciesHealthIndicator(provider,new OssImageProperties());
        assertThat(health.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        verifyNoInteractions(provider);
    }
    @Test void missingDatabaseIsDownWithoutExposingDetails() {
        ObjectProvider<DataSource> provider=mock(ObjectProvider.class);
        var health=new ProductionDependenciesHealthIndicator(provider,new OssImageProperties());
        health.refresh(); assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.health().getDetails()).isEmpty();
    }
}
