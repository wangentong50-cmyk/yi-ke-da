package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionQueryRefinementService;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.domain.FashionUserProfile;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionToolsCallbackTest {

    @Test
    void readsOnlyTheCurrentUsersFashionDataAndAddsConfirmedImageToWardrobe() {
        FashionCoreService service = mock(FashionCoreService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("managed:instance-a:wechat-user");
        FashionTools tools = new FashionTools(service, collector, AiTraceLogger.disabled());
        WardrobeItem item = item(17L, "JEANS", "深蓝", List.of("简约", "通勤"), List.of("春季", "秋季"), List.of("通勤"));
        when(service.profile("managed:instance-a:wechat-user")).thenReturn(new FashionUserProfile(
                9L, "女", "简约通勤", new BigDecimal("300"), new BigDecimal("800"), List.of("通勤", "面试"),
                70, null, Instant.now(), Instant.now()));
        when(service.preferences("managed:instance-a:wechat-user")).thenReturn(List.of());
        when(service.searchWardrobeItems(eq("managed:instance-a:wechat-user"), any(WardrobeSearchCriteria.class), eq(5)))
                .thenReturn(List.of(item));
        when(service.primaryWardrobeImages(eq("managed:instance-a:wechat-user"), any()))
                .thenReturn(Map.of(17L, new FashionImageAsset(701L, "img_jeans", 3, "image/jpeg")));
        when(service.addWardrobeItemWithImage(eq("managed:instance-a:wechat-user"), any(), eq("img_top_1"), eq(2)))
                .thenReturn(item);

        String profile = callback(tools, "get_fashion_profile").call("{}");
        String wardrobe = callback(tools, "search_wardrobe").call("""
                {"categoryCode":"牛仔裤","color":"深蓝","styleTags":["简约","通勤"],"fitCode":"宽松",
                 "seasonTags":["春季","秋季"],"occasionTags":["通勤"],"material":"牛仔","limit":5,
                 "sourceScope":"PERSONAL_WARDROBE"}
                """);
        String added = callback(tools, "add_wardrobe_item").call("""
                {"categoryCode":"T恤","colorPrimary":"白色","styleTags":["简约"],
                 "seasonTags":["夏季"],"occasionTags":["通勤"],"imageAssetId":"img_top_1","imageVersion":2}
                """);

        assertThat(profile).contains("简约通勤", "300 - 800", "通勤");
        assertThat(wardrobe).contains("藏青色牛仔裤", "简约", "wardrobeItemId=17",
                "candidateId=17", "assetVersion=3", "sourceScope=PERSONAL_WARDROBE")
                .doesNotContain("JEANS", "#17");
        assertThat(added).contains("已加入个人衣橱", "已关联展示图").doesNotContain("img_top_1");
        verify(service).addWardrobeItemWithImage(eq("managed:instance-a:wechat-user"), any(), eq("img_top_1"), eq(2));
        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        verify(service).searchWardrobeItems(eq("managed:instance-a:wechat-user"), criteria.capture(), eq(5));
        assertThat(criteria.getValue().categoryCodes()).contains("JEANS");
        assertThat(criteria.getValue().color()).isEqualTo("NAVY");
        assertThat(criteria.getValue().styleTags()).containsExactlyInAnyOrder("MINIMAL", "COMMUTE");
        assertThat(criteria.getValue().material()).isEqualTo("DENIM");
        collector.finish();
    }

    @Test
    void refusesToWriteWhenTheToolHasNoCurrentUser() {
        FashionTools tools = new FashionTools(mock(FashionCoreService.class), new ToolArtifactCollector(), AiTraceLogger.disabled());

        assertThat(callback(tools, "add_wardrobe_item").call("{\"categoryCode\":\"T_SHIRT\"}"))
                .contains("当前会话身份不可用");
    }

    @Test
    void delegatedReadUsesPropagatedSessionIdentityWhenCollectorIsThreadLocal() {
        FashionCoreService service = mock(FashionCoreService.class);
        FashionTools tools = new FashionTools(service, new ToolArtifactCollector(), AiTraceLogger.disabled());
        WardrobeItem item = item(31L, "T_SHIRT", "黑色", List.of(), List.of(), List.of());
        when(service.searchWardrobeItems(eq("delegated-user"), any(WardrobeSearchCriteria.class), eq(5)))
                .thenReturn(List.of(item));
        when(service.primaryWardrobeImages(eq("delegated-user"), any()))
                .thenReturn(Map.of());
        AgentSessionContext.set("delegated-user", "child-test");
        try {
            assertThat(callback(tools, "search_wardrobe").call(
                    "{\"limit\":5,\"sourceScope\":\"PERSONAL_WARDROBE\"}"))
                    .contains("wardrobeItemId=31");
        } finally {
            AgentSessionContext.clear();
        }
    }

    @Test
    void appliesAUserFollowUpCorrectionToThePreviousWardrobeFilter() {
        FashionCoreService service = mock(FashionCoreService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("wardrobe-refinement");
        FashionTools tools = new FashionTools(service, collector, AiTraceLogger.disabled(),
                new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new FashionSearchContextStore(), new FashionQueryRefinementService());
        when(service.searchWardrobeItems(eq("wardrobe-refinement"), any(WardrobeSearchCriteria.class), eq(5)))
                .thenReturn(List.of());

        callback(tools, "search_wardrobe").call(
                "{\"categoryCode\":\"裤子\",\"limit\":5,\"sourceScope\":\"PERSONAL_WARDROBE\"}");
        callback(tools, "search_wardrobe").call(
                "{\"query\":\"换成黑色\",\"limit\":5,\"sourceScope\":\"PERSONAL_WARDROBE\"}");

        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        verify(service, org.mockito.Mockito.times(2))
                .searchWardrobeItems(eq("wardrobe-refinement"), criteria.capture(), eq(5));
        assertThat(criteria.getAllValues().get(1).categoryCodes())
                .contains("JEANS", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS")
                .doesNotContain("SHORTS", "DENIM_SHORTS", "SKIRT");
        assertThat(criteria.getAllValues().get(1).color()).isEqualTo("BLACK");
        collector.finish();
    }

    @Test
    void freshSearchDoesNotInheritThePreviousWardrobeFilter() {
        FashionCoreService service = mock(FashionCoreService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("fresh-wardrobe-search");
        FashionSearchContextStore contexts = new FashionSearchContextStore();
        FashionTools tools = new FashionTools(service, collector, AiTraceLogger.disabled(),
                new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                contexts, new FashionQueryRefinementService());
        when(service.searchWardrobeItems(eq("fresh-wardrobe-search"), any(WardrobeSearchCriteria.class), eq(12)))
                .thenReturn(List.of());

        callback(tools, "search_wardrobe").call(
                "{\"categoryCode\":\"裤子\",\"color\":\"白色\",\"limit\":5,\"sourceScope\":\"PERSONAL_WARDROBE\"}");
        callback(tools, "search_wardrobe").call(
                "{\"query\":\"找适合周末通勤的完整穿搭，排除白色上衣\",\"limit\":12,"
                        + "\"sourceScope\":\"PERSONAL_WARDROBE\",\"freshSearch\":true}");

        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        verify(service, org.mockito.Mockito.times(2))
                .searchWardrobeItems(eq("fresh-wardrobe-search"), criteria.capture(), anyInt());
        WardrobeSearchCriteria fresh = criteria.getAllValues().get(1);
        assertThat(fresh.categoryCodes()).doesNotContain("JEANS", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS");
        assertThat(fresh.color()).isNotEqualTo("WHITE");
        assertThat(fresh.excludedColors()).contains("WHITE");
        collector.finish();
    }

    @Test
    void parsesNaturalLanguageConstraintsOnTheFirstWardrobeSearch() {
        FashionCoreService service = mock(FashionCoreService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("natural-language-wardrobe");
        FashionTools tools = new FashionTools(service, collector, AiTraceLogger.disabled(),
                new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new FashionSearchContextStore(), new FashionQueryRefinementService());
        when(service.searchWardrobeItems(eq("natural-language-wardrobe"), any(WardrobeSearchCriteria.class), eq(5)))
                .thenReturn(List.of());

        callback(tools, "search_wardrobe").call("""
                {"query":"找适合通勤的黑色宽松针织上衣","color":"BLACK","limit":5,"sourceScope":"PERSONAL_WARDROBE"}
                """);

        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        verify(service).searchWardrobeItems(eq("natural-language-wardrobe"), criteria.capture(), eq(5));
        assertThat(criteria.getValue().categoryCodes()).contains("KNIT_TOP");
        assertThat(criteria.getValue().color()).isEqualTo("BLACK");
        assertThat(criteria.getValue().styleTags()).doesNotContain("COMMUTER");
        assertThat(criteria.getValue().occasionTags()).contains("COMMUTE");
        assertThat(criteria.getValue().fitCode()).isEqualTo("RELAXED");
        assertThat(criteria.getValue().material()).isEqualTo("KNIT");
        collector.finish();
    }

    @Test
    void exactNamedWardrobeItemWinsOverAnInferredNarrowCategoryFilter() {
        FashionCoreService service = mock(FashionCoreService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("exact-name-user");
        FashionTools tools = new FashionTools(service, collector, AiTraceLogger.disabled());
        WardrobeItem namedPolo = new WardrobeItem(79L, 9L, "instance-a", "灰色格纹Polo衫", "TOP", "T_SHIRT",
                "GRAY", List.of(), List.of(), "RELAXED", "CHECKED", List.of("SUMMER"), List.of("COMMUTE"),
                "COTTON", "ACTIVE", "READY", 1, BigDecimal.ONE, "USER_CONFIRMED", "", "1.0.0", "{}",
                Instant.now(), Instant.now());
        when(service.activeWardrobeItems(eq("exact-name-user"), eq(1000))).thenReturn(List.of(namedPolo));

        String result = callback(tools, "search_wardrobe").call("""
                {"categoryCode":"POLO_SHIRT","color":"灰色","patternCode":"格纹","query":"灰色格纹Polo衫",
                 "limit":5,"sourceScope":"PERSONAL_WARDROBE"}
                """);

        assertThat(result).contains("灰色格纹Polo衫", "wardrobeItemId=79");
        verify(service, org.mockito.Mockito.never())
                .searchWardrobeItems(eq("exact-name-user"), any(WardrobeSearchCriteria.class), eq(5));
        collector.finish();
    }

    private static WardrobeItem item(long id, String category, String color, List<String> styles, List<String> seasons, List<String> occasions) {
        return new WardrobeItem(id, 9L, "instance-a", category, color, List.of(), styles, "", "", seasons, occasions,
                "", "ACTIVE", "PENDING", 0, null, "USER_CONFIRMED", "", Instant.now(), Instant.now());
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
