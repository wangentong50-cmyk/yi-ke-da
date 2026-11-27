package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeIngestionRepository;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeConfirmationAttemptStore;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeOperationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FashionWardrobeConfirmationServiceTest {

    @Test
    void replaysTheSameWardrobeItemWhenConfirmationIsRetried() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionWardrobeConfirmationAttemptStore attempts = mock(FashionWardrobeConfirmationAttemptStore.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate candidate = candidate();
        WardrobeItem item = item();
        FashionImageAsset cutout = new FashionImageAsset(101L, "img_cutout", 1, "image/png");
        FashionImageAsset original = new FashionImageAsset(11L, "img_original", 1, "image/jpeg");
        GarmentDraftVersion version = new GarmentDraftVersion(1, "task-1", "", cutout, Instant.now(), true);
        WardrobeConfirmationOperation operation = new WardrobeConfirmationOperation(
                WardrobeConfirmationOperationIds.forCandidate("user-1", candidate.id()),
                7L, "instance-1", candidate.id(), 1, 101L, item.id(),
                "名称：黑色衬衫", Instant.now(), Instant.now());

        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty(), Optional.of(operation));
        when(operations.findByCandidateForUpdate(eq("user-1"), eq(candidate.id()))).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", candidate.id())).thenReturn(Optional.of(candidate));
        when(repository.draftVersions("user-1", candidate.id())).thenReturn(List.of(version));
        when(repository.requireOwnedImageVersion("user-1", 101L)).thenReturn(cutout);
        when(repository.requireOwnedImageVersion("user-1", 11L)).thenReturn(original);
        when(fashion.addWardrobeItemWithImage(eq("user-1"), any(), eq("img_cutout"), eq(1))).thenReturn(item);
        when(fashion.ownedWardrobeItem("user-1", item.id())).thenReturn(Optional.of(item));

        FashionWardrobeIngestionService service = new FashionWardrobeIngestionService(
                repository, operations, fashion, mock(FashionVisionCandidateAnalyzer.class),
                mock(GarmentCutoutService.class), mock(LocalImageAssetStore.class), new ObjectMapper());
        service.setConfirmationAttempts(attempts);

        WardrobeItem first = service.confirmCandidate("user-1", candidate.id());
        WardrobeItem replay = service.confirmCandidate("user-1", candidate.id());

        assertThat(first.id()).isEqualTo(item.id());
        assertThat(replay.id()).isEqualTo(item.id());
        verify(fashion, times(1)).addWardrobeItemWithImage(eq("user-1"), any(), eq("img_cutout"), eq(1));
        verify(repository, times(1)).markCandidateConfirmed(eq("user-1"), eq(candidate.id()), eq(101L), eq(item.id()), any());
        verify(operations, times(1)).saveSuccessful(eq("user-1"), any(WardrobeConfirmationOperation.class));
        verify(repository, times(1)).candidateForUpdate(eq("user-1"), eq(candidate.id()));
        verify(attempts, times(2)).recordPending(eq("user-1"), any(WardrobeConfirmationRequest.Attempt.class));
        verify(attempts, times(2)).markResolved(eq("user-1"), eq(operation.operationId()));
    }

    @Test
    void replaysAReceiptCommittedWhileWaitingForTheCandidateLock() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate candidate = candidate();
        WardrobeItem item = item();
        WardrobeConfirmationOperation operation = new WardrobeConfirmationOperation(
                WardrobeConfirmationOperationIds.forCandidate("user-1", candidate.id()),
                7L, "instance-1", candidate.id(), 1, 101L, item.id(),
                "名称：黑色衬衫", Instant.now(), Instant.now());

        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", candidate.id())).thenReturn(Optional.of(candidate));
        when(operations.findByCandidateForUpdate("user-1", candidate.id())).thenReturn(Optional.of(operation));
        when(fashion.ownedWardrobeItem("user-1", item.id())).thenReturn(Optional.of(item));
        FashionWardrobeIngestionService service = new FashionWardrobeIngestionService(
                repository, operations, fashion, mock(FashionVisionCandidateAnalyzer.class),
                mock(GarmentCutoutService.class), mock(LocalImageAssetStore.class), new ObjectMapper());

        WardrobeItem replay = service.confirmCandidate("user-1", candidate.id());

        assertThat(replay.id()).isEqualTo(item.id());
        verify(fashion, never()).addWardrobeItemWithImage(any(), any(), any(), anyInt());
        verify(repository, never()).markCandidateConfirmed(any(), any(), anyLong(), anyLong(), any());
        verify(operations, never()).saveSuccessful(any(), any());
    }

    @Test
    void doesNotBackfillARequestedVersionWhenTheConfirmedCandidatePointsToAnotherVersion() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate candidate = confirmedCandidate();
        WardrobeItem item = item();
        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", candidate.id())).thenReturn(Optional.of(candidate));
        when(operations.findByCandidateForUpdate("user-1", candidate.id())).thenReturn(Optional.empty());
        when(fashion.ownedWardrobeItem("user-1", item.id())).thenReturn(Optional.of(item));
        when(repository.draftVersions("user-1", candidate.id())).thenReturn(List.of(
                new GarmentDraftVersion(1, "task-1", "", 
                        new FashionImageAsset(101L, "img_cutout", 1, "image/png"), Instant.now(), true)));
        FashionWardrobeIngestionService service = service(repository, operations, fashion);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.confirmCandidate("user-1", candidate.id(), 2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("another draft version");
        verify(operations, never()).saveSuccessful(any(), any());
    }

    @Test
    void reconstructsMissingReceiptFromTheCandidateConfirmedAssetVersion() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate candidate = confirmedCandidate();
        WardrobeItem item = item();
        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", candidate.id())).thenReturn(Optional.of(candidate));
        when(operations.findByCandidateForUpdate("user-1", candidate.id())).thenReturn(Optional.empty());
        when(fashion.ownedWardrobeItem("user-1", item.id())).thenReturn(Optional.of(item));
        when(repository.draftVersions("user-1", candidate.id())).thenReturn(List.of(
                new GarmentDraftVersion(1, "task-1", "", 
                        new FashionImageAsset(101L, "img_cutout", 1, "image/png"), Instant.now(), true)));
        FashionWardrobeIngestionService service = service(repository, operations, fashion);

        assertThat(service.confirmCandidate("user-1", candidate.id()).id()).isEqualTo(item.id());
        org.mockito.ArgumentCaptor<WardrobeConfirmationOperation> saved =
                org.mockito.ArgumentCaptor.forClass(WardrobeConfirmationOperation.class);
        verify(operations).saveSuccessful(eq("user-1"), saved.capture());
        assertThat(saved.getValue().selectedVersion()).isEqualTo(1);
        assertThat(saved.getValue().selectedAssetVersionId()).isEqualTo(101L);
    }

    @Test
    void refusesAnExpiredCandidateBeforeCreatingAWardrobeItem() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate expired = candidateWithStatus(ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION,
                Instant.now().minusSeconds(1));
        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", expired.id())).thenReturn(Optional.of(expired));
        when(operations.findByCandidateForUpdate("user-1", expired.id())).thenReturn(Optional.empty());
        FashionWardrobeIngestionService service = service(repository, operations, fashion);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.confirmCandidate("user-1", expired.id()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");
        verify(fashion, never()).addWardrobeItemWithImage(any(), any(), any(), anyInt());
        verify(operations, never()).saveSuccessful(any(), any());
    }

    @Test
    void cancellationCannotBeRevivedByAStaleConfirmationMessage() {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionCoreService fashion = mock(FashionCoreService.class);
        ClothingCandidate rejected = candidateWithStatus(ClothingCandidateStatus.REJECTED,
                Instant.now().plusSeconds(1800));
        when(operations.findByOperationId(eq("user-1"), any())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("user-1", rejected.id())).thenReturn(Optional.of(rejected));
        when(operations.findByCandidateForUpdate("user-1", rejected.id())).thenReturn(Optional.empty());
        FashionWardrobeIngestionService service = service(repository, operations, fashion);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.confirmCandidate("user-1", rejected.id()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not ready");
        verify(fashion, never()).addWardrobeItemWithImage(any(), any(), any(), anyInt());
        verify(operations, never()).saveSuccessful(any(), any());
    }

    private static FashionWardrobeIngestionService service(
            FashionWardrobeIngestionRepository repository,
            FashionWardrobeOperationRepository operations,
            FashionCoreService fashion
    ) {
        return new FashionWardrobeIngestionService(
                repository, operations, fashion, mock(FashionVisionCandidateAnalyzer.class),
                mock(GarmentCutoutService.class), mock(LocalImageAssetStore.class), new ObjectMapper());
    }

    private static ClothingCandidate confirmedCandidate() {
        ClothingCandidate base = candidate();
        return new ClothingCandidate(
                base.id(), base.appUserId(), base.instanceId(), base.sourceAssetVersionId(), base.candidateIndex(),
                base.displayName(), base.categoryCode(), base.colorPrimary(), base.secondaryColors(), base.styleTags(),
                base.fitCode(), base.seasonTags(), base.analysisAttributesJson(), base.analysisConfidence(),
                base.qualityScore(), base.completenessStatus(), base.retakeGuidance(), ClothingCandidateStatus.FINAL_CONFIRMED,
                101L, 202L, base.provider(), base.model(), base.promptVersion(), base.expiresAt(), base.createdAt(), base.updatedAt());
    }

    private static ClothingCandidate candidateWithStatus(ClothingCandidateStatus status, Instant expiresAt) {
        ClothingCandidate base = candidate();
        return new ClothingCandidate(
                base.id(), base.appUserId(), base.instanceId(), base.sourceAssetVersionId(), base.candidateIndex(),
                base.displayName(), base.categoryCode(), base.colorPrimary(), base.secondaryColors(), base.styleTags(),
                base.fitCode(), base.seasonTags(), base.analysisAttributesJson(), base.analysisConfidence(),
                base.qualityScore(), base.completenessStatus(), base.retakeGuidance(), status,
                base.currentCutoutAssetVersionId(), base.confirmedWardrobeItemId(), base.provider(), base.model(),
                base.promptVersion(), expiresAt, base.createdAt(), base.updatedAt());
    }

    private static ClothingCandidate candidate() {
        return new ClothingCandidate(
                "candidate-1", 7L, "instance-1", 11L, 0, "黑色衬衫", "SHIRT", "BLACK",
                List.of(), List.of("MINIMAL"), "REGULAR", List.of("SUMMER"), "{}",
                new BigDecimal("0.95"), new BigDecimal("0.90"), ClothingCompletenessStatus.READY, "",
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, 101L, null,
                "test", "test-model", "v1", Instant.now().plusSeconds(1800), Instant.now(), Instant.now());
    }

    private static WardrobeItem item() {
        return new WardrobeItem(
                202L, 7L, "instance-1", "黑色衬衫", "TOP", "SHIRT", "BLACK", List.of(),
                List.of("MINIMAL"), "REGULAR", "SOLID", List.of("SUMMER"), List.of(), "COTTON",
                "ACTIVE", "SUCCEEDED", 1, BigDecimal.ONE, "USER_CONFIRMED", "", "1.0.0", "{}",
                Instant.now(), Instant.now());
    }
}
