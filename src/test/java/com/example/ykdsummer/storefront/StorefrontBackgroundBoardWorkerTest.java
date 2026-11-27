package com.example.ykdsummer.storefront;

import com.example.ykdsummer.localchat.*;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;

class StorefrontBackgroundBoardWorkerTest {
    final StorefrontTurnStore turns=mock(StorefrontTurnStore.class);
    final StorefrontMessageProcessor messages=mock(StorefrontMessageProcessor.class);
    final LocalChatCandidateActionService candidates=mock(LocalChatCandidateActionService.class);
    final StorefrontSelectionAdvanceService advance=mock(StorefrontSelectionAdvanceService.class);
    final ObjectMapper json=new ObjectMapper();
    final StorefrontOperationWorker worker=new StorefrontOperationWorker(turns,messages,
            mock(LocalChatWorkflowActionService.class),candidates,json);
    StorefrontBackgroundBoardWorkerTest(){worker.setSelectionAdvance(advance);}
    StorefrontTurnStore.Operation board(long deadline) throws Exception {
        return new StorefrontTurnStore.Operation("j","r","AUTO_BOARD",
                json.writeValueAsString(new StorefrontTurnStore.BoardPayload("identity",deadline)),"u");
    }
    void ready(StorefrontTurnStore.Operation op){when(advance.currentBoardIdentity("u")).thenReturn("identity");when(turns.boardPublicationAllowed(op)).thenReturn(true);}
    @Test void selectionAcknowledgesWithoutCallingComposerOrExplanation() throws Exception {
        var action=new SelectionAction("TEMPORARY_EXTERNAL_CANDIDATE","rec","pants","","session",1);
        var actions=List.of(new LocalChatCandidateActionService.QuickAction("MAKE_BOARD","看搭配"));
        when(candidates.select("u",action)).thenReturn(new LocalChatCandidateActionService.Result(true,"已选裤子",actions));
        when(advance.automaticBoardIdentity(eq("u"),anyList())).thenReturn("identity");
        var composer=mock(com.example.ykdsummer.ai.service.FashionGuideReplyComposer.class);
        ReflectionTestUtils.setField(worker,"guideComposer",composer);
        var op=new StorefrontTurnStore.Operation("j","r","SELECT",json.writeValueAsString(new StorefrontAgentController.SelectPayload(action)),"u");
        ReflectionTestUtils.invokeMethod(worker,"executeSelection",op);
        var captured=org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.SelectView.class);
        verify(turns).completeOperation(eq(op),anyString(),eq(200),captured.capture(),any(),any(),eq("identity"));
        assertThat(captured.getValue().message()).contains("已选中","自动发","继续换款");
        assertThat(captured.getValue().backgroundRequestId()).isEqualTo(StorefrontTurnStore.boardRequestId("r"));
        assertThat(captured.getValue().nextActions()).extracting(LocalChatCandidateActionService.QuickAction::id).doesNotContain("TRY_ON","TRY_ON_PHOTO");
        verify(advance,never()).advance(anyString(),anyString(),anyString(),anyString(),anyList());
        verifyNoInteractions(composer);
    }
    @Test void pendingCutoutReleasesLeaseAndNeverWaitsInsideComposer() throws Exception {
        var op=board(System.currentTimeMillis()+180000);ready(op);when(advance.waitingForCutout("u")).thenReturn(true);
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);
        verify(turns).deferBoard(eq(op),anyString());
        verify(advance,never()).advance(anyString(),anyString(),anyString(),anyString(),anyList());
    }
    @Test void supersededSelectionDiscardsWithoutComposition() throws Exception {
        var op=board(System.currentTimeMillis()+180000);when(advance.currentBoardIdentity("u")).thenReturn("new");
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);verify(turns).discardBoard(eq(op),anyString());
        verify(advance,never()).waitingForCutout(anyString());
    }
    @Test void endedJourneyOrQueuedSelectionDiscardsWithoutSupplierWork() throws Exception {
        var op=board(System.currentTimeMillis()+180000);when(advance.currentBoardIdentity("u")).thenReturn("identity");
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);verify(turns).deferOrDiscardBoard(eq(op),anyString());
        verify(advance,never()).waitingForCutout(anyString());
    }
    @Test void renewedColorQuestionPreventsOldBoardPublishing() throws Exception {
        var op=board(System.currentTimeMillis()+180000);ready(op);
        var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);
        worker.setPhotoRecognition(recognition);when(recognition.pending("j","u")).thenReturn(true);
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);
        verify(turns).discardBoard(eq(op),anyString());verify(advance,never()).waitingForCutout(anyString());
    }
    @Test void missingCutoutAfterRestartOffersRetryWithoutResubmittingSupplier() throws Exception {
        var op=board(System.currentTimeMillis()+180000);ready(op);
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);
        verify(advance,never()).advance(anyString(),anyString(),anyString(),anyString(),anyList());
        verify(turns).completeOperation(eq(op),anyString(),eq(200),any(),any());
    }
    @Test void completedBoardPublishesWithExactTransition() throws Exception {
        var op=board(System.currentTimeMillis()+180000);ready(op);when(advance.cutoutAvailable("u")).thenReturn(true);
        var transition=StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto("TRY_ON_TEMPORARY_OUTFIT","identity");
        when(advance.advance(eq("j"),eq("u"),eq("r"),eq(""),anyList())).thenReturn(new StorefrontSelectionAdvanceService.Outcome(
                new LocalChatController.MessageView("IMAGE","搭配图已完成",List.of()),List.of(),transition));
        when(messages.persistReplyAttachments(anyString(),anyString(),anyList())).thenReturn(List.of());
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);
        verify(turns).completeOperation(eq(op),anyString(),eq(200),any(),any(),eq(transition));
    }
    @Test void timeoutEndsBackgroundWaitAndRetainsSelection() throws Exception {
        var op=board(System.currentTimeMillis()-1);ready(op);when(advance.waitingForCutout("u")).thenReturn(true);
        ReflectionTestUtils.invokeMethod(worker,"executeBackgroundBoard",op);
        verify(turns,never()).deferBoard(any(),anyString());verify(turns).completeOperation(eq(op),anyString(),eq(200),any(),any());
    }
}
