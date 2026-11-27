package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentSessionPersistence;
import com.example.ykdsummer.bot.file.OssDocumentAssetStore;
import jakarta.annotation.PostConstruct;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Fail startup when a required durable production dependency is missing or unhealthy. */
@Component
public class ProductionReliabilityGuard {
    private org.springframework.core.env.Environment environment;
    @org.springframework.beans.factory.annotation.Autowired
    void setEnvironment(org.springframework.core.env.Environment value) { environment = value; }
    private final boolean required;
    private final boolean persistenceEnabled;
    private final boolean ossEnabled;
    private final boolean documentOssEnabled;
    private final boolean ilinkEnabled;
    private final ObjectProvider<DataSource> dataSources;
    private final ObjectProvider<Flyway> flyways;
    private final ObjectProvider<OssImageAssetStore> imageStores;
    private final ObjectProvider<OssDocumentAssetStore> documentStores;
    private final ObjectProvider<JdbcILinkOutboxService> outboxServices;
    private final ObjectProvider<TemporaryGarmentSessionPersistence> temporaryGarmentSessions;

    public ProductionReliabilityGuard(
            @Value("${app.production-reliability.required:false}") boolean required,
            @Value("${app.persistence.enabled:false}") boolean persistenceEnabled,
            @Value("${oss.image.enabled:false}") boolean ossEnabled,
            @Value("${oss.document.enabled:false}") boolean documentOssEnabled,
            @Value("${ilink.enabled:false}") boolean ilinkEnabled,
            ObjectProvider<DataSource> dataSources,
            ObjectProvider<Flyway> flyways,
            ObjectProvider<OssImageAssetStore> imageStores,
            ObjectProvider<OssDocumentAssetStore> documentStores,
            ObjectProvider<JdbcILinkOutboxService> outboxServices,
            ObjectProvider<TemporaryGarmentSessionPersistence> temporaryGarmentSessions
    ) {
        this.required = required;
        this.persistenceEnabled = persistenceEnabled;
        this.ossEnabled = ossEnabled;
        this.documentOssEnabled = documentOssEnabled;
        this.ilinkEnabled = ilinkEnabled;
        this.dataSources = dataSources;
        this.flyways = flyways;
        this.imageStores = imageStores;
        this.documentStores = documentStores;
        this.outboxServices = outboxServices;
        this.temporaryGarmentSessions = temporaryGarmentSessions;
    }

    @PostConstruct
    public void verifyBeforeBotStarts() throws Exception {
        com.example.ykdsummer.common.security.ProductionRuntimePolicy.validate(environment);
        if (!required) return;
        if (!persistenceEnabled) throw new IllegalStateException("生产环境必须启用 MySQL 持久化");
        if (!ossEnabled) throw new IllegalStateException("生产环境必须启用图片 OSS");
        if (ilinkEnabled && !documentOssEnabled) {
            throw new IllegalStateException("启用 iLink 时生产环境必须启用文件 OSS，以持久保存发件箱附件");
        }
        Flyway flyway = flyways.getIfAvailable();
        if (flyway == null) throw new IllegalStateException("生产环境缺少 Flyway 迁移组件");
        flyway.migrate();
        DataSource dataSource = dataSources.getIfAvailable();
        if (dataSource == null) throw new IllegalStateException("生产环境缺少 MySQL 数据源");
        try (var connection = dataSource.getConnection()) {
            if (!connection.isValid(5)) throw new IllegalStateException("MySQL 连接校验失败");
        }
        OssImageAssetStore images = imageStores.getIfAvailable();
        if (images == null) throw new IllegalStateException("生产环境缺少图片 OSS 存储组件");
        images.verifyReadWrite();
        if (ilinkEnabled) {
            OssDocumentAssetStore documents = documentStores.getIfAvailable();
            if (documents == null) throw new IllegalStateException("启用 iLink 时生产环境缺少文件 OSS 存储组件");
            documents.verifyReadWrite();
            if (outboxServices.getIfAvailable() == null) {
                throw new IllegalStateException("启用 iLink 时生产环境缺少持久发件箱组件");
            }
        }
        if (temporaryGarmentSessions.getIfAvailable() == null) {
            throw new IllegalStateException("生产环境缺少 MySQL 临时衣物候选会话持久化组件");
        }
    }
}
