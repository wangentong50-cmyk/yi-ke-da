package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

import com.example.ykdsummer.fashion.config.OutfitRecommendationProperties;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OutfitRecommendationServiceTest {

    @Test
    void runsSoftReviewOnlyAfterHardGateAndDoesNotPersistRevisionRequests() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationCritic hardCritic = mock(OutfitRecommendationCritic.class);
        OutfitRecommendationSoftCritic softCritic = mock(OutfitRecommendationSoftCritic.class);
        OutfitRecommendationProperties properties = new OutfitRecommendationProperties();
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, hardCritic, repository, properties);
        service.setSoftCritic(softCritic);

        WardrobeItem top = wardrobe(42L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(43L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "soft-critic-user", 42L, List.of("通勤"), List.of("夏季"),
                "晴天 28°C", List.of("简约"), "明天", 2);
        when(wardrobe.ownedWardrobeItem(request.externalUserId(), 42L)).thenReturn(Optional.of(top));
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000)).thenReturn(List.of(top, bottom));
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), List.of(42L, 43L))).thenReturn(Map.of(
                42L, new FashionImageAsset(101L, "soft-top", 1, "image/png"),
                43L, new FashionImageAsset(102L, "soft-bottom", 1, "image/png")));
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(Set.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any())).thenReturn(
                new OutfitRecommendationEngine.EngineResult(List.of(candidate(top, bottom, 88d)), null));
        when(hardCritic.review(any())).thenReturn(new OutfitRecommendationCriticReview(List.of(), List.of()));
        when(softCritic.review(any())).thenReturn(new OutfitRecommendationCriticReview(
                List.of("candidate[0]:不符合通勤场景"), List.of()));

        assertThatThrownBy(() -> service.recommend(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("soft review requested revision");

        var order = inOrder(hardCritic, softCritic);
        order.verify(hardCritic).review(any());
        order.verify(softCritic).review(any());
        verify(repository, never()).save(any(), any());
    }

    @Test
    void performsAtMostOneTargetedRepairAndPersistsOnlyAfterHardRecheck() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationCritic hardCritic = mock(OutfitRecommendationCritic.class);
        OutfitRecommendationSoftCritic softCritic = mock(OutfitRecommendationSoftCritic.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, hardCritic, repository, new OutfitRecommendationProperties());
        service.setSoftCritic(softCritic);

        WardrobeItem top = wardrobe(51L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem oldBottom = wardrobe(52L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        WardrobeItem replacementBottom = wardrobe(53L, "黑色宽松裤", "BOTTOM", "PANTS", "BLACK");
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "repair-user", 51L, List.of("通勤"), List.of("夏季"), "晴天 28°C", List.of("简约"), "明天", 1);
        when(wardrobe.ownedWardrobeItem(request.externalUserId(), 51L)).thenReturn(Optional.of(top));
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000))
                .thenReturn(List.of(top, oldBottom, replacementBottom));
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), List.of(51L, 52L, 53L)))
                .thenReturn(Map.of(
                        51L, new FashionImageAsset(401L, "repair-top", 1, "image/png"),
                        52L, new FashionImageAsset(402L, "repair-old-bottom", 1, "image/png"),
                        53L, new FashionImageAsset(403L, "repair-new-bottom", 1, "image/png")));
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(Set.of());
        OutfitRecommendationEngine.Candidate old = candidate(top, oldBottom, 95d);
        OutfitRecommendationEngine.Candidate replacement = candidate(top, replacementBottom, 90d);
        when(engine.recommend(any(), any(), any(), any(), any(), any())).thenReturn(
                new OutfitRecommendationEngine.EngineResult(List.of(old), null),
                new OutfitRecommendationEngine.EngineResult(List.of(replacement), null));
        when(hardCritic.review(any())).thenReturn(new OutfitRecommendationCriticReview(List.of(), List.of()));
        when(softCritic.review(any())).thenReturn(new OutfitRecommendationCriticReview(
                List.of("candidate[0]:不符合通勤场景"), List.of(), List.of(0)));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        OutfitRecommendationResult result = service.recommend(request);

        assertThat(result.options()).singleElement().satisfies(option ->
                assertThat(option.items()).extracting(OutfitRecommendationResult.Item::wardrobeItemId)
                        .containsExactly(51L, 53L));
        verify(engine, org.mockito.Mockito.times(2)).recommend(any(), any(), any(), any(), any(), any());
        verify(hardCritic, org.mockito.Mockito.times(2)).review(any());
        verify(softCritic).review(any());
        verify(repository).save(request, result);
    }

    @Test
    void scopesAnchorImagesCandidatesAndSnapshotToTheCurrentUser() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationProperties properties = new OutfitRecommendationProperties();
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, properties);
        WardrobeItem anchor = wardrobe(42L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(43L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        FashionImageAsset topImage = new FashionImageAsset(101L, "img_top", 1, "image/png");
        FashionImageAsset bottomImage = new FashionImageAsset(102L, "img_bottom", 1, "image/png");
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "managed:instance-a:wechat-user", 42L, List.of("通勤"), List.of("夏季"),
                "武汉 30°C", List.of("简约"), "明天", 3);
        when(wardrobe.ownedWardrobeItem(request.externalUserId(), 42L)).thenReturn(Optional.of(anchor));
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000)).thenReturn(List.of(anchor, bottom));
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), List.of(42L, 43L)))
                .thenReturn(Map.of(42L, topImage, 43L, bottomImage));
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(Set.of());
        Map<String, WardrobeItem> selected = new LinkedHashMap<>();
        selected.put("TOP", anchor);
        selected.put("BOTTOM", bottom);
        OutfitRecommendationEngine.Candidate candidate = new OutfitRecommendationEngine.Candidate(
                selected, 87d, Map.of("evidence", 0.9d, "color", 0.85d), List.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any()))
                .thenReturn(new OutfitRecommendationEngine.EngineResult(List.of(candidate), null));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        OutfitRecommendationResult result = service.recommend(request);

        assertThat(result.options()).singleElement().satisfies(option -> {
            assertThat(option.items()).extracting(OutfitRecommendationResult.Item::wardrobeItemId)
                    .containsExactly(42L, 43L);
            assertThat(option.displaySummary()).isEqualTo("白色短袖 + 深蓝直筒裤");
        });
        verify(wardrobe).ownedWardrobeItem(request.externalUserId(), 42L);
        verify(wardrobe).primaryWardrobeImages(request.externalUserId(), List.of(42L, 43L));
        verify(repository).save(request, result);
    }

    @Test
    void rejectsAnAnchorThatIsNotOwnedByTheCurrentUserBeforeAnyPublicSearch() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, new OutfitRecommendationProperties());
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "wechat-user-b", 42L, List.of(), List.of(), "", List.of(), "", 3);
        when(wardrobe.ownedWardrobeItem("wechat-user-b", 42L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recommend(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not belong");
        verify(publicSearch, never()).searchGarments(anyString(), any(), anyInt());
        verify(repository, never()).save(any(), any());
    }

    @Test
    void canRecommendFromTheWholeRenderableWardrobeWithoutAnAnchor() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, new OutfitRecommendationProperties());
        WardrobeItem top = wardrobe(51L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(52L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        FashionImageAsset topImage = new FashionImageAsset(201L, "img_top_whole", 1, "image/png");
        FashionImageAsset bottomImage = new FashionImageAsset(202L, "img_bottom_whole", 1, "image/png");
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "whole-wardrobe-user", 0L, List.of("通勤"), List.of("夏季"),
                "武汉 30°C", List.of("简约"), "今天", 2);
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000)).thenReturn(List.of(top, bottom));
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), List.of(51L, 52L)))
                .thenReturn(Map.of(51L, topImage, 52L, bottomImage));
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(Set.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        Map<String, WardrobeItem> selected = new LinkedHashMap<>();
        selected.put("TOP", top);
        selected.put("BOTTOM", bottom);
        OutfitRecommendationEngine.Candidate candidate = new OutfitRecommendationEngine.Candidate(
                selected, 91d, Map.of("evidence", 0.9d), List.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any()))
                .thenReturn(new OutfitRecommendationEngine.EngineResult(List.of(candidate), null));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        OutfitRecommendationResult result = service.recommend(request);

        assertThat(result.anchorWardrobeItemId()).isZero();
        assertThat(result.options()).singleElement().satisfies(option ->
                assertThat(option.items()).extracting(OutfitRecommendationResult.Item::wardrobeItemId)
                        .containsExactly(51L, 52L));
        verify(wardrobe, never()).ownedWardrobeItem(anyString(), anyLong());
        verify(publicSearch, org.mockito.Mockito.times(2)).searchGarments(anyString(), any(), anyInt());
        verify(repository).save(request, result);
    }

    @Test
    void balancesWholeWardrobeAnchorsAndCanReachAnOlderRelevantItem() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, new OutfitRecommendationProperties());

        List<WardrobeItem> items = new ArrayList<>();
        for (int index = 1; index <= 8; index++) {
            items.add(wardrobe(100L + index, "最近上衣" + index, "TOP", "T_SHIRT", "WHITE"));
        }
        for (int index = 1; index <= 8; index++) {
            items.add(wardrobe(200L + index, "下装" + index, "BOTTOM", "TROUSERS", "BLACK"));
        }
        for (int index = 1; index <= 8; index++) {
            items.add(wardrobe(300L + index, "外套" + index, "OUTERWEAR", "JACKET", "NAVY"));
        }
        // It appears last in the repository's updated_at order, but matches the
        // requested scene and must still be eligible as an anchor.
        items.add(wardrobe(99L, "早些时候保存的通勤上衣", "TOP", "T_SHIRT", "WHITE",
                List.of("MINIMAL"), "REGULAR", "SOLID", List.of("SUMMER"),
                List.of("COMMUTE"), "COTTON"));

        Map<Long, FashionImageAsset> images = new LinkedHashMap<>();
        for (WardrobeItem item : items) {
            images.put(item.id(), new FashionImageAsset(item.id() + 1000, "asset-" + item.id(), 1, "image/png"));
        }
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "large-wardrobe-user", 0L, List.of("通勤"), List.of("夏季"),
                "杭州 28°C", List.of("简约"), "今天", 2);
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000)).thenReturn(items);
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), items.stream().map(WardrobeItem::id).toList()))
                .thenReturn(images);
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(java.util.Set.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any())).thenReturn(
                new OutfitRecommendationEngine.EngineResult(List.of(),
                        new OutfitRecommendationResult.MissingItem("BOTTOM", "没有足够证据", 0, 0d)));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        service.recommend(request);

        ArgumentCaptor<WardrobeItem> anchors = ArgumentCaptor.forClass(WardrobeItem.class);
        verify(engine, org.mockito.Mockito.times(16)).recommend(
                anchors.capture(), any(), any(), any(), any(), any());
        assertThat(anchors.getAllValues()).extracting(WardrobeItem::id).contains(99L);
        assertThat(anchors.getAllValues()).extracting(OutfitRecommendationEngine::role)
                .contains("TOP", "BOTTOM", "OUTERWEAR");
    }

    @Test
    void reusesPublicEvidenceForEquivalentWholeWardrobeAnchors() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, new OutfitRecommendationProperties());
        WardrobeItem firstTop = wardrobe(1L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem secondTop = wardrobe(2L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(3L, "黑色长裤", "BOTTOM", "TROUSERS", "BLACK");
        List<WardrobeItem> items = List.of(firstTop, secondTop, bottom);
        Map<Long, FashionImageAsset> images = Map.of(
                1L, new FashionImageAsset(1001L, "asset-1", 1, "image/png"),
                2L, new FashionImageAsset(1002L, "asset-2", 1, "image/png"),
                3L, new FashionImageAsset(1003L, "asset-3", 1, "image/png"));
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "evidence-cache-user", 0L, List.of("通勤"), List.of("夏季"),
                "杭州 28°C", List.of(), "今天", 2);
        when(wardrobe.activeWardrobeItems(request.externalUserId(), 1000)).thenReturn(items);
        when(wardrobe.primaryWardrobeImages(request.externalUserId(), List.of(1L, 2L, 3L)))
                .thenReturn(images);
        when(wardrobe.preferences(request.externalUserId())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds(request.externalUserId(), 60)).thenReturn(java.util.Set.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any())).thenReturn(
                new OutfitRecommendationEngine.EngineResult(List.of(),
                        new OutfitRecommendationResult.MissingItem("BOTTOM", "没有足够证据", 0, 0d)));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        service.recommend(request);

        verify(publicSearch, org.mockito.Mockito.times(2))
                .searchGarments(anyString(), any(), anyInt());
    }

    @Test
    void replacementHardExcludesThePreviouslyShownOutfitBeforeApplyingLimit() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, repository, new OutfitRecommendationProperties());
        WardrobeItem top = wardrobe(51L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem oldBottom = wardrobe(52L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        WardrobeItem newBottom = wardrobe(53L, "黑色宽松裤", "BOTTOM", "PANTS", "BLACK");
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "replace-user", 51L, List.of(), List.of("夏季"), "", List.of(), "", 1);
        when(wardrobe.ownedWardrobeItem("replace-user", 51L)).thenReturn(Optional.of(top));
        when(wardrobe.activeWardrobeItems("replace-user", 1000)).thenReturn(List.of(top, oldBottom, newBottom));
        when(wardrobe.primaryWardrobeImages("replace-user", List.of(51L, 52L, 53L))).thenReturn(Map.of(
                51L, new FashionImageAsset(301L, "top", 1, "image/png"),
                52L, new FashionImageAsset(302L, "old-bottom", 1, "image/png"),
                53L, new FashionImageAsset(303L, "new-bottom", 1, "image/png")));
        when(wardrobe.preferences("replace-user")).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds("replace-user", 60)).thenReturn(Set.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        OutfitRecommendationEngine.Candidate old = candidate(top, oldBottom, 95d);
        OutfitRecommendationEngine.Candidate replacement = candidate(top, newBottom, 90d);
        when(engine.recommend(any(), any(), any(), any(), any(), any()))
                .thenReturn(new OutfitRecommendationEngine.EngineResult(List.of(old, replacement), null));
        when(repository.save(any(), any())).thenAnswer(invocation -> invocation.getArgument(1));

        OutfitRecommendationResult result = service.recommend(request, Set.of("BOTTOM=52|TOP=51"));

        assertThat(result.options()).singleElement().satisfies(option ->
                assertThat(option.items()).extracting(OutfitRecommendationResult.Item::wardrobeItemId)
                        .containsExactly(51L, 53L));
        ArgumentCaptor<OutfitRecommendationRequest> engineRequest =
                ArgumentCaptor.forClass(OutfitRecommendationRequest.class);
        verify(engine).recommend(any(), any(), any(), any(), any(), engineRequest.capture());
        assertThat(engineRequest.getValue().maxResults()).isEqualTo(3);
        verify(repository).save(request, result);
    }

    private static OutfitRecommendationEngine.Candidate candidate(
            WardrobeItem top, WardrobeItem bottom, double score
    ) {
        Map<String, WardrobeItem> selected = new LinkedHashMap<>();
        selected.put("TOP", top);
        selected.put("BOTTOM", bottom);
        return new OutfitRecommendationEngine.Candidate(
                selected, score, Map.of("evidence", score / 100d), List.of());
    }

    private static WardrobeItem wardrobe(
            long id, String name, String parent, String category, String color
    ) {
        return wardrobe(id, name, parent, category, color,
                List.of("MINIMAL"), "REGULAR", "SOLID", List.of("SUMMER"),
                List.of("COMMUTE"), "COTTON");
    }

    private static WardrobeItem wardrobe(
            long id, String name, String parent, String category, String color,
            List<String> styles, String fit, String pattern, List<String> seasons,
            List<String> occasions, String material
    ) {
        Instant now = Instant.now();
        return new WardrobeItem(id, 1L, "instance", name, parent, category, color, List.of(),
                styles, fit, pattern, seasons, occasions, material, "ACTIVE", "SUCCEEDED", 1, BigDecimal.ONE,
                "USER_CONFIRMED", "", "1.0.0", "{}", now, now);
    }
}
