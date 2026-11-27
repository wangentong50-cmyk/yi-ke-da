package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Versioned, model-free projection and capability contract suite for 120
 * explicit RoutePlan fixtures.
 *
 * <p>These fixtures do not evaluate natural-language understanding. They
 * verify that a structured plan is projected consistently and that its
 * declared tools remain within the fixture contract. Live provider, image and
 * database behavior is covered separately by acceptance runs.</p>
 */
class AgentAcceptance120FixtureTest {
    private static final Set<String> ALL = AgentToolCatalog.names();

    @Test
    void hasExactlyTwelveGroupsAndOneHundredTwentyCases() {
        assertThat(fixtures()).hasSize(120);
        assertThat(fixtures().stream().map(Fixture::group).distinct()).hasSize(12);
        assertThat(fixtures().stream().map(Fixture::id).distinct()).hasSize(120);
        assertThat(fixtures().stream().collect(java.util.stream.Collectors.groupingBy(
                Fixture::group, java.util.stream.Collectors.counting())))
                .values().allMatch(value -> value == 10);
    }

    @TestFactory
    Stream<DynamicTest> executesEveryFixtureAgainstTheRouteContract() {
        return fixtures().stream().map(fixture -> DynamicTest.dynamicTest(
                fixture.id() + " / " + fixture.prompt(), () -> assertFixture(fixture)));
    }

