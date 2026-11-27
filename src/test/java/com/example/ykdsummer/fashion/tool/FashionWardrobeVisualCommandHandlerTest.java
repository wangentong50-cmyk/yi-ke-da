package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionWardrobeVisualCommandHandlerTest {

    @Test
    void directlyPreparesImagesForAnExplicitCurrentWardrobePictureRequest() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        when(previews.prepareWardrobeDisplay(eq("wechat-user"), any(WardrobeSearchCriteria.class), eq(20), eq(false)))
                .thenReturn(new FashionVisualPreviewTools.WardrobeDisplay("已发衣橱展示图。",
                        List.of(AiArtifact.image(new byte[]{1}, "第1页", "", 0))));
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        var answer = handler.handle("wechat-user", "查看我目前的衣橱图片").orElseThrow();

        assertThat(answer.text()).isEqualTo("已发衣橱展示图。");
        assertThat(answer.artifacts()).singleElement();
        verify(previews).prepareWardrobeDisplay(eq("wechat-user"), any(WardrobeSearchCriteria.class), eq(20), eq(false));
    }

    @Test
    void leavesTextOnlyWardrobeQueriesToTheAgent() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user", "我衣橱里有哪些衣服")).isEmpty();
    }

    @Test
    void leavesExternalOutfitBoardRequestsToTheAgent() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user",
                "不要我的衣柜，找外部候选，帮我搭一套适合夏天出游的衣服，先给我看真实拼图。"))
                .isEmpty();
    }

    @Test
    void leavesFilteredWardrobeImageRequestsToTheAgent() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user", "从我衣柜里找一条裤子，给我看图片"))
                .isEmpty();
        assertThat(handler.handle("wechat-user", "用我衣柜里的衣服搭一套，先看拼图"))
                .isEmpty();
    }

    @Test
    void leavesNaturalMultiOutfitRequestsToTheAgent() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user",
                "我想去杭州玩，帮我从我的衣柜里搭三套适合夏天的衣服，先把真实衣服图片发给我"))
                .isEmpty();
    }

    @Test
    void recognizesAShortDisplayFollowUpAfterWardrobeContext() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        when(previews.prepareWardrobeDisplay(eq("wechat-user"), any(WardrobeSearchCriteria.class), eq(20), eq(false)))
                .thenReturn(new FashionVisualPreviewTools.WardrobeDisplay("已发衣橱展示图。", List.of()));
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user", "帮我展示下", List.of(
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "目前你的衣橱里有 1 件衣服。"))))
                .isPresent();
        assertThat(handler.handle("wechat-user", "帮我展示下", List.of())).isEmpty();
    }

    @Test
    void routesNaturalReferenceToTheCurrentRecommendationInsteadOfTheDefaultWardrobePage() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        when(previews.prepareCurrentRecommendationDisplay("wechat-user"))
                .thenReturn(new FashionVisualPreviewTools.WardrobeDisplay(
                        "已按固定推荐记录发图。", List.of(AiArtifact.image(new byte[]{9}, "推荐单品", "asset", 1))));
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        var answer = handler.handle("wechat-user", "把刚才推荐的上衣和裤子原图发我看看").orElseThrow();

        assertThat(answer.text()).isEqualTo("已按固定推荐记录发图。");
        assertThat(answer.artifacts()).singleElement();
        verify(previews).prepareCurrentRecommendationDisplay("wechat-user");
    }

    @Test
    void keepsFreshRecommendationWithGarmentConstraintsOnTheAgentRoute() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user",
                "用我衣柜里现有的衣服搭一套休闲日常穿搭，优先选白色上衣和牛仔裤，先给我一套清晰的推荐，不要换衣"))
                .isEmpty();
    }

    @Test
    void doesNotReplayPinnedRecommendationWhenFreshSearchNegatesPreviousRecommendation() {
        FashionVisualPreviewTools previews = mock(FashionVisualPreviewTools.class);
        FashionWardrobeVisualCommandHandler handler = new FashionWardrobeVisualCommandHandler(previews);

        assertThat(handler.handle("wechat-user",
                "请从我的个人衣橱里帮我规划一套今天白天出门的穿搭，结合当前天气和通勤场景，"
                        + "精准检索我的衣服，不要使用外部商品或之前的推荐；先给我3套候选，暂时不要生成换装图"))
                .isEmpty();
    }
}
