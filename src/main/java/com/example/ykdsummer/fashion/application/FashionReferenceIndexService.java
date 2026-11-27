package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionReferenceIndexJob;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.semantic.enabled", "app.fashion.reference.enabled"},
        havingValue = "true")
public class FashionReferenceIndexService {
    private static final Logger log = LoggerFactory.getLogger(FashionReferenceIndexService.class);
    private final FashionReferenceRepository repository;
    private final FashionReferenceVectorDocumentFactory documents;
    private final VectorStore vectorStore;
    private final FashionSemanticProperties properties;

    public FashionReferenceIndexService(FashionReferenceRepository repository,
            FashionReferenceVectorDocumentFactory documents,
            @Qualifier("fashionVectorStore") VectorStore vectorStore, FashionSemanticProperties properties) {
        this.repository = repository;
        this.documents = documents;
        this.vectorStore = vectorStore;
        this.properties = properties;
    }

    public List<FashionReferenceIndexJob> claimWork() {
        return repository.claimPendingIndexJobs(properties.getBatchSize(), properties.getProcessingLease(),
                properties.getMaxAttempts());
    }

    public void execute(FashionReferenceIndexJob job) {
        try (var costScope=RecommendationPreferenceContext.open("__PUBLIC_CATALOG__","catalog-index","reference-job:"+job.id()+":"+job.attempts())) {
            Optional<FashionReferenceLook> look = repository.findById(job.referenceLookId());
            if ("DELETE".equals(job.operation()) || look.isEmpty() || !"ACTIVE".equals(look.get().status())) {
                vectorStore.delete(documents.allDocumentIds(job.referenceLookId(),20));
                repository.completeIndexJob(job, "");
                return;
            }
            vectorStore.add(documents.documents(look.get()));
            var currentIds=documents.documents(look.get()).stream().map(org.springframework.ai.document.Document::getId).toList();
            var removed=documents.allDocumentIds(job.referenceLookId(),20).stream().filter(id->!currentIds.contains(id)).toList();
            if(!removed.isEmpty())vectorStore.delete(removed);
            var latest=repository.findById(job.referenceLookId());
            if(latest.isEmpty()||!documents.contentHash(latest.get()).equals(documents.contentHash(look.get()))) {
                repository.requestReindex(job.referenceLookId());
                return;
            }
            repository.completeIndexJob(job, documents.contentHash(look.get()));
            log.info("Fashion public reference indexed look={}", job.referenceLookId());
        } catch (RuntimeException failure) {
            Duration delay = Duration.ofSeconds(Math.min(60L, 1L << Math.min(job.attempts(), 6)));
            repository.retryIndexJob(job, rootMessage(failure), properties.getMaxAttempts(), delay);
            log.warn("Fashion public reference indexing failed look={}: {}", job.referenceLookId(), rootMessage(failure));
        }
    }
    private static String rootMessage(Throwable failure) {
        Throwable current = failure; while (current.getCause() != null) current = current.getCause();
        return current.getClass().getSimpleName() + ": " + String.valueOf(current.getMessage());
    }
}
