package com.example.ykdsummer.fashion.config;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

/** Fashion uses Bailian embeddings independently from the existing Kitty chat provider. */
@Configuration
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.semantic.enabled"},
        havingValue = "true")
public class FashionSemanticConfiguration {

    @Bean("fashionEmbeddingModel")
    EmbeddingModel fashionEmbeddingModel(FashionSemanticProperties properties,
            org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.ai.service.ProviderCostAccounting> cost) {
        if (!properties.hasEmbeddingCredentials()) {
            throw new IllegalStateException("Fashion semantic retrieval requires a Bailian embedding API key");
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.getEmbeddingConnectTimeout()).build());
        requestFactory.setReadTimeout(properties.getEmbeddingReadTimeout());
        RestClient.Builder restClient = RestClient.builder().requestFactory(requestFactory);
        cost.ifAvailable(value->restClient.requestInterceptor(new com.example.ykdsummer.ai.service.ProviderCostHttpInterceptor(value,new com.fasterxml.jackson.databind.ObjectMapper())));
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(properties.getEmbeddingBaseUrl())
                .apiKey(properties.getEmbeddingApiKey())
                .embeddingsPath("/embeddings")
                .restClientBuilder(restClient)
                .build();
        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .model(properties.getEmbeddingModel())
                .dimensions(properties.getEmbeddingDimensions())
                .encodingFormat("float")
                .build();
        return new OpenAiEmbeddingModel(api, MetadataMode.NONE, options,
                RetryTemplate.builder()
                        .maxAttempts(properties.getEmbeddingMaxAttempts())
                        .fixedBackoff(Duration.ofMillis(200))
                        .build());
    }

    @Bean(destroyMethod = "close")
    QdrantClient fashionQdrantClient(FashionSemanticProperties properties) {
        QdrantGrpcClient.Builder builder = QdrantGrpcClient.newBuilder(
                properties.getQdrantHost(), properties.getQdrantPort(), properties.isQdrantTls());
        if (!properties.getQdrantApiKey().isBlank()) {
            builder.withApiKey(properties.getQdrantApiKey());
        }
        return new QdrantClient(builder.build());
    }

    @Bean("fashionVectorStore")
    VectorStore fashionVectorStore(
            QdrantClient fashionQdrantClient,
            @Qualifier("fashionEmbeddingModel") EmbeddingModel embeddingModel,
            FashionSemanticProperties properties
    ) {
        return QdrantVectorStore.builder(fashionQdrantClient, embeddingModel)
                .collectionName(properties.getCollectionName())
                .initializeSchema(true)
                .build();
    }

    @Bean(name = "fashionSemanticExecutor", destroyMethod = "shutdown")
    ThreadPoolTaskExecutor fashionSemanticExecutor(FashionSemanticProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getWorkerThreads());
        executor.setMaxPoolSize(properties.getWorkerThreads());
        executor.setQueueCapacity(properties.getQueueCapacity());
        executor.setThreadNamePrefix("fashion-semantic-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
