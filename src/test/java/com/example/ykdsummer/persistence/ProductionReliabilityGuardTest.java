package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentSessionPersistence;
import com.example.ykdsummer.bot.file.OssDocumentAssetStore;
import java.sql.Connection;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProductionReliabilityGuardTest {

    @Test
    void productionModeRequiresMysqlAndOssBeforeBotStartup() {
        var guard = new ProductionReliabilityGuard(true, false, false, false, false,
                provider(null), provider(null), provider(null), provider(null), provider(null), provider(null));

        assertThatThrownBy(guard::verifyBeforeBotStarts)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MySQL");
    }

    @Test
    void productionModeMigratesAndProbesBothStores() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Flyway flyway = mock(Flyway.class);
        OssImageAssetStore images = mock(OssImageAssetStore.class);
        OssDocumentAssetStore documents = mock(OssDocumentAssetStore.class);
        JdbcILinkOutboxService outbox = mock(JdbcILinkOutboxService.class);
        TemporaryGarmentSessionPersistence sessions = mock(TemporaryGarmentSessionPersistence.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(5)).thenReturn(true);
        var guard = new ProductionReliabilityGuard(true, true, true, true, true,
                provider(dataSource), provider(flyway), provider(images), provider(documents), provider(outbox),
                provider(sessions));

        guard.verifyBeforeBotStarts();

        verify(flyway).migrate();
        verify(connection).isValid(5);
        verify(images).verifyReadWrite();
        verify(documents).verifyReadWrite();
    }

    @Test
    void productionWebOnlyModeDoesNotRequireUnusedIlinkDocumentOutbox() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Flyway flyway = mock(Flyway.class);
        OssImageAssetStore images = mock(OssImageAssetStore.class);
        OssDocumentAssetStore documents = mock(OssDocumentAssetStore.class);
        JdbcILinkOutboxService outbox = mock(JdbcILinkOutboxService.class);
        TemporaryGarmentSessionPersistence sessions = mock(TemporaryGarmentSessionPersistence.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(5)).thenReturn(true);
        var guard = new ProductionReliabilityGuard(true, true, true, false, false,
                provider(dataSource), provider(flyway), provider(images), provider(documents), provider(outbox),
                provider(sessions));

        guard.verifyBeforeBotStarts();

        verify(flyway).migrate();
        verify(images).verifyReadWrite();
        verifyNoInteractions(documents, outbox);
    }

    @Test
    void enabledIlinkStillRequiresItsDurableDocumentStore() {
        var guard = new ProductionReliabilityGuard(true, true, true, false, true,
                provider(null), provider(null), provider(null), provider(null), provider(null), provider(null));

        assertThatThrownBy(guard::verifyBeforeBotStarts)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("iLink")
                .hasMessageContaining("文件 OSS");
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
