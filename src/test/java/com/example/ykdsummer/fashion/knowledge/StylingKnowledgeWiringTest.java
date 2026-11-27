package com.example.ykdsummer.fashion.knowledge;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StylingKnowledgeWiringTest {
    private final ApplicationContextRunner context=new ApplicationContextRunner()
        .withUserConfiguration(StylingKnowledgeService.class)
        .withBean(QdrantClient.class,()->mock(QdrantClient.class))
        .withBean("fashionEmbeddingModel",EmbeddingModel.class,()->mock(EmbeddingModel.class))
        .withBean(FashionSemanticProperties.class,FashionSemanticProperties::new)
        .withBean(ObjectMapper.class,ObjectMapper::new)
        .withBean("fashionSemanticExecutor",ThreadPoolTaskExecutor.class,ThreadPoolTaskExecutor::new)
        .withPropertyValues("app.persistence.enabled=true","app.fashion.semantic.enabled=true");
    @Test void enabledFeatureUsesTheQualifiedProductionConstructor(){
        context.withPropertyValues("app.fashion.knowledge.enabled=true").run(c->{
            assertThat(c).hasNotFailed().hasSingleBean(StylingKnowledgeService.class);
            assertThat(c.getBean(StylingKnowledgeService.class).corpus().rules()).hasSize(22);
        });
    }
    @Test void disabledFeatureDoesNotCreateKnowledgeService(){
        context.withPropertyValues("app.fashion.knowledge.enabled=false").run(c->assertThat(c).hasNotFailed().doesNotHaveBean(StylingKnowledgeService.class));
    }
}
