package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class StorefrontAutoBoardWorkflowTest {
    @ParameterizedTest
    @ValueSource(strings = {"EXTERNAL_COMPANION", "TEMPORARY_EXTERNAL_CANDIDATE"})
    void aVerifiedCompanionSelectionReturnsAndPersistsTheSameProtectedBoard(String type) throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        var candidates = mock(LocalChatCandidateActionService.class);
        var messages = mock(StorefrontMessageProcessor.class);
        var advance = mock(StorefrontSelectionAdvanceService.class);
        var worker = new StorefrontOperationWorker(turns, messages, mock(LocalChatWorkflowActionService.class),
                candidates, new ObjectMapper());
        worker.setSelectionAdvance(advance);
        var action = new SelectionAction(type, "rec", "opt", "session", "candidate", 1);
        var board = new LocalChatController.AttachmentView("拼接图", "image/png", "data:image/png;base64,AQID", 0, null);
        var protectedBoard = new LocalChatController.AttachmentView("拼接图", "image/png", "/api/storefront/timeline-assets/board/1", 0, null);
        var next = List.of(new QuickAction("TRY_ON_PHOTO", "上传照片"));
        when(candidates.select("u", action)).thenReturn(new LocalChatCandidateActionService.Result(true, "已选中",
                List.of(new QuickAction("MAKE_BOARD", "看搭配效果"))));
        when(advance.advance(eq("j"), eq("u"), eq("r"), anyString(), anyList())).thenReturn(
                new StorefrontSelectionAdvanceService.Outcome(new LocalChatController.MessageView("IMAGE", "拼接图已完成", List.of(board)),
                        next, StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto("TRY_ON_SELECTED_OUTFIT", "exact")));
        when(messages.persistReplyAttachments("j", "r", List.of(board))).thenReturn(List.of(protectedBoard));
        var operation = new StorefrontTurnStore.Operation("j", "r", "SELECT",
                new ObjectMapper().writeValueAsString(new StorefrontAgentController.SelectPayload(action)), "u");
        ReflectionTestUtils.invokeMethod(worker, "executeSelection", operation);
        var response = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.SelectView.class);
        var timeline = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.TimelineMessage.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), response.capture(), timeline.capture(),
                argThat(t -> t.kind() == StorefrontTurnStore.WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO));
        assertThat(response.getValue().reply().attachments()).containsExactly(protectedBoard);
        assertThat(timeline.getValue().attachments()).isEqualTo(List.of(protectedBoard));
        verify(candidates, times(1)).select("u", action);
        verify(advance, times(1)).advance(eq("j"), eq("u"), eq("r"), anyString(), anyList());
    }
}
