package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VisualReferenceResolverTest {

    @TempDir
    Path root;

    @Test
    void resolvesCurrentImageForASecondTextOnlyInstruction() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage uploaded = store.saveIncoming(
                "user", "请描述这张图片", new byte[]{1, 2, 3}, "image/png");

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "请识别这张图片里的衣服，生成入库预览");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.image().assetId()).isEqualTo(uploaded.assetId());
        assertThat(resolution.image().version()).isEqualTo(uploaded.version());
    }

    @Test
    void resolvesNaturalLanguageReferenceThisImageWithoutTheOldThisPictureKeyword() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage uploaded = store.saveIncoming(
                "user", "请描述这张图片", new byte[]{1, 2, 3}, "image/png");

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "描述一下这个图");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.image().assetId()).isEqualTo(uploaded.assetId());
    }

    @Test
    void resolvesScreenshotStyleTemporaryReferenceToTheCurrentUploadedImage() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage uploaded = store.saveIncoming(
                "user", "请描述这张图片", new byte[]{1, 2, 3}, "image/png");
        String prompt = "图片只作为本次临时参考，帮我用这件上衣搭配一下；先告诉我识别到了什么，不要搜索、保存或生成图片";

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", prompt);

        assertThat(VisualReferenceResolver.isVisualReferenceRequest(prompt)).isTrue();
        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.image().assetId()).isEqualTo(uploaded.assetId());
        assertThat(resolution.image().version()).isEqualTo(uploaded.version());
    }

    @Test
    void doesNotGuessAnOldImageForTemporaryReferenceWhenCurrentPointerIsMissing() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        store.saveIncoming("user", "先前上传的图片", new byte[]{1, 2, 3}, "image/png");
        store.clearCurrent("user");

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "图片只作为本次临时参考，帮我搭配一下");

        assertThat(resolution.status()).isEqualTo(VisualReferenceResolver.Status.NOT_FOUND);
    }

    @Test
    void doesNotReuseAnExpiredUploadedImageForATemporaryReference() {
        LocalImageAssetStore.StoredImage expired = new LocalImageAssetStore.StoredImage(
                "img_expired001", 1, root.resolve("expired.png"), "旧图片", "",
                Instant.now().minusSeconds(2 * 60 * 60), "image/png", "uploaded", "");
        LocalImageAssetStore store = new LocalImageAssetStore(root) {
            @Override
            public Optional<StoredImage> current(String userId) {
                return Optional.of(expired);
            }
        };

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "图片只作为本次临时参考，帮我搭配一下");

        assertThat(resolution.status()).isEqualTo(VisualReferenceResolver.Status.NOT_FOUND);
    }

    @Test
    void resolvesAnExplicitAssetAndVersionWithoutUsingCurrentPointer() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage uploaded = store.saveIncoming(
                "user", "第一张", new byte[]{1}, "image/png");
        LocalImageAssetStore.StoredImage revised = store.saveRevision(
                "user", uploaded.assetId(), "第二版", new byte[]{2}, null);

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "请修改 " + uploaded.assetId() + " v1");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.image().assetId()).isEqualTo(uploaded.assetId());
        assertThat(resolution.image().version()).isEqualTo(1);
        assertThat(revised.version()).isEqualTo(2);
    }

    @Test
    void asksForClarificationWhenAnOrdinalCannotBeResolved() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        store.saveIncoming("user", "第一张", new byte[]{1}, "image/png");

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(store)
                .resolve("user", "请处理第 3 张图片里的衣服");

        assertThat(resolution.ambiguous()).isTrue();
        assertThat(resolution.userMessage()).contains("第几张");
    }

    @Test
    void resolvesMultipleOrdinalsInUserMentionOrderWithoutAssigningBusinessRoles() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage person = store.saveIncoming(
                "user", "人物参考", new byte[]{1}, "image/png");
        LocalImageAssetStore.StoredImage top = store.saveIncoming(
                "user", "上衣参考", new byte[]{2}, "image/png");
        LocalImageAssetStore.StoredImage bottom = store.saveIncoming(
                "user", "裤子参考", new byte[]{3}, "image/png");

        VisualReferenceResolver.ResolutionBundle bundle = new VisualReferenceResolver(store)
                .resolveAll("user", "用第二张上衣换到第一张人物图上，裤子保持第三张，动作、脸和背景都不要改变");

        assertThat(bundle.resolved()).isTrue();
        assertThat(bundle.references()).extracting(VisualReferenceResolver.ResolvedReference::ordinal)
                .containsExactly(2, 1, 3);
        assertThat(bundle.references()).extracting(reference -> reference.image().assetId())
                .containsExactly(top.assetId(), person.assetId(), bottom.assetId());
        assertThat(bundle.references()).extracting(VisualReferenceResolver.ResolvedReference::token)
                .containsExactly("第二张", "第一张", "第三张");
    }

    @Test
    void doesNotBindFirstImageToTheLatestUploadWhenTheBatchIsUnknown() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        store.saveIncoming("user", "第一张", new byte[]{1}, "image/png");
        store.saveIncoming("user", "第二张", new byte[]{2}, "image/png");
        store.saveIncoming("user", "第三张", new byte[]{3}, "image/png");

        VisualReferenceResolver.ResolutionBundle bundle = new VisualReferenceResolver(store)
                .resolveAll("user", "把第一张图片里的上衣换掉");

        assertThat(bundle.status()).isEqualTo(VisualReferenceResolver.Status.AMBIGUOUS);
        assertThat(bundle.userMessage()).contains("第几张");
    }

    @Test
    void resolvesChineseOrdinalsInAnyOrderAndSupportsFourReferences() {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage first = store.saveIncoming("user", "参考1", new byte[]{1}, "image/png");
        LocalImageAssetStore.StoredImage second = store.saveIncoming("user", "参考2", new byte[]{2}, "image/png");
        LocalImageAssetStore.StoredImage third = store.saveIncoming("user", "参考3", new byte[]{3}, "image/png");
        LocalImageAssetStore.StoredImage fourth = store.saveIncoming("user", "参考4", new byte[]{4}, "image/png");

        VisualReferenceResolver.ResolutionBundle bundle = new VisualReferenceResolver(store)
                .resolveAll("user", "把第四张合成到第二张，第一张和第三张保持不变");

        assertThat(bundle.references()).extracting(VisualReferenceResolver.ResolvedReference::ordinal)
                .containsExactly(4, 2, 1, 3);
        assertThat(bundle.references()).extracting(reference -> reference.image().assetId())
                .containsExactly(fourth.assetId(), second.assetId(), first.assetId(), third.assetId());
    }

    @Test
    void reportsAssetStoreUnavailableInsteadOfTreatingAnExplicitImageAsMissing() {
        LocalImageAssetStore base = new LocalImageAssetStore(root);
        LocalImageAssetStore.StoredImage uploaded = base.saveIncoming(
                "user", "图片", new byte[]{1}, "image/png");
        LocalImageAssetStore failing = new LocalImageAssetStore(root) {
            @Override
            public Optional<StoredImage> latest(String userId, String assetId) {
                throw new IllegalStateException("asset store unavailable");
            }
        };

        VisualReferenceResolver.Resolution resolution = new VisualReferenceResolver(failing)
                .resolve("user", "请识别 " + uploaded.assetId());

        assertThat(resolution.status()).isEqualTo(VisualReferenceResolver.Status.UNAVAILABLE);
        assertThat(resolution.userMessage()).contains("暂时无法读取");
    }
}
