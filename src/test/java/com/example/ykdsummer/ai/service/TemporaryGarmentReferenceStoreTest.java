package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentReferenceStoreTest {
    @Test void changedConfirmedFactsOrSamplingRegionDoNotReuseOldCutoutIdentity() {
        var images=new LocalImageAssetStore(tempDir);var image=images.saveIncoming("user-a","photo",new byte[]{1},"image/png");
        var polygon=List.of(List.of(.1,.1),List.of(.4,.1),List.of(.4,.4),List.of(.1,.4));
        var evidence=new PhotoGarmentEvidence("BLUE","TOP","UNKNOWN","SHIRT",BigDecimal.ONE,BigDecimal.ONE,polygon,"USER_SELECTED_REGION",null,"READY","用户确认","USER_CONFIRMED");
        var first=new Garment("g","TOP","CYAN","SOLID","蓝色上衣","上半身",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,evidence);
        var base=new Result(Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,OpaqueUserKey.from("user-a"),"turn",image.assetId(),image.version(),image.contentHash(),"上衣",List.of(first));
        var a=store.remember("user-a",base).getFirst();assertThat(a.samplingPolygon()).isEqualTo(polygon);assertThat(a.description()).doesNotContain("蓝色");
        var second=new Garment("g","TOP","BLUE","SOLID","蓝色上衣","上半身",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,evidence);
        var b=store.remember("user-a",new Result(base.status(),base.schemaVersion(),base.userScope(),base.turnBinding(),base.assetId(),base.version(),base.contentHash(),base.summary(),List.of(second))).getFirst();assertThat(b.id()).isNotEqualTo(a.id());
        var moved=new PhotoGarmentEvidence("BLUE","TOP","UNKNOWN","SHIRT",BigDecimal.ONE,BigDecimal.ONE,List.of(List.of(.5,.5),List.of(.8,.5),List.of(.8,.8),List.of(.5,.8)),"USER_SELECTED_REGION",null,"READY","确认","USER_CONFIRMED");
        var third=new Garment("g",second.category(),second.color(),second.pattern(),second.visibleDescription(),second.region(),second.confidence(),second.fit(),second.fitConfidence(),moved);
        var c=store.remember("user-a",new Result(base.status(),base.schemaVersion(),base.userScope(),base.turnBinding(),base.assetId(),base.version(),base.contentHash(),base.summary(),List.of(third))).getFirst();assertThat(c.id()).isNotEqualTo(b.id());
    }
    @Test void legacyAnalysisIsReanalyzedAndStructuredFitSurvivesJsonPersistence()throws Exception {
        var images=new LocalImageAssetStore(tempDir);var image=images.saveIncoming("user-a","photo",new byte[]{1},"image/png");
        var old=new Result(Status.NO_CLOTHING,"temporary-garments-v1",OpaqueUserKey.from("user-a"),"turn",image.assetId(),image.version(),image.contentHash(),"",List.of());
        store.rememberAnalysis("user-a",old);assertThat(store.analysis("user-a",image.assetId(),image.version(),images)).isEmpty();
        var fresh=new Result(Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,OpaqueUserKey.from("user-a"),"turn",image.assetId(),image.version(),image.contentHash(),"蓝裤",
            List.of(new Garment("garment-1","BOTTOM","BLUE","SOLID","宽松裤子","下半身",new BigDecimal("0.95"),"LOOSE",new BigDecimal("0.92"))));
        var reference=store.remember("user-a",fresh).getFirst();var json=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var restored=json.readValue(json.writeValueAsString(reference),TemporaryGarmentReferenceStore.Reference.class);
        assertThat(restored.fit()).isEqualTo("LOOSE");assertThat(restored.fitConfidence()).isEqualByComparingTo("0.92");
        var legacy=json.readValue("{\"id\":\"old\",\"assetId\":\"a\",\"version\":1}",TemporaryGarmentReferenceStore.Reference.class);
        assertThat(legacy.fit()).isEqualTo("UNKNOWN");assertThat(legacy.fitConfidence()).isZero();
    }
    @TempDir
    Path tempDir;

    private final TemporaryGarmentReferenceStore store = new TemporaryGarmentReferenceStore();

    @Test
    void indexesTenImagesByUserAndResolvesTheSelectedExactVersion() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        for (int index = 0; index < 10; index++) {
            StoredImage image = images.saveIncoming("user-a", "upload-" + index,
                    new byte[]{(byte) index, 1}, "image/png");
            store.remember("user-a", result("user-a", image, index));
        }

        List<TemporaryGarmentReferenceStore.Reference> active = store.active("user-a", images);

        assertThat(active).hasSize(10);
        assertThat(store.active("user-b", images)).isEmpty();
        assertThat(store.contextFor("user-a", images))
                .contains("内部临时图片衣物参考", "temporaryReference=")
                .doesNotContain("confidence=", "assetId=");
        assertThat(active).allSatisfy(reference -> {
            assertThat(images.find("user-a", reference.assetId(), reference.version())).isPresent();
            assertThat(reference.description()).contains("上衣");
        });
    }

    @Test
    void pendingChoiceIsUserScopedAndSelectionSurvivesForFollowUp() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage first = images.saveIncoming("user-a", "first", new byte[]{1}, "image/png");
        StoredImage second = images.saveIncoming("user-a", "second", new byte[]{2}, "image/png");
        var firstRef = store.remember("user-a", result("user-a", first, 1)).getFirst();
        var secondRef = store.remember("user-a", result("user-a", second, 2)).getFirst();

        assertThat(store.rememberPendingChoice("user-a", List.of(firstRef.id(), secondRef.id()))).isTrue();
        assertThat(store.pendingChoice("user-b", images)).isEmpty();
        assertThat(store.selectPending("user-a", 2, images)).get()
                .extracting(TemporaryGarmentReferenceStore.Reference::assetId)
                .isEqualTo(second.assetId());
        assertThat(store.pendingChoice("user-a", images)).isEmpty();
        assertThat(store.selected("user-a", images)).get()
                .extracting(TemporaryGarmentReferenceStore.Reference::version)
                .isEqualTo(second.version());
    }

    @Test
    void webSelectionUsesExactReferenceAndSessionAndCanRetryTheSameClick() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage first = images.saveIncoming("user-a", "first-action", new byte[]{21}, "image/png");
        StoredImage second = images.saveIncoming("user-a", "second-action", new byte[]{22}, "image/png");
        var firstRef = store.remember("user-a", result("user-a", first, 21)).getFirst();
        var secondRef = store.remember("user-a", result("user-a", second, 22)).getFirst();
        assertThat(store.rememberPendingChoice("user-a", List.of(firstRef.id(), secondRef.id()))).isTrue();
        String sessionId = store.currentSessionId("user-a").orElseThrow();

        assertThat(store.selectPendingById("user-a", secondRef.id(), images, "stale-session")).isEmpty();
        assertThat(store.selectPendingById("user-a", firstRef.id(), images, sessionId)).get()
                .extracting(TemporaryGarmentReferenceStore.Reference::id)
                .isEqualTo(firstRef.id());
        assertThat(store.selectPendingById("user-a", firstRef.id(), images, sessionId)).get()
                .extracting(TemporaryGarmentReferenceStore.Reference::id)
                .isEqualTo(firstRef.id());
        assertThat(store.selectPendingById("user-a", secondRef.id(), images, sessionId)).isEmpty();
    }

    @Test
    void externalCandidatePageBindsAnchorAndSelectionToTheSameUserSession() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor", new byte[]{10}, "image/png");
        var anchor = store.remember("user-a", result("user-a", image, 1)).getFirst();
        var candidates = List.of(
                new TemporaryGarmentReferenceStore.ExternalCandidate(
                        "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                        "dataset-1", 1, "EXACT", "ACCEPTED"),
                new TemporaryGarmentReferenceStore.ExternalCandidate(
                        "DATASET-2", "黑色长裤", "BOTTOM", "TROUSERS",
                        "dataset-2", 1, "EXACT", "ACCEPTED"));

        assertThat(store.rememberExternalCandidates("user-a", anchor.id(), "COMPANION",
                "BOTTOM", "给上衣找条裤子", "", candidates)).isTrue();
        assertThat(store.pendingExternalCandidates("user-b")).isEmpty();
        assertThat(store.contextFor("user-a", images))
                .contains("上一轮实际发送的外部候选顺序", "灰色长裤", "dataset-1#v1")
                .contains("[内部临时候选状态=WAITING_FOR_SELECTION; selectionTool=select_temporary_garment_candidate; selectionSessionId=")
                .doesNotContain("candidateCode");
        assertThat(store.selectionState("user-a", images))
                .isEqualTo(TemporaryGarmentReferenceStore.SelectionState.WAITING_FOR_SELECTION);

        assertThat(store.selectExternalCandidate("user-a", 2)).contains(candidates.get(1));
        assertThat(store.pendingExternalCandidates("user-a")).isEmpty();
        assertThat(store.selectedExternalCandidate("user-a")).contains(candidates.get(1));
        assertThat(store.selectedExternalCandidateAnchor("user-a")).contains(anchor.id());
        assertThat(store.selectedExternalCandidateOrdinal("user-a")).hasValue(2);
        assertThat(store.selected("user-a", images)).contains(anchor);
        assertThat(store.contextFor("user-a", images))
                .contains("EXTERNAL_CANDIDATE", "黑色长裤", "dataset-2#v1");
        assertThat(store.selectionState("user-a", images))
                .isEqualTo(TemporaryGarmentReferenceStore.SelectionState.EXTERNAL_SELECTED);
    }

    @Test
    void externalCandidateSessionExpiresWithTheOneHourTemporaryWindow() {
        AtomicLong elapsedNanos = new AtomicLong();
        TemporaryGarmentReferenceStore expiring = new TemporaryGarmentReferenceStore(elapsedNanos::get);
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor", new byte[]{11}, "image/png");
        var anchor = expiring.remember("user-a", result("user-a", image, 1)).getFirst();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                "dataset-1", 1, "EXACT", "ACCEPTED");

        expiring.rememberExternalCandidates("user-a", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(candidate));
        elapsedNanos.set(TemporaryGarmentReferenceStore.RETENTION.toNanos());

        assertThat(expiring.pendingExternalCandidates("user-a")).isEmpty();
        assertThat(expiring.selectExternalCandidate("user-a", 1)).isEmpty();
        assertThat(expiring.selectedExternalCandidate("user-a")).isEmpty();
    }

    @Test
    void restoresTheExactPreviousCandidatePageAfterRestart() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor-history", new byte[]{41, 42}, "image/png");
        var anchor = result("user-a", image, 41);
        AtomicReference<TemporaryGarmentSessionPersistence.Snapshot> persisted = new AtomicReference<>();
        TemporaryGarmentSessionPersistence repository = new TemporaryGarmentSessionPersistence() {
            @Override public Optional<Snapshot> load(String userId, Instant now) {
                Snapshot value = persisted.get();
                return value == null || !value.expiresAt().isAfter(now) ? Optional.empty() : Optional.of(value);
            }
            @Override public void save(String userId, Snapshot snapshot) { persisted.set(snapshot); }
            @Override public void delete(String userId) { persisted.set(null); }
        };
        TemporaryGarmentReferenceStore firstRun = new TemporaryGarmentReferenceStore();
        firstRun.setPersistence(repository);
        var reference = firstRun.remember("user-a", anchor).getFirst();
        var firstBatch = List.of(new TemporaryGarmentReferenceStore.ExternalCandidate(
                "OLD-PANTS", "米色直筒裤", "BOTTOM", "STRAIGHT", "old-image", 1, "EXACT", "ACCEPTED"));
        firstRun.rememberExternalCandidates("user-a", reference.id(), "COMPANION", "BOTTOM", "找裤子", "",
                firstBatch);
        String firstSession = firstRun.currentSessionId("user-a").orElseThrow();
        firstRun.selectExternalCandidate("user-a", 1, images, firstSession);
        assertThat(firstRun.recordSelectedSessionFeedback("user-a", "NEGATIVE")).isTrue();
        firstRun.rememberExternalCandidates("user-a", reference.id(), "COMPANION", "BOTTOM", "换一批", "",
                List.of(new TemporaryGarmentReferenceStore.ExternalCandidate(
                        "NEW-PANTS", "深蓝牛仔裤", "BOTTOM", "JEANS", "new-image", 1, "EXACT", "ACCEPTED")));

        TemporaryGarmentReferenceStore afterRestart = new TemporaryGarmentReferenceStore();
        afterRestart.setPersistence(repository);
        var restored = afterRestart.restorePreviousBatch("user-a", images).orElseThrow();

        assertThat(restored.sessionId()).isEqualTo(firstSession);
        assertThat(afterRestart.pendingExternalCandidates("user-a", images))
                .extracting(TemporaryGarmentReferenceStore.ExternalCandidate::candidateCode)
                .containsExactly("OLD-PANTS");
        assertThat(afterRestart.restoreNextBatch("user-a",images)).isPresent();
        assertThat(afterRestart.pendingExternalCandidates("user-a",images))
                .extracting(TemporaryGarmentReferenceStore.ExternalCandidate::candidateCode).containsExactly("NEW-PANTS");
        assertThat(afterRestart.restorePreviousBatch("user-a",images)).isPresent();
        assertThat(afterRestart.sessionFeedbackForAnchor("user-a", reference.id()))
                .extracting(TemporaryGarmentReferenceStore.SessionFeedback::candidateCode)
                .containsExactly("OLD-PANTS");
        assertThat(afterRestart.contextFor("user-a", images)).contains("本轮搭配负反馈", "米色直筒裤");
        assertThat(afterRestart.selectedExternalCandidate("user-a")).isEmpty();
        assertThat(afterRestart.selectExternalCandidate("user-a", 1, images, firstSession))
                .get().extracting(TemporaryGarmentReferenceStore.ExternalCandidate::candidateCode)
                .isEqualTo("OLD-PANTS");
    }

    @Test
    void boardReadinessIsBoundToTheExactCandidateAndAnchorVersions() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor-board", new byte[]{51, 52}, "image/png");
        var anchor = store.remember("user-a", result("user-a", image, 51)).getFirst();
        var first = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "PANTS-1", "灰色长裤", "BOTTOM", "TROUSERS", "pants-1", 1, "EXACT", "ACCEPTED");
        store.rememberExternalCandidates("user-a", anchor.id(), "COMPANION", "BOTTOM", "找裤子", "",
                List.of(first));
        String firstSession = store.currentSessionId("user-a").orElseThrow();
        assertThat(store.selectExternalCandidate("user-a", 1, images, firstSession)).contains(first);
        assertThat(store.markBoardComposed("user-a", anchor, firstSession, "PANTS-1", 1)).isTrue();
        assertThat(store.boardReadyForCurrentSelection("user-a", images)).isTrue();

        assertThat(store.restoreSelectedBatch("user-a",images,true)).isPresent();
        assertThat(store.selectedExternalCandidate("user-a")).contains(first);
        assertThat(store.boardReadyForCurrentSelection("user-a",images)).isTrue();
        // Deliberately choosing another item keeps the old navigation semantics.
        assertThat(store.restoreSelectedBatch("user-a",images,false)).isPresent();
        assertThat(store.selectedExternalCandidate("user-a")).isEmpty();

        var second = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "PANTS-2", "藏青色牛仔裤", "BOTTOM", "JEANS", "pants-2", 2, "EXACT", "ACCEPTED");
        store.rememberExternalCandidates("user-a", anchor.id(), "COMPANION", "BOTTOM", "再找裤子", "",
                List.of(second));
        String secondSession = store.currentSessionId("user-a").orElseThrow();
        assertThat(store.selectExternalCandidate("user-a", 1, images, secondSession)).contains(second);
        assertThat(store.boardReadyForCurrentSelection("user-a", images)).isFalse();
    }

    @Test
    void contextClearsExternalCandidatesWhenTheirTemporaryAnchorIsNoLongerAvailable() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor", new byte[]{12}, "image/png");
        var anchor = store.remember("user-a", result("user-a", image, 1)).getFirst();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                "dataset-1", 1, "EXACT", "ACCEPTED");

        assertThat(store.rememberExternalCandidates("user-a", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(candidate))).isTrue();
        assertThat(store.contextFor("user-a", images))
                .contains("上一轮实际发送的外部候选顺序", "灰色长裤");

        LocalImageAssetStore missingImages = mock(LocalImageAssetStore.class);

        assertThat(store.contextFor("user-a", missingImages))
                .doesNotContain("上一轮实际发送的外部候选顺序", "灰色长裤");
        assertThat(store.pendingExternalCandidates("user-a")).isEmpty();
    }

    @Test
    void restoresExactCandidateOrderAndSelectedChoiceFromDurableSessionAfterRestart() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "anchor", new byte[]{30, 31}, "image/png");
        var anchor = result("user-a", image, 30);
        AtomicReference<TemporaryGarmentSessionPersistence.Snapshot> persisted = new AtomicReference<>();
        TemporaryGarmentSessionPersistence repository = new TemporaryGarmentSessionPersistence() {
            @Override public Optional<Snapshot> load(String userId, Instant now) {
                Snapshot value = persisted.get();
                return value == null || !value.expiresAt().isAfter(now) ? Optional.empty() : Optional.of(value);
            }
            @Override public void save(String userId, Snapshot snapshot) { persisted.set(snapshot); }
            @Override public void delete(String userId) { persisted.set(null); }
        };
        TemporaryGarmentReferenceStore beforeRestart = new TemporaryGarmentReferenceStore();
        beforeRestart.setPersistence(repository);
        var reference = beforeRestart.remember("user-a", anchor).getFirst();
        var candidates = List.of(
                new TemporaryGarmentReferenceStore.ExternalCandidate(
                        "DATASET-1", "第一条裤子", "BOTTOM", "TROUSERS", "dataset-1", 1, "EXACT", "ACCEPTED"),
                new TemporaryGarmentReferenceStore.ExternalCandidate(
                        "DATASET-2", "第二条裤子", "BOTTOM", "JEANS", "dataset-2", 2, "EXACT", "ACCEPTED"));
        beforeRestart.rememberExternalCandidates("user-a", reference.id(), "COMPANION",
                "BOTTOM", "同一锚点查询", "", candidates);
        String sessionId = beforeRestart.currentSessionId("user-a").orElseThrow();

        TemporaryGarmentReferenceStore afterRestart = new TemporaryGarmentReferenceStore();
        afterRestart.setPersistence(repository);

        assertThat(afterRestart.pendingExternalCandidates("user-a", images)).containsExactlyElementsOf(candidates);
        assertThat(afterRestart.contextFor("user-a", images))
                .contains("selectionSessionId=" + sessionId, "第一条裤子", "第二条裤子");
        assertThat(afterRestart.selectExternalCandidate("user-a", 2, images, "stale-session")).isEmpty();
        assertThat(afterRestart.selectExternalCandidate("user-a", 2, images, sessionId)).contains(candidates.get(1));
        assertThat(afterRestart.selectExternalCandidate("user-a", 2, images, sessionId)).contains(candidates.get(1));
        assertThat(afterRestart.selectExternalCandidate("user-a", 1, images, sessionId)).isEmpty();
        assertThat(afterRestart.selectExternalCandidate("user-a", 2, images, "stale-session")).isEmpty();

        TemporaryGarmentReferenceStore restoredSelection = new TemporaryGarmentReferenceStore();
        restoredSelection.setPersistence(repository);
        assertThat(restoredSelection.selectedExternalCandidate("user-a")).contains(candidates.get(1));
        assertThat(restoredSelection.selectedExternalCandidateOrdinal("user-a")).hasValue(2);
        assertThat(restoredSelection.selectedExternalCandidateAnchor("user-a")).contains(reference.id());
    }

    @Test
    void invalidatesReferencesWhenImageIsExpiredChangedOrMissing() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage stale = new StoredImage("img_stale123456", 1, tempDir.resolve("stale.png"), "old upload", "",
                Instant.now().minus(TemporaryGarmentReferenceStore.RETENTION).minusSeconds(1),
                "image/png", "uploaded", "", "hash");
        StoredImage current = images.saveIncoming("user-a", "current", new byte[]{3}, "image/png");
        var expiredRef = store.remember("user-a", result("user-a", stale, 1)).getFirst();
        var currentRef = store.remember("user-a", result("user-a", current, 2)).getFirst();

        assertThat(store.find("user-a", expiredRef.id(), images)).isEmpty();
        assertThat(store.find("user-a", currentRef.id(), images)).isPresent();

        images.saveRevision("user-a", current.assetId(), "new version", new byte[]{4}, null);
        assertThat(store.find("user-a", currentRef.id(), images)).isPresent();
        assertThat(store.active("user-a", images)).extracting(
                TemporaryGarmentReferenceStore.Reference::id).contains(currentRef.id());
    }

    @Test
    void rejectsResultForAnotherUserAndSupportsExplicitUserClear() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{5}, "image/png");
        Result foreign = result("user-b", image, 1);

        assertThat(store.remember("user-a", foreign)).isEmpty();
        var saved = store.remember("user-a", result("user-a", image, 1)).getFirst();
        store.clearUser("user-a");

        assertThat(store.find("user-a", saved.id(), images)).isEmpty();
    }

    @Test
    void storesNonClothingSceneFactsByOpaqueReferenceForOneHourAndUserScope() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{8, 9}, "image/png");
        Result waterBottle = new Result(Status.NO_CLOTHING, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-a"), "turn-water", image.assetId(), image.version(),
                image.contentHash(), "一个普通水杯", List.of());

        store.rememberAnalysis("user-a", waterBottle);

        assertThat(store.analysis("user-a", image.assetId(), image.version(), images)).contains(waterBottle);
        assertThat(store.analysis("user-b", image.assetId(), image.version(), images)).isEmpty();
        assertThat(store.contextFor("user-a", images))
                .contains("imageReference=ti_", "一个普通水杯", "NO_CLOTHING")
                .doesNotContain("turn-water", "contentHash=");
    }

    @Test
    void restoresRecentImageIdForOnDemandAnalysisWhenVolatileAnalysisCacheIsEmpty() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{8, 11}, "image/png");

        TemporaryGarmentReferenceStore restarted = new TemporaryGarmentReferenceStore();
        String context = restarted.contextFor("user-a", images);

        assertThat(context)
                .contains(TemporaryGarmentReferenceStore.imageReferenceId(image.assetId(), image.version()),
                        "asset=" + image.assetId() + "#v" + image.version(),
                        "scene=尚无有效结构化识别记录", "garmentStatus=NOT_ANALYZED",
                        "调用 analyze_image_garments", "调用 search_temporary_garment_candidates");
        assertThat(restarted.contextFor("user-b", images))
                .doesNotContain(image.assetId(), "imageReference=");
    }

    @Test
    void rehydratedImageDirectoryReusesExactAnalysisInsteadOfMarkingItMissing() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{8, 12}, "image/png");
        Result analysis = result("user-a", image, 3);
        store.rememberAnalysis("user-a", analysis);

        String context = store.contextFor("user-a", images);

        assertThat(context).contains("asset=" + image.assetId() + "#v" + image.version(),
                "garmentStatus=GARMENTS_FOUND", "黑色短袖上衣")
                .doesNotContain("garmentStatus=NOT_ANALYZED");
    }

    @Test
    void storesPartialGarmentDescriptionWithoutCreatingSearchableGarmentReference() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "partial upload", new byte[]{8, 10}, "image/png");
        Result partial = new Result(Status.PARTIAL, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-a"), "turn-partial", image.assetId(), image.version(),
                image.contentHash(), "画面中有一条被裁切的裤子", List.of());

        store.rememberAnalysis("user-a", partial);

        assertThat(store.remember("user-a", partial)).isEmpty();
        assertThat(store.analysis("user-a", image.assetId(), image.version(), images)).contains(partial);
        assertThat(store.contextFor("user-a", images))
                .contains("被裁切的裤子", "PARTIAL")
                .doesNotContain("temporaryReference=");
    }

    @Test
    void expiresReferencesPendingChoicesAndSelectionAfterOneHour() {
        AtomicLong elapsedNanos = new AtomicLong();
        TemporaryGarmentReferenceStore expiring = new TemporaryGarmentReferenceStore(elapsedNanos::get);
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage first = images.saveIncoming("user-a", "first", new byte[]{6}, "image/png");
        StoredImage second = images.saveIncoming("user-a", "second", new byte[]{7}, "image/png");
        var firstRef = expiring.remember("user-a", result("user-a", first, 1)).getFirst();
        var secondRef = expiring.remember("user-a", result("user-a", second, 2)).getFirst();

        assertThat(expiring.rememberPendingChoice("user-a", List.of(firstRef.id(), secondRef.id()))).isTrue();
        assertThat(expiring.selectPending("user-a", 1, images)).isPresent();
        assertThat(expiring.selected("user-a", images)).isPresent();

        elapsedNanos.set(TemporaryGarmentReferenceStore.RETENTION.toNanos());

        assertThat(expiring.active("user-a", images)).isEmpty();
        assertThat(expiring.pendingChoice("user-a", images)).isEmpty();
        assertThat(expiring.selected("user-a", images)).isEmpty();
        assertThat(expiring.contextFor("user-a", images))
                .contains("garmentStatus=NOT_ANALYZED")
                .doesNotContain("temporaryReference=");
    }

    private static Result result(String userId, StoredImage image, int index) {
        return new Result(Status.GARMENTS_FOUND, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from(userId), "turn-" + index, image.assetId(), image.version(),
                image.contentHash(), "", List.of(new Garment("garment-1", "TOP", "BLACK", "SOLID",
                "黑色短袖上衣", "上半身", new BigDecimal("0.93"))));
    }

    @Test void catalogSwitchClearsOnlyMatchingStateAndKeepsOwnedPhotoFacts() {
        var images=new LocalImageAssetStore(tempDir);
        var photo=images.saveIncoming("user-a","photo",new byte[]{7,3},"image/png");
        var ref=store.remember("user-a",result("user-a",photo,1)).getFirst();
        store.rememberGuideChoice("user-a",List.of(ref.id()));store.selectPending("user-a",1,images);
        store.rememberExternalCandidates("user-a",ref.id(),"COMPANION","BOTTOM","裤子","",List.of(
            new TemporaryGarmentReferenceStore.ExternalCandidate("pants","黑裤子","BOTTOM","JEANS","pants-img",1,"EXACT","")));
        store.selectExternalCandidate("user-a",1);
        assertThat(store.selectedExternalCandidate("user-a")).isPresent();
        store.clearMatchingSelection("user-a");
        assertThat(store.active("user-a",images)).containsExactly(ref);
        assertThat(store.selected("user-a",images)).contains(ref);
        assertThat(store.selectedExternalCandidate("user-a")).isEmpty();
        assertThat(store.pendingExternalCandidates("user-a")).isEmpty();
        assertThat(store.selectedOutfitIdentity("user-a",images)).isEmpty();
        assertThat(store.active("other",images)).isEmpty();
    }

    @Test void restoringConfirmedPhotoRequiresTheOriginalOwnedLiveImageAndCompletedReview() {
        var images=new LocalImageAssetStore(tempDir);
        var photo=images.saveIncoming("user-a","photo",new byte[]{5,3},"image/png");
        var evidence=new PhotoGarmentEvidence("BLACK","TOP","UNKNOWN","SHIRT",BigDecimal.ONE,BigDecimal.ONE,List.of(),"USER_SELECTED_REGION",null,"READY","已确认","USER_CONFIRMED");
        var garment=new Garment("g","TOP","BLACK","SOLID","黑上衣","上半身",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,evidence);
        var confirmed=new Result(Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,OpaqueUserKey.from("user-a"),"turn",photo.assetId(),photo.version(),photo.contentHash(),"",List.of(garment));
        var original=store.remember("user-a",confirmed).getFirst();store.clearUser("user-a");
        assertThat(store.restoreConfirmedAnalysis("user-a",confirmed,images)).extracting(TemporaryGarmentReferenceStore.Reference::id).containsExactly(original.id());
        assertThat(store.restoreConfirmedAnalysis("other",confirmed,images)).isEmpty();
        assertThat(store.restoreConfirmedAnalysis("user-a",result("user-a",photo,2),images)).isEmpty();
        images.deleteVersion("user-a",photo.assetId(),photo.version());
        assertThat(store.restoreConfirmedAnalysis("user-a",confirmed,images)).isEmpty();
    }
}