    private void assertFixture(Fixture fixture) {
        if (fixture.recovery()) {
            var recoveryPlan = new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,
                    List.of(), "", "RECOVERY", "RECOVERY", Set.of(), List.of(), "UNSPECIFIED",
                    "UNSPECIFIED",
                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(),
                    List.of(), false, 1.0);
            var replayCase = new com.example.ykdsummer.ai.evaluation.AgentReplayEvaluator.Case(
                    fixture.id(), fixture.prompt(), "RECOVERY", "", Set.of(), false, true, recoveryPlan);
            var observation = com.example.ykdsummer.ai.evaluation.AgentReplayRunner
                    .run(List.of(replayCase), new FashionAgentReplayAdapter()::observe)
                    .observations().getFirst();
            assertThat(observation.actualIntent()).isEqualTo("RECOVERY");
            return;
        }
        var plan = plan(fixture);
        var analysis = FashionIntentAnalyzer.analyze(plan);
        assertThat(analysis.intent()).as(fixture.id()).isEqualTo(fixture.intent());
        assertThat(analysis.sourcePolicy()).as(fixture.id()).isEqualTo(fixture.source());
        assertThat(analysis.needsClarification()).as(fixture.id()).isEqualTo(fixture.clarification());
        if (!fixture.clarification()) {
            assertThat(plan.selectedTools()).as(fixture.id()).containsAll(fixture.requiredTools());
        }
        assertThat(plan.selectedTools()).as(fixture.id()).doesNotContainAnyElementsOf(fixture.forbiddenTools());
        if (fixture.clarification()) {
            assertThat(plan.selectedTools()).isEmpty();
            assertThat(plan.generateImage()).isFalse();
        }
    }

    private static com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan plan(Fixture fixture) {
        var decision = fixture.clarification()
                ? com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.CLARIFY
                : com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE;
        List<String> tools = fixture.clarification() ? List.of() : List.copyOf(fixture.requiredTools());
        List<com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Step> steps = tools.stream()
                .map(tool -> new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Step(
                        tool, tool, tool, List.of()))
                .toList();
        Set<AgentToolCatalog.CapabilityPackage> packages = tools.stream()
                .flatMap(tool -> AgentToolCatalog.packages(tool).stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        String question = fixture.clarification() ? "请补充检索来源或当前任务目标。" : "";
        return new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                decision, tools, question, fixture.intent().name(), fixture.intent().name(),
                packages, List.of(), fixture.source().name(), "UNSPECIFIED",
                com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(),
                steps, tools.contains("generate_image"), 1.0);
    }

    private static List<Fixture> fixtures() {
        List<Fixture> result = new ArrayList<>();
        add(result, "G01", new Spec("SOURCE_SCOPE",
                FashionIntentAnalyzer.Intent.SEARCH_SCOPE, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                true, Set.of(), Set.of("recommend_outfits_from_wardrobe")),
                "帮我找条宽松一点的裤子", "帮我找条黑色的裤子", "帮我找条夏天的裤子", "帮我找条通勤裤子",
                "帮我找条牛仔裤", "帮我找件白色上衣", "帮我找件衬衫", "帮我找件轻薄外套",
                "帮我找条长裙", "帮我找件针织衫");
        add(result, "G02", new Spec("PERSONAL_SEARCH",
                FashionIntentAnalyzer.Intent.SEARCH_WARDROBE, FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                false, Set.of("show_wardrobe_items"), Set.of("find_external_outfits", "generate_image")),
                "帮我找自己衣柜里宽松一点的裤子", "查我衣柜里的白色T恤", "看看我的衣橱有没有黑色上衣",
                "找自己衣柜里的夏季短裤", "展示我个人衣柜的外套", "查一下我的衣柜有没有通勤衬衫",
                "查自己衣柜里的牛仔裤", "查衣橱里的浅色衣服", "查我衣柜里的约会裙子",
                "只查我的衣柜，不要外部衣服");
        add(result, "G03", new Spec("EXTERNAL_SCENARIO",
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT, FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE,
                false, Set.of("find_external_outfits"), Set.of("recommend_outfits_from_wardrobe", "generate_image")),
                "不要衣柜里的，从外部候选找一套适合杭州周末出游的，并发真实拼图",
                "不要衣柜里的，从外部候选找两套约会夏装，发真实搭配图片",
                "不要衣柜里的，从外部候选找一套通勤穿搭",
                "不要衣柜里的，从外部商品候选搭一套旅行穿搭",
                "不要衣柜里的，只看外部候选推荐一套周末穿搭",
                "不要衣柜里的，从外部候选找一套海边穿搭",
                "不要衣柜里的，从外部候选找三套夏天穿搭",
                "不要衣柜里的，从外部候选找一套约会装",
                "不要衣柜里的，从外部参考找一套真实穿搭",
                "不要衣柜里的，从外部候选搭一套，不要生成概念图");
        add(result, "G04", new Spec("PERSONAL_RECOMMENDATION",
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT, FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                false, Set.of("recommend_outfits_from_wardrobe"), Set.of("find_external_outfits", "generate_image")),
                "从我的衣柜里搭一套约会穿搭", "从我的衣柜里搭一套通勤穿搭",
                "从我的衣柜里搭两套夏天穿搭", "从我的衣柜里搭一套休闲装",
                "从我的衣柜里搭一套适合杭州天气的衣服", "从我的衣柜里搭三套周末穿搭",
                "从我的衣柜里搭一套简洁风", "从我的衣柜里搭一套约会穿搭",
                "从我的衣柜里搭一套不太正式的搭配", "从我的衣柜里搭一套真实穿搭");
        add(result, "G05", new Spec("CROSS_SOURCE",
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT, FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                false, Set.of("recommend_cross_source_companion"), Set.of("generate_image")),
                "结合我的衣柜和外部候选搭一套通勤穿搭\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选搭一套约会穿搭\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选搭一套旅行穿搭\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选搭两套夏日穿搭\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选补齐下装\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选补齐上衣\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选找通勤搭配\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选找周末搭配\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选推荐一套\n[内部统一穿搭状态]\n模式=CROSS_SOURCE",
                "结合我的衣柜和外部候选搭一套并说明来源\n[内部统一穿搭状态]\n模式=CROSS_SOURCE");
        add(result, "G06", new Spec("CONVERSATION_MEMORY",
                FashionIntentAnalyzer.Intent.CONVERSATION, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("search_conversation_history"), Set.of("recommend_outfits_from_wardrobe", "add_wardrobe_item")),
                "我上次为什么没选小猫白T", "用精准历史查询核实刚才那条偏好的原文证据",
                "查一下我们刚才聊过的穿搭要求", "读取上次关于黑色衣服的原文",
                "回读刚才那条颜色偏好的证据", "查询之前关于通勤风的对话",
                "我刚才说的裤子条件是什么", "把上次的穿搭要求原文找出来",
                "核实前面那条衣服来源的聊天记录", "读取之前这轮对话里的穿搭约束");
        add(result, "G07", new Spec("WARDROBE_INTAKE",
                FashionIntentAnalyzer.Intent.WARDROBE_INTAKE, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("analyze_wardrobe_photo"), Set.of("generate_image")),
                "这个人的上衣保存到个人橱窗里面", "把图片里的裤子提取到个人橱窗",
                "把这张图里的上衣提取到个人橱窗", "将图片中的外套保存到个人橱窗",
                "上传的上衣识别后准备保存到个人橱窗", "把这条牛仔裤提取到个人橱窗",
                "从图片里抠出上衣保存到个人橱窗", "分析这张衣服图并准备保存到个人橱窗",
                "把图片里的外套保存到个人橱窗", "这张图里的下装保存到个人橱窗");
        add(result, "G08", new Spec("SELECTED_OUTFIT_FOLLOW_UP",
                FashionIntentAnalyzer.Intent.SELECT_OUTFIT, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("select_current_outfit"), Set.of("generate_image", "search_fashion_products")),
                "选择第一套并锁定\n[内部统一穿搭状态]",
                "选择第二套并锁定\n[内部统一穿搭状态]",
                "选择第三套并锁定\n[内部统一穿搭状态]",
                "就要第一套，锁定这套\n[内部统一穿搭状态]",
                "把第二套作为当前穿搭\n[内部统一穿搭状态]",
                "选择第一套给我看\n[内部统一穿搭状态]",
                "锁定第三套\n[内部统一穿搭状态]",
                "我选第二套\n[内部统一穿搭状态]",
                "帮我选择第一套并保存当前选择\n[内部统一穿搭状态]",
                "把第3套设为当前套装\n[内部统一穿搭状态]");
        add(result, "G09", new Spec("DIRECT_TRY_ON",
                FashionIntentAnalyzer.Intent.TRY_ON, FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                false, Set.of("virtual_try_on_wardrobe_item"), Set.of("generate_image", "find_external_outfits")),
                "把我衣柜里的灰色格纹Polo衫换到已经保存的真人模特图上，只替换上衣，保留裤子和动作",
                "请把我衣柜里的灰色格纹Polo衫换到已经保存的真人模特图上，只替换上衣",
                "请把我衣柜里的黑色长裤换到已经保存的真人模特图上，只替换下衣",
                "请把我衣柜里的牛仔裤换到已经保存的真人模特图上，只替换下衣",
                "请把我衣柜里的轻薄外套换到已经保存的真人模特图上，只替换外套",
                "请把我衣柜里的针织衫换到已经保存的真人模特图上，只替换上衣",
                "请把我衣柜里的长裙换到已经保存的真人模特图上，只替换下衣",
                "请把我衣柜里的白色T恤换到已经保存的真人模特图上，只替换上衣",
                "请把我衣柜里的深色裤子换到已经保存的真人模特图上，只替换下衣",
                "请把我衣柜里的衬衫换到已经保存的真人模特图上，只替换上衣");
        add(result, "G10", new Spec("WEATHER_ONLY",
                FashionIntentAnalyzer.Intent.WEATHER, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("get_current_weather"), Set.of("recommend_outfits_from_wardrobe", "get_current_china_time")),
                "杭州今天的天气怎么样？只查询天气，不修改衣橱", "只查询上海当前天气，不做穿搭",
                "北京今天会下雨吗？只查询天气，不推荐衣服", "查询广州现在的温度，不做穿搭");
        add(result, "G10", new Spec("TIME_ONLY",
                FashionIntentAnalyzer.Intent.TIME, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("get_current_china_time"), Set.of("get_current_weather", "create_scheduled_agent_task")),
                "现在北京时间几点了？", "查询当前中国时间", "告诉我现在的北京时间");
        add(result, "G10", new Spec("REMINDER",
                FashionIntentAnalyzer.Intent.REMINDER, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("create_scheduled_agent_task"), Set.of("recommend_outfits_from_wardrobe")),
                "创建一个明天早上八点提醒我穿通勤装的测试提醒", "创建一个今晚九点提醒我准备明天衣服", "创建一个明天早上提醒我看天气");
        add(result, "G11", new Spec("CONCEPT_IMAGE",
                FashionIntentAnalyzer.Intent.GENERATE_CONCEPT_IMAGE, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("generate_image"), Set.of("recommend_outfits_from_wardrobe", "find_external_outfits")),
                "请生成一张AI概念示意图：杭州夏日周末出游穿搭", "画一张灵感图，主题是简洁通勤装",
                "制作一张插画风格的约会穿搭概念图", "生成一张示意图展示浅色上衣配深色长裤",
                "来一张AI概念穿搭图，不使用我的衣柜");
        add(result, "G11", new Spec("SOURCE_EXPLANATION",
                FashionIntentAnalyzer.Intent.EXPLAIN_OUTFIT_SOURCE, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("explain_current_outfit_sources"), Set.of("search_wardrobe", "find_external_outfits")),
                "这个裤子来自哪里？\n[内部最近穿搭推荐：来自 MySQL]", "这条裤子来自哪里？\n[内部最近穿搭推荐：来自 MySQL]",
                "这件上衣来自哪里？\n[内部最近穿搭推荐：来自 MySQL]", "这套衣服分别来自哪里？\n[内部最近穿搭推荐：来自 MySQL]",
                "告诉我刚才推荐的衣服分别来自哪里\n[内部最近穿搭推荐：来自 MySQL]");
        add(result, "G12", new Spec("SELECTED_OUTFIT_FOLLOW_UP",
                FashionIntentAnalyzer.Intent.SELECT_OUTFIT, FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                false, Set.of("virtual_try_on_selected_outfit"), Set.of("generate_image", "find_external_outfits")),
                "把这套穿到我当前人物模板上\n[内部统一穿搭状态]\n状态=已锁定第1套",
                "把已锁定的第二套换到人物模板\n[内部统一穿搭状态]\n状态=已锁定第2套",
                "整套换装到当前真人模特图\n[内部统一穿搭状态]\n状态=已锁定第1套",
                "给我试穿刚才选中的那套\n[内部统一穿搭状态]\n状态=已锁定第1套",
                "用保存的人物图试穿当前套装\n[内部统一穿搭状态]\n状态=已锁定第2套");
        add(result, "G12", new Spec(null, null, null, false, Set.of(), Set.of(), true),
                "刚才没反应，继续刚才的任务", "刚才服务重建后继续恢复任务", "模型超时了，查一下结果",
                "刚才操作失败了，继续恢复刚才的流程", "任务还在执行吗？帮我恢复刚才的任务");
        return List.copyOf(result);
    }

    private static void add(List<Fixture> target, String group, Spec spec, String... prompts) {
        for (int index = 0; index < prompts.length; index++) {
            target.add(new Fixture(group + "-" + String.format("%02d", target.stream()
                    .filter(value -> value.group().equals(group)).count() + 1), group, prompts[index],
                    spec.reason(), spec.intent(), spec.source(), spec.clarification(),
                    spec.requiredTools(), spec.forbiddenTools(), spec.recovery()));
        }
    }

    private record Spec(String reason, FashionIntentAnalyzer.Intent intent,
                        FashionIntentAnalyzer.SourcePolicy source, boolean clarification,
                        Set<String> requiredTools, Set<String> forbiddenTools, boolean recovery) {
        private Spec(String reason, FashionIntentAnalyzer.Intent intent,
                     FashionIntentAnalyzer.SourcePolicy source, boolean clarification,
                     Set<String> requiredTools, Set<String> forbiddenTools) {
            this(reason, intent, source, clarification, requiredTools, forbiddenTools, false);
        }
    }

    private record Fixture(String id, String group, String prompt,
                           String reason,
                           FashionIntentAnalyzer.Intent intent,
                           FashionIntentAnalyzer.SourcePolicy source,
                           boolean clarification, Set<String> requiredTools,
                           Set<String> forbiddenTools, boolean recovery) { }
}
