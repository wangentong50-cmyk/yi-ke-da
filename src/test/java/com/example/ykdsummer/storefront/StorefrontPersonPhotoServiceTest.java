package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.example.ykdsummer.fashion.domain.PersonTemplateAssessment;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorefrontPersonPhotoServiceTest {
    @TempDir Path root;
    LocalImageAssetStore images;
    StorefrontPersonPhotoStore store;
    FashionPersonTemplateService templates;
    StorefrontPhotoConsentStore consent;
    StorefrontPersonPhotoService service;
    AtomicReference<StorefrontPersonPhotoStore.Photo> saved;
    byte[] original = {1, 3, 5};
    LocalImageAssetStore.StoredImage timeline, source;
    @BeforeEach void setup() {
        images = new LocalImageAssetStore(root); store = mock(StorefrontPersonPhotoStore.class);
        templates = mock(FashionPersonTemplateService.class); consent = mock(StorefrontPhotoConsentStore.class);
        saved = new AtomicReference<>();
        when(consent.isGranted(eq("j"), anyString())).thenReturn(true);
        when(store.current(eq("j"), eq("u"))).thenAnswer(call -> Optional.ofNullable(saved.get()));
        doAnswer(call -> { saved.set(call.getArgument(0)); return null; }).when(store).save(any());
        timeline = images.saveIncoming("storefront-timeline:j", "现场照片", original, "image/jpeg");
        source = images.saveIncoming("u", "现场照片", original, "image/jpeg");
        service = new StorefrontPersonPhotoService(store, images, templates, ImageAssetMetadataStore.disabled(),
                consent, new StorefrontProperties());
    }
    void remember() {
        service.remember("j", "u", "r", new StorefrontMessageProcessor.ImageRef(timeline.assetId(), 1, "image/jpeg"),
                new AiImage("image/jpeg", original, AiImage.Detail.AUTO));
    }
    PersonTemplateAssessment assessment(boolean ready) {
        return new PersonTemplateAssessment(ready ? FashionPersonTemplateStatus.READY : FashionPersonTemplateStatus.RETAKE_REQUIRED,
                "", ready ? "" : "双脚没有完整入镜，请站远一点。", new BigDecimal(".95"));
    }
    FashionPersonTemplate template() {
        return new FashionPersonTemplate("template-this-journey", 1, "", 2, source.assetId(), 1, "本次照片",
                FashionPersonTemplateStatus.READY, "", "", new BigDecimal(".95"), true, Instant.now(), Instant.now());
    }
    @Test void firstFullBodyPhotoBecomesTheExactReusableTemplateAndSurvivesAServiceRestart() {
        when(templates.saveFromPhoto("u", source.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(template(), assessment(true)));
        remember();
        assertThat(service.view("j", "u").readyForTryOn()).isTrue();
        assertThat(service.view("j", "u").imageUrl()).contains(timeline.assetId());
        var restarted = new StorefrontPersonPhotoService(store, images, templates, ImageAssetMetadataStore.disabled(), consent, new StorefrontProperties());
        assertThat(restarted.activate("j", "u")).isTrue();
        verify(templates).activate("u", "template-this-journey");
        images.saveGenerated("u", "后来生成的搭配图", new byte[]{9, 9}, null);
        assertThat(restarted.original("j", "u", saved.get().photoId()).bytes()).isEqualTo(original);
        assertThatThrownBy(() -> restarted.original("j", "u", "forged-photo")).isInstanceOf(IllegalArgumentException.class);
        assertThat(restarted.view("j", "other").available()).isFalse();
        assertThat(restarted.view("another-journey", "u").available()).isFalse();
    }
    @Test void unsuitablePhotoStillWorksForGarmentMatchingButDoesNotSilentlyReuseAnOldMemberTemplate() {
        when(templates.active("u")).thenReturn(Optional.of(new FashionPersonTemplate("old", 1, "", 1, "old-asset", 1,
                "旧任务", FashionPersonTemplateStatus.READY, "", "", BigDecimal.ONE, true, Instant.now(), Instant.now())));
        when(templates.saveFromPhoto("u", source.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(null, assessment(false)));
        remember();
        assertThat(service.view("j", "u").available()).isTrue();
        assertThat(service.view("j", "u").guidance()).contains("双脚");
        assertThat(service.ready("j", "u")).isFalse();
        assertThat(service.activate("j", "u")).isFalse();
        assertThat(service.original("j", "u", saved.get().photoId()).bytes()).isEqualTo(original);
        verify(templates, never()).activate(anyString(), anyString());
    }
    @Test void providerFailurePreservesOriginalWithoutInventingAReadyPerson() {
        when(templates.saveFromPhoto(anyString(), anyString(), anyInt(), anyString())).thenThrow(new IllegalStateException("offline"));
        remember();
        assertThat(service.view("j", "u").available()).isTrue();
        assertThat(saved.get().status()).isEqualTo("CHECK_UNAVAILABLE");
        assertThat(service.ready("j", "u")).isFalse();
    }
    @Test void revokedConsentPreventsPhotoReuseAndNewTemplateInspection() {
        when(consent.isGranted(eq("j"), anyString())).thenReturn(false);
        remember();
        verifyNoInteractions(templates);
        verify(store, never()).save(any());
        assertThat(service.view("j", "u").available()).isFalse();
    }
    @Test void rematchingTheSameReadyPhotoDoesNotRepeatQualityInspection() {
        when(templates.saveFromPhoto("u", source.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(template(), assessment(true)));
        remember(); remember();
        verify(templates, times(1)).saveFromPhoto(anyString(), anyString(), anyInt(), anyString());
        verify(store, times(1)).save(any());
    }

    @Test void laterClothingReferenceCannotReplaceTheModelOrTriggerAnotherPersonInspection() {
        when(templates.saveFromPhoto("u", source.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(template(), assessment(true)));
        remember();
        var first = saved.get();
        var garment = images.saveIncoming("storefront-timeline:j", "参考上衣", new byte[]{2, 4, 6}, "image/jpeg");
        service.remember("j", "u", "reference", new StorefrontMessageProcessor.ImageRef(garment.assetId(), 1, "image/jpeg"),
                new AiImage("image/jpeg", new byte[]{2, 4, 6}, AiImage.Detail.AUTO));
        assertThat(saved.get()).isEqualTo(first);
        assertThat(service.original("j", "u", first.photoId()).bytes()).isEqualTo(original);
        verify(templates, times(1)).saveFromPhoto(anyString(), anyString(), anyInt(), anyString());
    }

    @Test void unsuccessfulExplicitRetakePreservesThePreviousPhotoAndSuccessfulOneReplacesIt() {
        when(templates.saveFromPhoto("u", source.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(template(), assessment(true)));
        remember();
        var first = saved.get();
        byte[] next = {2, 4, 6};
        var timelineNext = images.saveIncoming("storefront-timeline:j", "新照片", next, "image/jpeg");
        var sourceNext = images.saveIncoming("u", "新照片", next, "image/jpeg");
        var ref = new StorefrontMessageProcessor.ImageRef(timelineNext.assetId(), 1, "image/jpeg");
        var upload = new AiImage("image/jpeg", next, AiImage.Detail.AUTO);
        when(templates.saveFromPhoto("u", sourceNext.assetId(), 1, "本次现场照片"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(null, assessment(false)));
        assertThat(service.remember("j", "u", "retake", ref, upload, true).accepted()).isFalse();
        assertThat(saved.get()).isEqualTo(first);
        when(templates.saveFromPhoto("u", sourceNext.assetId(), 1, "本次现场照片"))
                .thenThrow(new IllegalStateException("offline"));
        assertThat(service.remember("j", "u", "retake", ref, upload, true).accepted()).isFalse();
        assertThat(saved.get()).isEqualTo(first);
        var nextTemplate = new FashionPersonTemplate("new-model", 1, "", 3, sourceNext.assetId(), 1, "新照片",
                FashionPersonTemplateStatus.READY, "", "", BigDecimal.ONE, true, Instant.now(), Instant.now());
        doReturn(new FashionPersonTemplateService.SaveResult(nextTemplate, assessment(true)))
                .when(templates).saveFromPhoto("u", sourceNext.assetId(), 1, "本次现场照片");
        assertThat(service.remember("j", "u", "retake", ref, upload, true).accepted()).isTrue();
        assertThat(saved.get().templateId()).isEqualTo("new-model");
        assertThat(service.original("j", "u", saved.get().photoId()).bytes()).isEqualTo(next);
        assertThatThrownBy(() -> service.original("j", "u", first.photoId())).isInstanceOf(IllegalArgumentException.class);
    }
}
