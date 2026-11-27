package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.orchestration.CurrentVisualTurn;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitTryOnService;
import com.example.ykdsummer.fashion.application.FashionVisualPreviewService;
import com.example.ykdsummer.fashion.application.TemporaryGarmentSelectedOutfitCoordinator;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.example.ykdsummer.fashion.domain.PersonTemplateAssessment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FashionSelectedOutfitTryOnToolsTest {
    @Test void temporaryTryOnPreservesTypedSourceRejectionWithoutInventingATask() {
        var service=mock(FashionSelectedOutfitTryOnService.class);var artifacts=new ToolArtifactCollector();artifacts.begin("user");
        when(service.submit("user")).thenThrow(new com.example.ykdsummer.fashion.application.FashionGarmentSourceException("GARMENT_SOURCE_CHANGED"));
        var tools=new FashionSelectedOutfitTryOnTools(service,mock(FashionSelectedOutfitStore.class),mock(FashionVisualPreviewService.class),mock(LocalImageAssetStore.class),artifacts,AiTraceLogger.disabled());
        tools.setTemporaryOutfits(mock(TemporaryGarmentSelectedOutfitCoordinator.class));
        assertThat(tools.virtualTryOnTemporaryOutfit()).contains("原图或版本已变化","试穿未提交");
        assertThat(artifacts.finishSnapshot().evidence()).singleElement().satisfies(e->{assertThat(e.kind()).isEqualTo("TASK_REJECTED");assertThat(e.provesTask()).isFalse();});
    }
    @Test
    void confirmedStorefrontPhotoIsValidatedAndUsedBeforeSelectedOutfitTryOn() {
        var templates = mock(FashionPersonTemplateService.class);
        var tryOn = mock(FashionSelectedOutfitTryOnService.class);
        var artifacts = mock(ToolArtifactCollector.class);
        when(artifacts.userId()).thenReturn("user");
        when(templates.saveFromPhoto("user", "person", 4, "本轮试穿全身照"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(mock(FashionPersonTemplate.class),
                        new PersonTemplateAssessment(FashionPersonTemplateStatus.READY, "通过", "", BigDecimal.ONE)));
        var outfit = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "top-1", "上衣", "TOP",
                        "TOP", "蓝色", "public", "top-image", 1),
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "bottom-1", "裤子", "BOTTOM",
                        "BOTTOM", "黑色", "public", "bottom-image", 1)), "上衣 + 裤子", "test", List.of());
        var task = new com.example.ykdsummer.ai.service.ImageTaskStatusStore.ImageTask("task",
                com.example.ykdsummer.ai.service.ImageTaskStatusStore.Operation.REVISION,
                com.example.ykdsummer.ai.service.ImageTaskStatusStore.Status.RUNNING,
                Instant.now(), null, "", "board", 1, "", 0, "", 1);
        when(tryOn.submit("user")).thenReturn(new FashionSelectedOutfitTryOnService.Submission(task, outfit, false));
        var tools = new FashionSelectedOutfitTryOnTools(tryOn, mock(FashionSelectedOutfitStore.class),
                mock(FashionVisualPreviewService.class), mock(LocalImageAssetStore.class), artifacts,
                mock(AiTraceLogger.class));
        tools.setPersonTemplates(templates);

        try (CurrentVisualTurn.Scope visual = CurrentVisualTurn.open(true, false, List.of(),
                     List.of(new CurrentVisualTurn.Image("person", 4)));
             CurrentAgentWorkflowIntent.Scope intent = CurrentAgentWorkflowIntent.open(
                     CurrentAgentWorkflowIntent.TRY_ON_SELECTED_OUTFIT, "board-request")) {
            String reply = tools.virtualTryOnSelectedOutfit();
            assertThat(reply).contains("已提交整套换装任务");
            assertThat(intent.tryOnSubmitted()).isTrue();
        }
        verify(templates).saveFromPhoto("user", "person", 4, "本轮试穿全身照");
        verify(tryOn).submit("user");
    }

    @Test
    void unsuitableConfirmedStorefrontPhotoKeepsTryOnUnsubmitted() {
        var templates = mock(FashionPersonTemplateService.class);
        var tryOn = mock(FashionSelectedOutfitTryOnService.class);
        var artifacts = mock(ToolArtifactCollector.class);
        when(artifacts.userId()).thenReturn("user");
        when(templates.saveFromPhoto("user", "not-full-body", 2, "本轮试穿全身照"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(null,
                        new PersonTemplateAssessment(FashionPersonTemplateStatus.RETAKE_REQUIRED,
                                "照片未显示全身", "请重拍一张全身照", BigDecimal.ZERO)));
        var tools = new FashionSelectedOutfitTryOnTools(tryOn, mock(FashionSelectedOutfitStore.class),
                mock(FashionVisualPreviewService.class), mock(LocalImageAssetStore.class), artifacts,
                mock(AiTraceLogger.class));
        tools.setPersonTemplates(templates);

        try (CurrentVisualTurn.Scope visual = CurrentVisualTurn.open(true, false, List.of(),
                     List.of(new CurrentVisualTurn.Image("not-full-body", 2)));
             CurrentAgentWorkflowIntent.Scope intent = CurrentAgentWorkflowIntent.open(
                     CurrentAgentWorkflowIntent.TRY_ON_SELECTED_OUTFIT, "board-request")) {
            assertThat(tools.virtualTryOnSelectedOutfit()).contains("请重拍一张全身照");
            assertThat(intent.tryOnSubmitted()).isFalse();
        }
        verify(tryOn, never()).submit("user");
    }

    @Test
    void currentPersonPhotoIsValidatedAndSavedBeforeTemporaryOutfitSubmission() {
        var templates = mock(FashionPersonTemplateService.class);
        var coordinator = mock(TemporaryGarmentSelectedOutfitCoordinator.class);
        var artifacts = mock(ToolArtifactCollector.class);
        when(artifacts.userId()).thenReturn("user");
        when(templates.saveFromPhoto("user", "img_person", 2, "本轮试穿全身照"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(
                        mock(FashionPersonTemplate.class), new PersonTemplateAssessment(
                        FashionPersonTemplateStatus.READY, "全身照清晰", "", BigDecimal.ONE)));
        var tools = tools(templates, coordinator, artifacts);
        try (CurrentVisualTurn.Scope ignored = CurrentVisualTurn.open(
                true, false, List.of(), List.of(new CurrentVisualTurn.Image("img_person", 2)))) {
            tools.virtualTryOnTemporaryOutfit();
        }

        verify(templates).saveFromPhoto("user", "img_person", 2, "本轮试穿全身照");
        verify(coordinator).prepare("user");
    }

    @Test
    void unsuitableCurrentPhotoDoesNotReuseAnOldPersonTemplate() {
        var templates = mock(FashionPersonTemplateService.class);
        var coordinator = mock(TemporaryGarmentSelectedOutfitCoordinator.class);
        var artifacts = mock(ToolArtifactCollector.class);
        when(artifacts.userId()).thenReturn("user");
        when(templates.saveFromPhoto("user", "img_not_full_body", 1, "本轮试穿全身照"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(null,
                        new PersonTemplateAssessment(FashionPersonTemplateStatus.RETAKE_REQUIRED,
                                "未拍到全身", "请重拍全身照", BigDecimal.ZERO)));
        var tools = tools(templates, coordinator, artifacts);
        String response;
        try (CurrentVisualTurn.Scope ignored = CurrentVisualTurn.open(
                true, false, List.of(), List.of(new CurrentVisualTurn.Image("img_not_full_body", 1)))) {
            response = tools.virtualTryOnTemporaryOutfit();
        }

        assertThat(response).contains("请重拍全身照");
        verify(coordinator, never()).prepare(eq("user"));
    }

    private static FashionSelectedOutfitTryOnTools tools(
            FashionPersonTemplateService templates,
            TemporaryGarmentSelectedOutfitCoordinator coordinator,
            ToolArtifactCollector artifacts) {
        var tools = new FashionSelectedOutfitTryOnTools(
                mock(FashionSelectedOutfitTryOnService.class),
                mock(FashionSelectedOutfitStore.class),
                mock(FashionVisualPreviewService.class),
                mock(LocalImageAssetStore.class), artifacts, mock(AiTraceLogger.class));
        tools.setPersonTemplates(templates);
        tools.setTemporaryOutfits(coordinator);
        return tools;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT"})
    void backendValidatedSamePixelsKeepOriginalPersonTemplateWithoutAnotherVisionCall(String action) {
        var templates=mock(FashionPersonTemplateService.class);var artifacts=mock(ToolArtifactCollector.class);
        var images=mock(LocalImageAssetStore.class);var selected=mock(FashionSelectedOutfitTryOnService.class);
        when(artifacts.userId()).thenReturn("user");
        var active=mock(FashionPersonTemplate.class);when(active.sourceAssetId()).thenReturn("source-a");when(active.sourceAssetVersion()).thenReturn(1);
        when(templates.active("user")).thenReturn(Optional.of(active));
        var cloned=mock(LocalImageAssetStore.StoredImage.class);when(cloned.contentHash()).thenReturn("a".repeat(64));when(images.find("user","ingress-b",2)).thenReturn(Optional.of(cloned));
        when(selected.submit("user")).thenThrow(new IllegalStateException("fixture stops after submission validation"));
        var tools=new FashionSelectedOutfitTryOnTools(selected,mock(FashionSelectedOutfitStore.class),mock(FashionVisualPreviewService.class),images,artifacts,mock(AiTraceLogger.class));tools.setPersonTemplates(templates);tools.setTemporaryOutfits(mock(TemporaryGarmentSelectedOutfitCoordinator.class));
        try(var workflow=CurrentAgentWorkflowIntent.open(action,"board");var visual=CurrentVisualTurn.open(true,false,List.of(),List.of(new CurrentVisualTurn.Image("ingress-b",2)))) {
            CurrentAgentWorkflowIntent.bindValidatedPerson("user","source-a",1,"a".repeat(64));
            if(action.equals("TRY_ON_SELECTED_OUTFIT"))tools.virtualTryOnSelectedOutfit();else tools.virtualTryOnTemporaryOutfit();
        }
        verify(selected).submit("user");verify(templates,never()).saveFromPhoto(anyString(),anyString(),anyInt(),anyString());
        assertThat(CurrentAgentWorkflowIntent.validatedPerson()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"different-pixels","different-active-person","foreign-owner"})
    void mismatchedValidatedPersonCannotBypassPhotoValidationOrSubmit(String mismatch) {
        var templates=mock(FashionPersonTemplateService.class);var artifacts=mock(ToolArtifactCollector.class);var images=mock(LocalImageAssetStore.class);var selected=mock(FashionSelectedOutfitTryOnService.class);
        when(artifacts.userId()).thenReturn("user");var active=mock(FashionPersonTemplate.class);
        when(active.sourceAssetId()).thenReturn(mismatch.equals("different-active-person")?"other":"source-a");when(active.sourceAssetVersion()).thenReturn(1);when(templates.active("user")).thenReturn(Optional.of(active));
        var upload=mock(LocalImageAssetStore.StoredImage.class);when(upload.contentHash()).thenReturn((mismatch.equals("different-pixels")?"b":"a").repeat(64));when(images.find("user","ingress-b",2)).thenReturn(Optional.of(upload));
        var tools=new FashionSelectedOutfitTryOnTools(selected,mock(FashionSelectedOutfitStore.class),mock(FashionVisualPreviewService.class),images,artifacts,mock(AiTraceLogger.class));tools.setPersonTemplates(templates);
        try(var workflow=CurrentAgentWorkflowIntent.open("TRY_ON_SELECTED_OUTFIT","board");var visual=CurrentVisualTurn.open(true,false,List.of(),List.of(new CurrentVisualTurn.Image("ingress-b",2)))) {
            CurrentAgentWorkflowIntent.bindValidatedPerson(mismatch.equals("foreign-owner")?"foreign":"user","source-a",1,"a".repeat(64));tools.virtualTryOnSelectedOutfit();
        }
        verify(selected,never()).submit(anyString());verify(templates,never()).saveFromPhoto(anyString(),anyString(),anyInt(),anyString());
    }

}
