package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionQueryRefinementServiceTest {
    private final FashionQueryRefinementService service = new FashionQueryRefinementService();

    @Test
    void doesNotBindACommandNegationToAnEarlierColor() {
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE,
                "黑色裤子，不要推荐和修改数据",
                "黑色裤子，不要推荐和修改数据",
                "", "BLACK", List.of(), "", "", List.of(), List.of(), "", 8);

        FashionSearchContext result = service.merge(null, requested);

        assertThat(result.color()).isEqualTo("BLACK");
        assertThat(result.exclusions().colors()).doesNotContain("BLACK");
    }

    @Test
    void changesPantsFamilyWithoutDroppingThePreviousColorAndStyle() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of("CASUAL"), "RELAXED", "", List.of("SUMMER"), List.of("DAILY"), "", 6);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "不是短裤，是长裤", "不是短裤，是长裤", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.categoryCode()).isEqualTo("PANTS");
        assertThat(result.color()).isEqualTo("BLACK");
        assertThat(result.styleTags()).containsExactly("CASUAL");
        assertThat(result.fitCode()).isEqualTo("RELAXED");
        assertThat(result.limit()).isEqualTo(6);
    }

    @Test
    void switchesOnlyTheSourceWhenTheUserSaysOnlyExternal() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "", "", List.of(), List.of(), "", 6);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "只看外部", "只看外部", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.scope()).isEqualTo(FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(result.categoryCode()).isEqualTo("PANTS");
        assertThat(result.color()).isEqualTo("BLACK");
    }

    @Test
    void doesNotMergeAnOrdinaryNewRequest() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "", "", List.of(), List.of(), "", 6);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "白色衬衫", "白色衬衫", "SHIRT", "WHITE",
                List.of(), "", "", List.of(), List.of(), "", 4);

        assertThat(service.merge(previous, requested)).isSameAs(requested);
    }

    @Test
    void freshRecommendationDoesNotInheritAStalePositiveConstraint() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "白色裤子", "白色裤子", "PANTS", "WHITE",
                List.of(), "RELAXED", "", List.of(), List.of(), "", 8);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE,
                "从我的衣橱里重新找三套通勤穿搭，排除白色上衣",
                "从我的衣橱里重新找三套通勤穿搭，排除白色上衣",
                "", "", List.of(), "", "", List.of(), List.of(), "", 3);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.color()).isNotEqualTo("WHITE");
        assertThat(result.exclusions().colors()).contains("WHITE");
        assertThat(result.categoryCode()).isEqualTo("TOP");
    }

    @Test
    void enrichesFirstNaturalLanguageRequestWithoutWideningItToAllItems() {
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE,
                "找适合通勤的黑色宽松针织上衣",
                "找适合通勤的黑色宽松针织上衣",
                "", "BLACK", List.of(), "", "", List.of(), List.of(), "", 8);

        FashionSearchContext result = service.merge(null, requested);

        assertThat(result.categoryCode()).isEqualTo("KNIT_TOP");
        assertThat(result.color()).isEqualTo("BLACK");
        assertThat(result.styleTags()).doesNotContain("COMMUTER");
        assertThat(result.occasionTags()).contains("COMMUTE");
        assertThat(result.fitCode()).isEqualTo("RELAXED");
        assertThat(result.material()).isEqualTo("KNIT");
    }

    @Test
    void keepsRefinementStateIsolatedByUser() {
        FashionSearchContextStore store = new FashionSearchContextStore();
        FashionSearchContext context = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "", "", List.of(), List.of(), "", 6);

        store.remember("user-a", context);

        assertThat(store.last("user-a")).contains(context);
        assertThat(store.last("user-b")).isEmpty();
    }

    @Test
    void turnsNegativeNaturalLanguageIntoStructuredExclusions() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "下装", "下装", "BOTTOM", "",
                List.of(), "", "", List.of(), List.of(), "", 8);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "不要牛仔和黑色，也不要短裤", "不要牛仔和黑色，也不要短裤", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.exclusions().categoryCodes()).contains("JEANS", "DENIM_SHORTS", "SHORTS");
        assertThat(result.exclusions().colors()).contains("BLACK");
        assertThat(result.exclusions().materials()).contains("DENIM");
        assertThat(result.categoryCode()).isEqualTo("BOTTOM");
    }

    @Test
    void carriesHoodieAndTaperedRefinementsIntoTheNextStructuredQuery() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "上衣", "上衣", "TOP", "", List.of(),
                "", "", List.of(), List.of(), "", 5);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "改成黑色连帽卫衣和窄脚裤", "改成黑色连帽卫衣和窄脚裤",
                "", "", List.of(), "", "", List.of(), List.of(), "", 0);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.categoryCode()).isEqualTo("HOODIE");
        assertThat(result.color()).isEqualTo("BLACK");
        assertThat(result.fitCode()).isEqualTo("TAPERED");
    }

    @Test
    void doesNotTreatABareApprovalAsPermissionToRelaxSearch() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "RELAXED", "", List.of(), List.of(), "", 6);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "可以", "可以", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        assertThat(service.merge(previous, requested).allowedRelaxations()).isEmpty();
    }

    @Test
    void recordsOnlyTheDimensionsTheUserExplicitlyAllows() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "黑色宽松裤子", "黑色宽松裤子", "PANTS", "BLACK",
                List.of(), "RELAXED", "", List.of(), List.of(), "", 6);
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "颜色可以相近，版型不要放宽", "颜色可以相近，版型不要放宽", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        FashionSearchContext result = service.merge(previous, requested);

        assertThat(result.allowedRelaxations()).containsExactly(FashionSearchRelaxations.COLOR_TONE);
    }

    @Test
    void clearsRelaxationPermissionWhenTheSourceChanges() {
        FashionSearchContext previous = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "", "", List.of(), List.of(), "", 6)
                .withAllowedRelaxations(java.util.Set.of(FashionSearchRelaxations.COLOR_TONE));
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "只看外部", "只看外部", "", "",
                List.of(), "", "", List.of(), List.of(), "", 0);

        assertThat(service.merge(previous, requested).allowedRelaxations()).isEmpty();
    }
}
