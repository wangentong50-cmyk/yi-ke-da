package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.AiFile;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.fashion.application.FashionAgentWorkflowContextProvider;
import com.example.ykdsummer.fashion.tool.FashionWardrobeVisualCommandHandler;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiChatServiceTest {
    private static List<AiArtifact> photoCandidatePage(String page) {
        return java.util.stream.IntStream.rangeClosed(1,6).mapToObj(i->AiArtifact.selectableImage(
            optionPng(page,i),"裤子"+i,"asset-"+page+i,1,i,
            AiArtifact.SelectionAction.temporaryExternalCandidate(page,page+i,i))).toList();
    }
    private static byte[] optionPng(String page,int rank) {
        var image=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,(page.hashCode()<<8)^rank);
        try(var bytes=new java.io.ByteArrayOutputStream()) {
            javax.imageio.ImageIO.write(image,"png",bytes);return bytes.toByteArray();
        }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
    }
    private static LlmToolRoutePlanner.Plan candidatePlan(String action,String source,String tool) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of(tool),"","SEARCH_EXTERNAL_CANDIDATES",
            action,java.util.Set.of(),List.of(),source,"BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,.95);
    }
    @Test void observedPhotoReplacementDiscoveryReturnsSixCandidatesWithoutASecondSearch()throws Exception {
        int[] calls={0};var images=photoCandidatePage("first");
        LlmGateway gateway=(history,prompt,pixels,files)->{
            calls[0]++;return new LlmGateway.ModelReply("已找到6件下装，选一件继续。","test",images,AiModelUsage.unknown(),"test",
                List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),
                candidatePlan("REPLACE_GARMENT","TEMPORARY_IMAGE","search_temporary_garment_candidates"));
        };
        var result=new AiChatService(new AiProperties(),gateway).answerRich("user","保留照片上衣，推荐下装",List.of(),List.of());
        assertThat(calls[0]).isEqualTo(1);assertThat(result.artifacts()).hasSize(6);
        assertThat(result.text()).isEqualTo("已找到6件下装，选一件继续。");
        var view=com.example.ykdsummer.localchat.LocalChatController.view(new com.example.ykdsummer.bot.service.ILinkReply.ImageBatch(
            result.artifacts().stream().map(AiArtifact::bytes).toList(),result.text(),
            result.artifacts().stream().map(AiArtifact::description).toList(),
            result.artifacts().stream().map(AiArtifact::selectionRank).toList(),
            result.artifacts().stream().map(AiArtifact::selectionAction).toList()));
        var json=new com.fasterxml.jackson.databind.ObjectMapper();var wire=json.readTree(json.writeValueAsBytes(view));
        assertThat(wire.path("attachments")).hasSize(6);
        assertThat(wire.path("text").asText()).isEqualTo(result.text());
        assertThat(wire.path("attachments")).allSatisfy(a->assertThat(a.path("selectionAction").path("selectionSessionId").asText()).isEqualTo("first"));
    }
    @Test void realEvidenceRepairReplacesTheOldCandidatePageInsteadOfAppendingSixMore()throws Exception {
        var board=AiArtifact.image(new byte[]{90},"搭配板","board",1);
        var plan=candidatePlan("SEARCH_EXTERNAL_CANDIDATES","EXTERNAL_CANDIDATE","search_temporary_garment_candidates");
        String text="这6件符合要求。\n选一件继续。";
        String serialized=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(text);

        int[] guardedCalls={0};
        var first=new ArrayList<>(photoCandidatePage("old"));first.add(board);
        LlmGateway alreadyImaged=(history,prompt,pixels,files)->{
            ++guardedCalls[0];
            return new LlmGateway.ModelReply("已找到6件候选","test",first,AiModelUsage.unknown(),"test",
                List.of(ToolExecutionEvidence.retrievalCompleted("search_fashion_references","PUBLIC_REFERENCE",6)),plan);
        };
        var blocked=new AiChatService(new AiProperties(),alreadyImaged).answerRich("user","从服饰库找裤子",List.of(),List.of());
        assertThat(guardedCalls[0]).isEqualTo(1);assertThat(blocked.artifacts()).isEmpty();

        int[] calls={0};
        var repairedArtifacts=new ArrayList<>(photoCandidatePage("new"));repairedArtifacts.add(board);
        LlmGateway gateway=(history,prompt,pixels,files)->++calls[0]==1
            ?new LlmGateway.ModelReply("已找到6件候选","test",List.of(),AiModelUsage.unknown(),"test",
                List.of(ToolExecutionEvidence.retrievalCompleted("search_fashion_references","PUBLIC_REFERENCE",6)),plan)
            :new LlmGateway.ModelReply(serialized,"test",repairedArtifacts,AiModelUsage.unknown(),"test",
                List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),plan);
        var result=new AiChatService(new AiProperties(),gateway).answerRich("user","从服饰库找裤子",List.of(),List.of());
        assertThat(calls[0]).isEqualTo(2);assertThat(result.artifacts()).hasSize(7).contains(board);
        assertThat(result.artifacts().stream().filter(a->a.selectionRank()>0)).hasSize(6)
            .allSatisfy(a->assertThat(a.selectionAction().selectionSessionId()).isEqualTo("new"));
        assertThat(result.toolEvidence()).singleElement().satisfies(e->assertThat(e.state()).isEqualTo("EXTERNAL_CANDIDATE"));
        assertThat(result.text()).isEqualTo(text).doesNotContain("\\n");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={1,2})
    void decodesEntireSerializedToolStringsBeforeDisplay(int layers)throws Exception {
        String expected="先看看这6件。\n颜色：浅灰色，路径 C:\\new，图案 \\\"A\\\"。";
        String encoded=expected;var json=new com.fasterxml.jackson.databind.ObjectMapper();
        for(int i=0;i<layers;i++)encoded=json.writeValueAsString(encoded);
        String output=encoded;
        LlmGateway gateway=(history,prompt,pixels,files)->new LlmGateway.ModelReply(output,"test",photoCandidatePage("page"),
            AiModelUsage.unknown(),"test",List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),
            candidatePlan("SEARCH_EXTERNAL_CANDIDATES","TEMPORARY_IMAGE","search_temporary_garment_candidates"));
        assertThat(new AiChatService(new AiProperties(),gateway).answerRich("user","找裤子",List.of(),List.of()).text()).isEqualTo(expected);
    }
    @Test void preservesOrdinaryEscapesAndUnprovenQuotedReplies() {
        LlmGateway gateway=(history,prompt,pixels,files)->new LlmGateway.ModelReply("\"保留这些字符 \\n\"","test");
        assertThat(new AiChatService(new AiProperties(),gateway).answer("user","复述这句话",List.of())).isEqualTo("\"保留这些字符 \\n\"");
    }

    @Test
    void invalidExplanationCannotInventACompletedTaskOrRepeatTheSelection() {
        int[] calls = {0};
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("select_temporary_garment_candidate"), "", "SELECT_OPTION", "SELECT_OPTION",
                java.util.Set.of(), List.of(), "UNSPECIFIED", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), false, 0.99);
        LlmGateway gateway = (history, prompt, images, files) -> {
            calls[0]++;
            return new LlmGateway.ModelReply("选好了", "test", List.of(), AiModelUsage.unknown(), "chat-completions",
                    List.of(ToolExecutionEvidence.stateChanged("select_temporary_garment_candidate", "SUCCEEDED", 1)), plan);
        };
        var composer = mock(FashionGuideReplyComposer.class);
        when(composer.compose(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn("试穿图已生成");
        var service = new AiChatService(new AiProperties(), gateway);
        service.setGuideComposer(composer);
        assertThat(service.answer("storefront:guest:test", "第二件吧", List.of())).isEqualTo("选好了");
        assertThat(calls[0]).isEqualTo(1);
    }

    @Test
    void uploadedPhotoKeepsConversationGoalWithoutRequiringKeywordMatches() {
        RecordingGateway gateway = new RecordingGateway();
        var service = new AiChatService(new AiProperties(), gateway);
        service.answer("storefront:guest:test", "想选一件搭配我这条裤子的上衣", List.of());
        service.answerWithInternalPromptRich("storefront:guest:test", "给你看下", "给你看下",
                List.of(new AiImage("image/jpeg", new byte[]{1}, AiImage.Detail.AUTO)), List.of(), true);
        assertThat(gateway.requests.get(1).history()).extracting(ConversationMessage::text)
                .contains("想选一件搭配我这条裤子的上衣");
        assertThat(gateway.requests.get(1).prompt()).contains("新照片只更新当前视觉事实", "旧照片属性不得当成新照片属性");
        assertThat(gateway.requests.get(1).images()).hasSize(1);
    }

    @Test
    void newImageWithChangedGoalIsNotRewrittenToThePreviousGoal() {
        RecordingGateway gateway = new RecordingGateway();
        var service = new AiChatService(new AiProperties(), gateway);
        service.answer("storefront:guest:test", "想试一下刚才的搭配", List.of());
        service.answerWithInternalPromptRich("storefront:guest:test", "先不试穿，看看新照片里的裤子",
                "先不试穿，看看新照片里的裤子", List.of(new AiImage("image/jpeg", new byte[]{2}, AiImage.Detail.AUTO)),
                List.of(), true);
        assertThat(gateway.requests.get(1).prompt()).startsWith("先不试穿，看看新照片里的裤子")
                .contains("新照片只更新当前视觉事实", "旧照片属性不得当成新照片属性");
    }

    @Test
    void channelReceiptsReachPlannerInputButAreNotWrittenAsCustomerSpeech() {
        RecordingGateway gateway = new RecordingGateway();
        var service = new AiChatService(new AiProperties(), gateway);
        service.setChannelContexts(List.of(user -> "[内部门店向导会话]assetId=async-image-v2[/内部门店向导会话]"));
        service.answer("storefront:guest:test", "刚才那张效果呢", List.of());
        service.answer("storefront:guest:test", "继续", List.of());
        assertThat(gateway.requests.getFirst().prompt()).contains("async-image-v2");
        assertThat(gateway.requests.get(1).history()).extracting(ConversationMessage::text)
                .noneMatch(text -> text.contains("async-image-v2"));
    }

    @Test
    void routeFailureDoesNotEnterSuccessfulConversationHistory() {
        AiProperties properties = new AiProperties();
        List<List<ConversationMessage>> histories = new ArrayList<>();
        LlmGateway gateway = (history, prompt, images, files) -> {
            histories.add(List.copyOf(history));
            if (histories.size() == 1) {
                return new LlmGateway.ModelReply("暂时处理不了，请稍后重试", "route-planner",
                        List.of(), AiModelUsage.unknown(), "llm-tool-route-planner-fail-closed");
            }
            return new LlmGateway.ModelReply("现在可以继续", "test");
        };
        AiChatService service = new AiChatService(properties, gateway);

        assertThat(service.answer("user", "请帮我找衣服", List.of()))
                .isEqualTo("暂时处理不了，请稍后重试");
        assertThat(service.answer("user", "继续找", List.of())).isEqualTo("现在可以继续");
        assertThat(histories.get(1)).isEmpty();
    }

    @Test
    void failedEvidenceRepairDoesNotPairFailureTextWithEarlierImages() {
        AiProperties properties = new AiProperties();
        int[] calls = {0};
        LlmGateway gateway = (history, prompt, images, files) -> {
            if (++calls[0] == 1) {
                return new LlmGateway.ModelReply("已为你找到候选", "test",
                        List.of(AiArtifact.transientImage(new byte[]{1}, "候选图片")));
            }
            return new LlmGateway.ModelReply("暂时处理不了，请稍后重试", "route-planner",
                    List.of(), AiModelUsage.unknown(), "llm-tool-route-planner-fail-closed");
        };
        AiChatService service = new AiChatService(properties, gateway);

        AiChatService.AssistantAnswer answer = service.answerRich("user", "帮我找外部候选裤子", List.of(), List.of());

        // 已有图片时禁止再触发证据修复，直接拦截清空未证明图片并返回兜底回复
        assertThat(calls[0]).isEqualTo(1);
        assertThat(answer.text()).doesNotContain("暂时处理不了");
        assertThat(answer.artifacts()).isEmpty();
    }

    @Test
    void keepsHistoryPerUserAndClearOnlyAffectsThatUser() {
        AiProperties properties = new AiProperties();
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        assertThat(service.answer("user-a", "第一问", List.of())).isEqualTo("回答1");
        assertThat(service.answer("user-a", "继续问", List.of())).isEqualTo("回答2");
        assertThat(service.answer("user-b", "另一个人", List.of())).isEqualTo("回答3");

        assertThat(gateway.requests.get(0).history()).isEmpty();
        assertThat(gateway.requests.get(1).history())
                .extracting(ConversationMessage::text)
                .containsExactly("第一问", "回答1");
        assertThat(gateway.requests.get(2).history()).isEmpty();

        service.clear("user-a");
        service.answer("user-a", "清空以后", List.of());
        assertThat(gateway.requests.get(3).history()).isEmpty();
        assertThat(service.conversationCount()).isEqualTo(2);
    }

    @Test
    void suppressesTextualToolCallMarkupBeforeReturningOrRememberingTheAssistantReply() {
        AiProperties properties = new AiProperties();
        List<List<ConversationMessage>> histories = new ArrayList<>();
        int[] requests = {0};
        LlmGateway gateway = (history, prompt, images, files) -> {
            histories.add(List.copyOf(history));
            requests[0]++;
            return new LlmGateway.ModelReply(requests[0] == 1
                    ? "我查一下这个换装任务的真实状态。\n"
                    + "<invoke name=\"get_virtual_try_on_status\">"
                    + "<parameter name=\"taskId\">imgtask_123</parameter></invoke>"
                    : "正常回复", "test");
        };
        AiChatService service = new AiChatService(properties, gateway);

        assertThat(service.answer("user", "你提交任务了吗？", List.of()))
                .isEqualTo(ToolCallTextGuard.INVALID_TOOL_OUTPUT_REPLY);
        assertThat(service.answer("user", "继续", List.of())).isEqualTo("正常回复");

        assertThat(histories.get(1)).extracting(ConversationMessage::text)
                .contains("你提交任务了吗？", ToolCallTextGuard.INVALID_TOOL_OUTPUT_REPLY)
                .noneMatch(value -> value.contains("<invoke") || value.contains("<parameter"));
    }

    @Test
    void standaloneGreetingDoesNotResumeAnUnrelatedOldTaskFromHistory() {
        AiProperties properties = new AiProperties();
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        assertThat(service.answer("user", "哈喽", List.of()))
                .isEqualTo(StandaloneGreetingPolicy.REPLY);
        assertThat(service.conversationCount()).isZero();
        assertThat(gateway.requests).isEmpty();
    }

    @Test
    void trimsHistoryToConfiguredMessageCount() {
        AiProperties properties = new AiProperties();
        properties.setMaxMemoryMessages(4);
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        service.answer("user", "问题1", List.of());
        service.answer("user", "问题2", List.of());
        service.answer("user", "问题3", List.of());
        service.answer("user", "问题4", List.of());

        assertThat(gateway.requests.get(3).history())
                .extracting(ConversationMessage::text)
                .containsExactly("问题2", "回答2", "问题3", "回答3");
    }

    @Test
    void doesNotCallGatewayWhenDisabled() {
        AiProperties properties = new AiProperties();
        properties.setEnabled(false);
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        assertThat(service.answer("user", "你好", List.of())).isEqualTo(AiChatService.DISABLED_REPLY);
        assertThat(gateway.requests).isEmpty();
    }

    @Test
    void convertsGatewayFailuresToSafeReplies() {
        AiProperties properties = new AiProperties();

        assertThat(serviceThrowing(properties, AiGatewayException.Kind.AUTHENTICATION)
                .answer("user", "问题", List.of())).isEqualTo(AiChatService.AUTH_ERROR_REPLY);
        assertThat(serviceThrowing(properties, AiGatewayException.Kind.TEMPORARY_UNAVAILABLE)
                .answer("user", "问题", List.of())).isEqualTo(AiChatService.UNAVAILABLE_REPLY);
        assertThat(serviceThrowing(properties, AiGatewayException.Kind.EMPTY_RESPONSE)
                .answer("user", "问题", List.of())).isEqualTo(AiChatService.EMPTY_REPLY);
    }

    @Test
    void sendsFilesOnlyForCurrentTurnAndKeepsFileNamesInMemory() {
        AiProperties properties = new AiProperties();
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);
        AiFile file = new AiFile("notes.txt", "text/plain", new byte[]{1, 2, 3});

        service.answer("user", "总结", List.of(), List.of(file));
        service.answer("user", "继续", List.of());

        assertThat(gateway.requests.get(0).files()).containsExactly(file);
        assertThat(gateway.requests.get(1).files()).isEmpty();
        assertThat(gateway.requests.get(1).history())
                .extracting(ConversationMessage::text)
                .containsExactly("总结\n[本轮附带文件：notes.txt]", "回答1");
    }

    @Test
    void boundsCachedUsersWithCaffeine() {
        AiProperties properties = new AiProperties();
        properties.setMaxMemoryUsers(1);
        RecordingGateway gateway = new RecordingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        service.answer("user-a", "问题A", List.of());
        service.answer("user-b", "问题B", List.of());

        assertThat(service.conversationCount()).isLessThanOrEqualTo(1);
    }

    @Test
    void injectsDurableWorkflowStateWithoutWritingInternalIdsIntoConversationHistory() {
        AiProperties properties = new AiProperties();
        RecordingGateway gateway = new RecordingGateway();
        FashionAgentWorkflowContextProvider context = mock(FashionAgentWorkflowContextProvider.class);
        when(context.contextFor("user")).thenReturn("[内部状态 candidateId=secret-candidate]");
        AiChatService service = new AiChatService(properties, gateway);
        service.setFashionWorkflowContext(context);

        service.answer("user", "请说明当前状态", List.of());
        service.answer("user", "进度怎么样", List.of());

        assertThat(gateway.requests.getFirst().prompt())
                .contains("\n[内部状态 candidateId=secret-candidate]");
        assertThat(gateway.requests.get(1).history())
                .extracting(ConversationMessage::text)
                .containsExactly("请说明当前状态", "回答1");
        assertThat(gateway.requests.get(1).history())
                .extracting(ConversationMessage::text)
                .noneMatch(value -> value.contains("secret-candidate"));
    }

    @Test
    void routePlannerUnavailableReplyKeepsTheConversationForTheNextTurn() {
        AiProperties properties = new AiProperties();
        List<List<ConversationMessage>> histories = new ArrayList<>();
        LlmGateway gateway = (history, prompt, images, files) -> {
            histories.add(List.copyOf(history));
            return new LlmGateway.ModelReply(histories.size() == 1
                    ? "我暂时没法继续处理这件事，请稍后重试。我们可以接着刚才的对话继续。"
                    : "我来继续处理。", "test");
        };
        AiChatService service = new AiChatService(properties, gateway);

        service.answer("user", "我想聊一本书", List.of());
        service.answer("user", "继续聊刚才那本", List.of());

        assertThat(histories.get(1)).extracting(ConversationMessage::text)
                .contains("我想聊一本书", "我暂时没法继续处理这件事，请稍后重试。我们可以接着刚才的对话继续。");
    }

    @Test
    void runsOneBoundedRepairTurnWhenFashionEvidenceIsMissing() {
        AiProperties properties = new AiProperties();
        RepairingGateway gateway = new RepairingGateway();
        AiChatService service = new AiChatService(properties, gateway);

        AiChatService.AssistantAnswer answer = service.answerRich(
                "user", "我今天去约会，帮我搭一套", List.of(), List.of());

        assertThat(gateway.prompts).hasSize(2);
        assertThat(gateway.prompts.get(1)).contains("[服务端证据修复轮]");
        assertThat(answer.text()).isEqualTo("已根据个人衣柜完成真实检索，给你第1套。");
        assertThat(answer.artifacts()).hasSize(1);
    }

    @Test
    void stopsAfterOneRepairAndReturnsTruthfulFailureWhenEvidenceIsStillMissing() {
        AiProperties properties = new AiProperties();
        LlmGateway gateway = new LlmGateway() {
            private int calls;

            @Override
            public ModelReply generate(
                    List<ConversationMessage> history,
                    String prompt,
                    List<AiImage> images,
                    List<AiFile> files
            ) {
                calls++;
                return new ModelReply("推荐第1套：想象中的灰色上衣和黑裤子", "test");
            }
        };
        AiChatService service = new AiChatService(properties, gateway);

        String answer = service.answer("user", "帮我搭一套适合约会的衣服", List.of());

        assertThat(answer).isEqualTo("这次没能确认合适的真实衣服。你可以换个条件再试一次。");
    }

    @Test
    void suppressesImageDescriptionWithoutStructuredInspectionEvidence() {
        AiProperties properties = new AiProperties();
        AiChatService service = new AiChatService(properties,
                (history, prompt, images, files) -> new LlmGateway.ModelReply(
                        "这是一件灰色Polo衫", "test"));

        AiChatService.AssistantAnswer answer = service.answerWithInternalPromptRich(
                "user", "请描述这张图片",
                "请描述这张图片\n\n## 本轮图片资源\n- image assetId=img_test，版本 v1",
                List.of());

        assertThat(answer.text()).isEqualTo(VisualEvidencePolicy.MISSING_INSPECTION_REPLY);
        assertThat(answer.artifacts()).isEmpty();
    }

    @Test
    void acceptsDirectVisionDescriptionWhenCurrentImageWasSentInThisTurn() {
        AiProperties properties = new AiProperties();
        AiChatService service = new AiChatService(properties,
                (history, prompt, images, files) -> new LlmGateway.ModelReply(
                        "图中是一件米白色长袖上衣", "deepseek-flash"));

        AiChatService.AssistantAnswer answer = service.answerWithInternalPromptRich(
                "user", "请描述这张图片",
                "请描述这张图片\n\n## 本轮图片资源\n- image assetId=img_current，版本 v1",
                List.of(new AiImage("image/jpeg", new byte[]{1, 2, 3}, AiImage.Detail.AUTO)),
                List.of());

        assertThat(answer.text()).isEqualTo("图中是一件米白色长袖上衣");
    }

    @Test
    void keepsHistoricalTryOnAcknowledgementWithoutCurrentImageInspection() {
        AiProperties properties = new AiProperties();
        String prompt = "刚才这张效果图里的米白针织Polo我满意了，现在只把裤子换成深灰宽松阔腿裤，"
                + "保留上衣和背景不变，直接生成新的效果图。";
        assertThat(VisualEvidencePolicy.requiresInspection(
                prompt, prompt + "\n## 本轮图片资源\n- 历史结果仅作为换装状态引用"))
                .isFalse();
        AiChatService service = new AiChatService(properties,
                (history, modelPrompt, images, files) -> new LlmGateway.ModelReply(
                        "已提交局部换装，图片完成后自动发送。", "test", List.of(),
                        null, null,
                        List.of(ToolExecutionEvidence.taskCreated(
                                "replace_selected_outfit_garment", "RUNNING", 1))));

        AiChatService.AssistantAnswer answer = service.answerWithInternalPromptRich(
                "user", prompt, prompt + "\n## 本轮图片资源\n- 历史结果仅作为换装状态引用", List.of());

        assertThat(answer.text()).isEqualTo("已提交局部换装，图片完成后自动发送。");
    }

    @Test
    void keepsImageDescriptionWhenInspectImageProducedEvidence() {
        AiProperties properties = new AiProperties();
        AiChatService service = new AiChatService(properties,
                (history, prompt, images, files) -> new LlmGateway.ModelReply(
                        "图中是一条灰色牛仔裤", "test", List.of(), AiModelUsage.unknown(),
                        "chat-completions", List.of(ToolExecutionEvidence.imageInspected("inspect_image"))));

        AiChatService.AssistantAnswer answer = service.answerWithInternalPromptRich(
                "user", "请描述这张图片",
                "请描述这张图片\n\n## 本轮图片资源\n- image assetId=img_test，版本 v1",
                List.of());

        assertThat(answer.text()).isEqualTo("图中是一条灰色牛仔裤");
    }

    @Test
    void hidesRawWeatherToolObjectAfterWardrobeRecommendationCompleted() {
        String rawWeather = "{\"province\":\"上海市\",\"city\":\"上海\",\"weather\":\"多云\","
                + "\"temperatureCelsius\":24}";

        assertThat(AiChatService.normalizeWeatherRecommendationToolLeak(
                "结合今天上海天气从我的衣橱搭一套通勤穿搭",
                rawWeather,
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_outfits_from_wardrobe", "SEMANTIC_VECTOR", 2)),
                true))
                .isEqualTo("已结合当前天气，从你的衣橱完成了穿搭推荐，穿搭图已随本轮消息附上。");
    }

    @Test
    void doesNotRewriteNormalRecommendationTextOrUnrelatedJson() {
        String rawWeather = "{\"province\":\"上海市\",\"city\":\"上海\",\"weather\":\"多云\","
                + "\"temperatureCelsius\":24}";

        assertThat(AiChatService.normalizeWeatherRecommendationToolLeak(
                "结合今天上海天气从我的衣橱搭一套通勤穿搭",
                "已为你选好黑色上衣和长裤。",
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_outfits_from_wardrobe", "SEMANTIC_VECTOR", 2)),
                true)).isEqualTo("已为你选好黑色上衣和长裤。");
        assertThat(AiChatService.normalizeWeatherRecommendationToolLeak(
                "查一下今天上海天气",
                rawWeather,
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "get_current_weather", "WEATHER", 1)),
                false)).isEqualTo(rawWeather);
    }

    @Test
    void hidesRawWeatherObjectAfterPublicReferenceRetrievalToo() {
        String rawWeather = "{\"province\":\"浙江省\",\"city\":\"杭州\",\"weather\":\"多云\","
                + "\"temperatureCelsius\":25}";

        assertThat(AiChatService.normalizeWeatherRecommendationToolLeak(
                "结合今天杭州天气，从公共服装库找一套周末穿搭",
                rawWeather,
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_fashion_references", "SEMANTIC_VECTOR", 1)),
                true))
                .isEqualTo("已结合当前天气，从公共穿搭参考库完成了穿搭检索，相关图片已随本轮消息附上。");
    }

    @Test
    void keepsExternalSourceLabelWhenNormalizingExternalWeatherLeak() {
        String rawWeather = "{\"city\":\"杭州\",\"weather\":\"多云\",\"temperatureCelsius\":25}";

        assertThat(AiChatService.normalizeWeatherRecommendationToolLeak(
                "外面帮我找两套适合杭州今天温度的休闲搭配", rawWeather,
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "find_external_outfits", "SEMANTIC_VECTOR", 2)), true))
                .isEqualTo("已结合当前天气，从外部候选完成了穿搭检索，相关图片已随本轮消息附上。");
    }

    private static AiChatService serviceThrowing(AiProperties properties, AiGatewayException.Kind kind) {
        return new AiChatService(properties, (history, prompt, images, files) -> {
            throw new AiGatewayException(kind);
        });
    }

    private static final class RecordingGateway implements LlmGateway {
        private final List<Request> requests = new ArrayList<>();

        @Override
        public ModelReply generate(
                List<ConversationMessage> history,
                String prompt,
                List<AiImage> images,
                List<AiFile> files
        ) {
            requests.add(new Request(List.copyOf(history), prompt, List.copyOf(images), List.copyOf(files)));
            return new ModelReply("回答" + requests.size(), "gpt-5.6-sol");
        }
    }

    private static final class RepairingGateway implements LlmGateway {
        private final List<String> prompts = new ArrayList<>();

        @Override
        public ModelReply generate(
                List<ConversationMessage> history,
                String prompt,
                List<AiImage> images,
                List<AiFile> files
        ) {
            prompts.add(prompt);
            if (prompts.size() == 1) {
                return new ModelReply("推荐第1套：灰色上衣和黑色裤子", "test", List.of(),
                        AiModelUsage.unknown(), "test", List.of(),
                        candidatePlan("SEARCH_PERSONAL_WARDROBE", "PERSONAL_WARDROBE", "search_wardrobe"));
            }
            return new ModelReply(
                    "已根据个人衣柜完成真实检索，给你第1套。",
                    "test",
                    List.of(AiArtifact.transientImage(new byte[]{1, 2, 3}, "真实拼接图")),
                    AiModelUsage.unknown(),
                    "chat-completions",
                    List.of(ToolExecutionEvidence.retrievalCompleted(
                            "recommend_outfits_from_wardrobe", "SEMANTIC_VECTOR", 1)));
        }
    }

    private record Request(
            List<ConversationMessage> history,
            String prompt,
            List<AiImage> images,
            List<AiFile> files
    ) {
    }
}
