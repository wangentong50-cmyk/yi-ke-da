package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.FashionCoreRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Builds a complete replacement candidate without touching the serving collection. */
@Service
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.semantic.enabled"},
        havingValue = "true")
public class FashionSemanticShadowIndexService {
    private static final Pattern SAFE_SHADOW_NAME = Pattern.compile("[a-zA-Z0-9_-]{8,128}");
    // DashScope text-embedding-v4 rejects input arrays larger than ten.
    private static final int MAX_EMBEDDING_BATCH_SIZE = 10;

    private final FashionReferenceRepository references;
    private final FashionCoreRepository wardrobe;
    private final FashionReferenceVectorDocumentFactory referenceDocuments;
    private final FashionWardrobeVectorDocumentFactory wardrobeDocuments;
    private final FashionShadowVectorStoreFactory stores;
    private final FashionSemanticProperties properties;

    public FashionSemanticShadowIndexService(FashionReferenceRepository references,
            FashionCoreRepository wardrobe,
            FashionReferenceVectorDocumentFactory referenceDocuments,
            FashionWardrobeVectorDocumentFactory wardrobeDocuments,
            FashionShadowVectorStoreFactory stores,
            FashionSemanticProperties properties) {
        this.references = references;
        this.wardrobe = wardrobe;
        this.referenceDocuments = referenceDocuments;
        this.wardrobeDocuments = wardrobeDocuments;
        this.stores = stores;
        this.properties = properties;
    }

    public ShadowBuildReport build(String shadowCollectionName, int writeBatchSize) {
        String shadow = validateShadowName(shadowCollectionName);
        int batchSize = Math.max(1, Math.min(writeBatchSize, MAX_EMBEDDING_BATCH_SIZE));
        List<FashionReferenceLook> looks = references.activeLooks(2000);
        List<WardrobeItem> wardrobeItems = wardrobe.activeWardrobeItemsForIndex(10000);

        List<Document> publicDocuments = looks.stream()
                .flatMap(look -> referenceDocuments.documents(look).stream())
                .toList();
        List<Document> userDocuments = wardrobeItems.stream().map(wardrobeDocuments::document).toList();
        List<Document> allDocuments = new ArrayList<>(publicDocuments.size() + userDocuments.size());
        allDocuments.addAll(publicDocuments);
        allDocuments.addAll(userDocuments);
        requireUniqueDocumentIds(allDocuments);
        if (allDocuments.isEmpty()) throw new IllegalStateException("Shadow source is empty");

        VectorStore shadowStore = stores.createNew(shadow);
        for (int start = 0; start < allDocuments.size(); start += batchSize) {
            shadowStore.add(allDocuments.subList(start, Math.min(start + batchSize, allDocuments.size())));
        }
        long indexedCount = stores.count(shadow);
        if (indexedCount != allDocuments.size()) {
            throw new IllegalStateException("Shadow point count mismatch: expected=" + allDocuments.size()
                    + ", actual=" + indexedCount + ", collection=" + shadow);
        }
        int garmentCount = looks.stream().mapToInt(look -> look.garments().size()).sum();
        return new ShadowBuildReport(shadow, properties.getCollectionName(), looks.size(), garmentCount,
                wardrobeItems.size(), allDocuments.size(), indexedCount, manifestSha256(allDocuments));
    }

    String validateShadowName(String value) {
        String name = value == null ? "" : value.strip();
        if (!SAFE_SHADOW_NAME.matcher(name).matches() || !name.toLowerCase().contains("_shadow_")) {
            throw new IllegalArgumentException("Shadow collection name must be explicit and contain _shadow_");
        }
        if (name.equals(properties.getCollectionName())) {
            throw new IllegalArgumentException("Shadow collection must differ from the serving collection");
        }
        return name;
    }

    private static void requireUniqueDocumentIds(List<Document> documents) {
        Set<String> ids = new HashSet<>();
        List<String> duplicates = documents.stream().map(Document::getId)
                .filter(id -> !ids.add(id)).distinct().toList();
        if (!duplicates.isEmpty()) throw new IllegalStateException("Duplicate shadow document IDs: " + duplicates);
    }

    private static String manifestSha256(List<Document> documents) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            documents.stream().sorted(Comparator.comparing(Document::getId)).forEach(document -> {
                digest.update(document.getId().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(document.getText().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            });
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record ShadowBuildReport(
            String shadowCollection,
            String servingCollection,
            int referenceLookCount,
            int referenceGarmentCount,
            int wardrobeItemCount,
            int expectedPointCount,
            long indexedPointCount,
            String documentManifestSha256
    ) { }
}
