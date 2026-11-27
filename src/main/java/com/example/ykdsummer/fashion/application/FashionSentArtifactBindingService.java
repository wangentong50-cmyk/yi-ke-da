package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/**
 * Binds outbound clean-dataset images to their real candidate identity for a short period.
 * This is not wardrobe ingestion: the source scope remains EXTERNAL_CANDIDATE.
 */
@Service
@ConditionalOnBean(FashionDatasetCandidateService.class)
public class FashionSentArtifactBindingService {

    private static final Logger log = LoggerFactory.getLogger(FashionSentArtifactBindingService.class);
    private static final long BINDING_TTL_SECONDS = 30 * 60L;

    private final FashionDatasetCandidateService candidates;
    private final FashionSentArtifactBindingRepository repository;
    private final Cache<Key, List<FashionSentArtifactBinding>> memory = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterWrite(Duration.ofSeconds(BINDING_TTL_SECONDS))
            .build();

    public FashionSentArtifactBindingService(
            FashionDatasetCandidateService candidates,
            ObjectProvider<FashionSentArtifactBindingRepository> repository
    ) {
        this.candidates = candidates;
        this.repository = repository.getIfAvailable();
    }

    /** Records every exact external candidate represented by a successfully sent image. */
    public void recordSentImage(String externalUserId, String outboundMessageId, byte[] bytes, int displayRank) {
        String user = safe(externalUserId);
        String sha256 = sha256(bytes);
        if (user.isBlank() || sha256.isBlank()) return;
        List<FashionExternalCandidate> matches = candidates.findByImageSha256(sha256);
        if (matches.isEmpty()) return;
        Instant sentAt = Instant.now();
        Instant expiresAt = sentAt.plusSeconds(BINDING_TTL_SECONDS);
        List<FashionSentArtifactBinding> bindings = matches.stream()
                .map(candidate -> new FashionSentArtifactBinding(
                        "EXTERNAL_CANDIDATE", candidate.candidateCode(), candidate.sourceLookCode(),
                        candidate.sourceLookId(), candidate.sourceItemIndex(), sha256,
                        candidate.imageAssetId(), candidate.imageAssetVersion(), Math.max(1, displayRank),
                        sentAt, expiresAt))
                .toList();
        memory.put(new Key(user, sha256), bindings);
        if (repository != null) {
            for (FashionSentArtifactBinding binding : bindings) {
                try {
                    repository.save(user, binding);
                } catch (RuntimeException failure) {
                    log.warn("Could not persist sent fashion image binding, user={}", anonymize(user), failure);
                }
            }
        }
    }

    public Resolution resolve(String externalUserId, byte[] bytes) {
        String user = safe(externalUserId);
        String sha256 = sha256(bytes);
        if (user.isBlank() || sha256.isBlank()) return Resolution.notFound(sha256);
        List<FashionSentArtifactBinding> cached = memory.getIfPresent(new Key(user, sha256));
        List<FashionSentArtifactBinding> matches = new ArrayList<>(cached == null ? List.of() : cached);
        if (repository != null) {
            try {
                matches.addAll(repository.findRecent(user, sha256, Instant.now()));
            } catch (RuntimeException failure) {
                log.warn("Could not read sent fashion image binding, user={}", anonymize(user), failure);
            }
        }
        List<FashionSentArtifactBinding> unique = matches.stream()
                .filter(binding -> binding != null && binding.expiresAt() != null
                        && binding.expiresAt().isAfter(Instant.now()))
                .collect(java.util.stream.Collectors.toMap(
                        FashionSentArtifactBinding::candidateCode,
                        binding -> binding,
                        (first, ignored) -> first,
                        java.util.LinkedHashMap::new))
                .values().stream()
                .sorted(Comparator.comparing(FashionSentArtifactBinding::sentAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (unique.isEmpty()) return Resolution.notFound(sha256);
        if (unique.size() > 1) return Resolution.ambiguous(sha256, unique);
        return Resolution.unique(sha256, unique.getFirst());
    }

    public static String sha256(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) result.append(String.format("%02x", value));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static String anonymize(String value) {
        return Integer.toHexString(value.hashCode());
    }

    private record Key(String externalUserId, String sha256) { }

    public record Resolution(Status status, String imageSha256, FashionSentArtifactBinding binding,
                             List<FashionSentArtifactBinding> candidates) {
        public static Resolution unique(String sha256, FashionSentArtifactBinding binding) {
            return new Resolution(Status.UNIQUE, sha256, binding, List.of(binding));
        }

        public static Resolution ambiguous(String sha256, List<FashionSentArtifactBinding> candidates) {
            return new Resolution(Status.AMBIGUOUS, sha256, null, List.copyOf(candidates));
        }

        public static Resolution notFound(String sha256) {
            return new Resolution(Status.NOT_FOUND, sha256, null, List.of());
        }

        public boolean unique() { return status == Status.UNIQUE && binding != null; }
    }

    public enum Status { UNIQUE, AMBIGUOUS, NOT_FOUND }
}
