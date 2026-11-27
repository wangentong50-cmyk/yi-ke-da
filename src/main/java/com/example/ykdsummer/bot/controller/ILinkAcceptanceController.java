package com.example.ykdsummer.bot.controller;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.service.AiChatService;
import com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.bot.service.ILinkBotService;
import com.example.ykdsummer.admin.ilink.ManagedBotInstanceManager;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionDemoWardrobeSeedService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import jakarta.servlet.http.HttpServletRequest;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Explicitly enabled, loopback-only acceptance endpoint for replaying a real Agent turn and sending its result.
 * It is disabled by default and is not part of the normal user API.
 */
@RestController
@RequestMapping("/api/ilink/acceptance")
@ConditionalOnProperty(prefix = "app.ilink.acceptance", name = "enabled", havingValue = "true")
public class ILinkAcceptanceController {
    private static final Duration REPLAY_CONTEXT_MAX_AGE = Duration.ofMinutes(10);
    private final AiChatService ai;
    private final ILinkBotService bot;
    private final ObjectProvider<ManagedBotInstanceManager> managedInstances;
    private final ILinkReplyContextStore contexts;
    private final FashionDemoWardrobeSeedService wardrobeSeed;
    private final FashionWardrobeIngestionService wardrobeIngestion;
    private final FashionCoreService fashion;
    private final FashionDatasetCandidateService externalCandidates;
    private final FashionExternalSelectionStore externalSelections;
    private final LocalImageAssetStore imageAssets;
    private final FashionPersonTemplateService personTemplates;
    private final ImageAssetMetadataStore imageMetadata;
    private final JdbcTemplate jdbc;

    public ILinkAcceptanceController(
            AiChatService ai,
            ILinkBotService bot,
            ObjectProvider<ManagedBotInstanceManager> managedInstances,
            ILinkReplyContextStore contexts,
            FashionDemoWardrobeSeedService wardrobeSeed,
            FashionWardrobeIngestionService wardrobeIngestion,
            FashionCoreService fashion,
            FashionDatasetCandidateService externalCandidates,
            FashionExternalSelectionStore externalSelections,
            LocalImageAssetStore imageAssets,
            FashionPersonTemplateService personTemplates,
            ImageAssetMetadataStore imageMetadata,
            JdbcTemplate jdbc
    ) {
        this.ai = ai;
        this.bot = bot;
        this.managedInstances = managedInstances;
        this.contexts = contexts;
        this.wardrobeSeed = wardrobeSeed;
        this.wardrobeIngestion = wardrobeIngestion;
        this.fashion = fashion;
        this.externalCandidates = externalCandidates;
        this.externalSelections = externalSelections;
        this.imageAssets = imageAssets;
        this.personTemplates = personTemplates;
        this.imageMetadata = imageMetadata;
        this.jdbc = jdbc;
    }

    @PostMapping("/reanalyze-photo")
    public ResponseEntity<?> reanalyzePhoto(
            @RequestBody ReanalyzePhotoRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.imageAssetId() == null || request.imageAssetId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "imageAssetId 不能为空"));
        }
        FashionWardrobeIngestionService.IntakeResult result = wardrobeIngestion.analyzePhoto(
                request.userId(), request.imageAssetId(), request.imageVersion());
        return ResponseEntity.ok(Map.of(
                "summary", result.summary(),
                "reused", result.reusedExistingDrafts(),
                "candidateCount", result.candidates().size(),
                "candidates", result.candidates().stream().map(candidate -> Map.of(
                        "candidateId", candidate.id(),
                        "displayName", candidate.displayName(),
                        "categoryCode", candidate.categoryCode(),
                        "completeness", candidate.completenessStatus().name(),
                        "status", candidate.status().name())).toList()));
    }

    @PostMapping("/replay")
    public ResponseEntity<?> replay(@RequestBody ReplayRequest request, HttpServletRequest servletRequest) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.prompt() == null || request.prompt().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "prompt 不能为空"));
        }
        ILinkReplyContextStore.Snapshot context = contexts.findSnapshot(request.userId()).orElse(null);
        if (context == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "当前用户没有可用的近期 iLink 会话上下文"));
        }
        if (context.observedAt() == null
                || context.observedAt().isBefore(Instant.now().minus(REPLAY_CONTEXT_MAX_AGE))) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "message", "验收 replay 使用的 iLink 上下文已过期；请先让测试用户发送一条新消息，再重试。",
                    "contextObservedAt", String.valueOf(context.observedAt()),
                    "maxAgeSeconds", REPLAY_CONTEXT_MAX_AGE.toSeconds()));
        }
        AiChatService.AssistantAnswer answer = ai.answerRich(
                request.userId(), request.prompt(), List.of(), List.of());
        ILinkReplyContextStore.Snapshot latestContext = contexts.findSnapshot(request.userId()).orElse(context);
        DeliveryResult delivery = sendAnswer(request.userId(), latestContext.contextToken(), answer);
        return ResponseEntity.ok(Map.of(
                "sent", delivery.error().isBlank(),
                "availableImageCount", delivery.availableImageCount(),
                "sentImageCount", delivery.sentImageCount(),
                "deliveryError", delivery.error(),
                "text", answer.text(),
                "contextObservedAt", String.valueOf(latestContext.observedAt())));
    }

    /**
     * Runs the exact production Agent/tool chain without sending anything to
     * WeChat. This gives automated acceptance tests a real-model entry point
     * even when the iLink reply context has expired after a restart.
     */
    @PostMapping("/dry-run")
    public ResponseEntity<?> dryRun(@RequestBody DryRunRequest request, HttpServletRequest servletRequest) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.prompt() == null || request.prompt().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "prompt 不能为空"));
        }
        AgentExecutionModeContext.Mode mode = Boolean.TRUE.equals(request.shadowMode())
                ? AgentExecutionModeContext.Mode.SHADOW_READ_ONLY
                : AgentExecutionModeContext.Mode.LIVE;
        AiChatService.AssistantAnswer answer;
        try (var ignored = AgentExecutionModeContext.open(mode)) {
            if (Boolean.TRUE.equals(request.clearMemory()) && mode == AgentExecutionModeContext.Mode.LIVE) {
                ai.clear(request.userId());
            }
            answer = ai.answerRich(request.userId(), request.prompt(), List.of(), List.of());
        }
        List<Map<String, Object>> artifactSummary = answer.artifacts().stream()
                .map(artifact -> Map.<String, Object>of(
                        "type", artifact.type().name(),
                        "description", artifact.description() == null ? "" : artifact.description(),
                        "assetId", artifact.assetId() == null ? "" : artifact.assetId(),
                        "version", artifact.version(),
                        "byteCount", artifact.bytes() == null ? 0 : artifact.bytes().length))
                .toList();
        return ResponseEntity.ok(Map.of(
                "sent", false,
                "shadowMode", mode == AgentExecutionModeContext.Mode.SHADOW_READ_ONLY,
                "text", answer.text(),
                "artifactCount", artifactSummary.size(),
                "artifacts", artifactSummary,
                // Acceptance-only structured evidence.  HTTP 200 and text
                // alone are not a business pass: the evaluator must see which
                // real tool/retrieval/task proofs were produced this turn.
                "toolEvidence", answer.toolEvidence().stream().map(evidence -> Map.of(
                        "kind", evidence.kind(),
                        "toolName", evidence.toolName(),
                        "state", evidence.state(),
                        "count", evidence.count())).toList()));
    }

    @PostMapping("/seed-wardrobe")
    public ResponseEntity<?> seedWardrobe(@RequestBody SeedRequest request, HttpServletRequest servletRequest) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        String contextToken = contexts.find(request.userId()).orElse(null);
        if (contextToken == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "当前用户没有可用的近期 iLink 会话上下文"));
        }
        FashionDemoWardrobeSeedService.SeedResult result = wardrobeSeed.seedThreeOutfits(request.userId());
        int sentImageCount = 0;
        String deliveryError = "";
        outer:
        for (FashionDemoWardrobeSeedService.SeededOutfit outfit : result.outfits()) {
            for (FashionDemoWardrobeSeedService.SeededGarment garment : List.of(outfit.top(), outfit.bottom())) {
                try {
                    bot.sendImage(request.userId(), contextToken, garment.imageBytes());
                    sentImageCount++;
                } catch (RuntimeException failure) {
                    deliveryError = safeDeliveryError(failure);
                    break outer;
                }
            }
        }
        if (deliveryError.isBlank()) {
            try {
                bot.sendText(request.userId(), contextToken,
                        "已为验收测试加入 3 套、共 " + result.addedGarmentCount()
                                + " 件带真实图片的衣柜单品。它们复制自外部候选库，并明确标记为测试数据；"
                                + "现在可以测试“查看我的衣柜图片”“用衣柜里的衣服搭一套”。");
            } catch (RuntimeException failure) {
                deliveryError = safeDeliveryError(failure);
            }
        }
        return ResponseEntity.ok(Map.of(
                "sent", deliveryError.isBlank(),
                "sentImageCount", sentImageCount,
                "deliveryError", deliveryError,
                "outfitCount", result.outfits().size(),
                "garmentCount", result.addedGarmentCount(),
                "names", result.outfits().stream()
                        .flatMap(outfit -> java.util.stream.Stream.of(
                                outfit.top().displayName(), outfit.bottom().displayName()))
                        .toList()));
    }

    /**
     * Creates an isolated acceptance account from existing test fixtures. This
     * endpoint is deliberately available only with the loopback acceptance
     * profile; it is never part of the production WeChat API.
     */
    @PostMapping("/bootstrap-fixture")
    public ResponseEntity<?> bootstrapFixture(
            @RequestBody BootstrapFixtureRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.targetUserId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.sourceAppUserId() == null || request.sourceAppUserId() < 1) {
            return ResponseEntity.badRequest().body(Map.of("message", "sourceAppUserId 不能为空"));
        }
        String sourceUserId = jdbc.queryForObject(
                "SELECT external_user_id FROM app_users WHERE id = ?", String.class, request.sourceAppUserId());
        if (sourceUserId == null || sourceUserId.isBlank()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "源测试账号不存在"));
        }
        FashionDemoWardrobeSeedService.SeedResult seeded = wardrobeSeed.seedThreeOutfits(request.targetUserId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("targetUserId", request.targetUserId());
        result.put("garmentCount", seeded.addedGarmentCount());
        result.put("outfitCount", seeded.outfits().size());
        result.put("templateCopied", false);
        personTemplates.active(sourceUserId).ifPresent(source ->
                imageAssets.find(sourceUserId, source.sourceAssetId(), source.sourceAssetVersion()).ifPresent(image -> {
                    byte[] bytes = imageAssets.readBytes(image);
                    LocalImageAssetStore.StoredImage copied = imageAssets.saveIncoming(
                            request.targetUserId(), "验收隔离夹具真人模板：" + source.displayName(), bytes, image.mediaType());
                    imageMetadata.record(request.targetUserId(), copied,
                            imageAssets instanceof com.example.ykdsummer.ai.service.OssImageAssetStore ? "oss" : "local");
                    FashionPersonTemplateService.SaveResult saved = personTemplates.saveFromPhoto(
                            request.targetUserId(), copied.assetId(), copied.version(), "验收隔离真人模板");
                    result.put("templateCopied", saved.saved());
                    result.put("templateAssessment", saved.assessment().status().name());
                }));
        return ResponseEntity.ok(result);
    }

    /** Seeds the isolated 60-item personal wardrobe used by the real-user pilot. */
    @PostMapping("/seed-wardrobe-fixture")
    public ResponseEntity<?> seedWardrobeFixture(
            @RequestBody WardrobeFixtureRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.marker() == null || request.marker().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "marker 不能为空"));
        }
        FashionDemoWardrobeSeedService.FixtureResult result =
                wardrobeSeed.seedWardrobeFixture(request.userId(), request.marker());
        return ResponseEntity.ok(Map.of(
                "userId", request.userId(),
                "marker", result.marker(),
                "beforeActiveCount", result.existingWardrobeCount(),
                "addedGarmentCount", result.addedGarmentCount(),
                "addedByRole", result.addedByRole(),
                "itemIds", result.itemIds()));
    }

    /** Archives only the marked pilot fixture and leaves the user's original rows untouched. */
    @PostMapping("/archive-wardrobe-fixture")
    public ResponseEntity<?> archiveWardrobeFixture(
            @RequestBody WardrobeFixtureRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.marker() == null || request.marker().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "marker 不能为空"));
        }
        int archived = jdbc.update("""
                UPDATE fashion_wardrobe_items i
                JOIN app_users u ON u.id = i.app_user_id
                SET i.item_status = 'ARCHIVED', i.updated_at = CURRENT_TIMESTAMP
                WHERE u.external_user_id = ? AND i.item_status = 'ACTIVE'
                  AND i.notes LIKE ?
                """, request.userId(), "%fixtureMarker=" + request.marker() + "%");
        return ResponseEntity.ok(Map.of("userId", request.userId(), "marker", request.marker(), "archivedCount", archived));
    }

    @PostMapping("/wardrobe-snapshot")
    public ResponseEntity<?> wardrobeSnapshot(
            @RequestBody SnapshotRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        var items = fashion.activeWardrobeItems(request.userId(), 100);
        return ResponseEntity.ok(Map.of(
                "itemCount", items.size(),
                "items", items.stream().map(item -> {
                    var image = fashion.primaryWardrobeImage(request.userId(), item.id());
                    var stored = image.flatMap(value ->
                            imageAssets.find(request.userId(), value.assetId(), value.version()));
                    byte[] bytes = stored.map(imageAssets::readBytes).orElseGet(() -> new byte[0]);
                    Map<String, Object> snapshot = new LinkedHashMap<>();
                    snapshot.put("id", item.id());
                    snapshot.put("displayName", item.displayName());
                    snapshot.put("parentCategoryCode", item.parentCategoryCode());
                    snapshot.put("categoryCode", item.categoryCode());
                    snapshot.put("colorPrimary", item.colorPrimary());
                    snapshot.put("sourceType", item.source());
                    snapshot.put("hasPrimaryImage", image.isPresent());
                    snapshot.put("assetId", image.map(value -> value.assetId()).orElse(""));
                    snapshot.put("assetVersion", image.map(value -> value.version()).orElse(0));
                    snapshot.put("imageByteCount", bytes.length);
                    snapshot.put("imageSha256", bytes.length == 0 ? "" : sha256(bytes));
                    return snapshot;
                }).toList()));
    }

    /**
     * Acceptance-only equivalent of quoting a bot-sent external garment image.
     * Normal WeChat traffic establishes the same anchor from the quoted image
     * SHA through {@code ILinkReplyService}; this endpoint keeps real-model
     * regression deterministic without fabricating an inbound iLink payload.
     */
    @PostMapping("/select-external-anchor")
    public ResponseEntity<?> selectExternalAnchor(
            @RequestBody ExternalAnchorRequest request, HttpServletRequest servletRequest
    ) {
        ResponseEntity<?> rejected = validateLocal(request == null ? null : request.userId(), servletRequest);
        if (rejected != null) return rejected;
        if (request.candidateCode() == null || request.candidateCode().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "candidateCode 不能为空"));
        }
        var candidate = externalCandidates.findByCandidateCode(request.candidateCode()).orElse(null);
        if (candidate == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "外部候选不存在或已退出纯净数据集"));
        }
        Instant now = Instant.now();
        externalSelections.selectAnchor(request.userId(), new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", candidate.candidateCode(), candidate.sourceLookCode(),
                candidate.sourceLookId(), candidate.sourceItemIndex(), candidate.imageSha256(),
                candidate.imageAssetId(), candidate.imageAssetVersion(), 1, now, now.plusSeconds(1800)));
        return ResponseEntity.ok(Map.of(
                "selected", true,
                "candidateCode", candidate.candidateCode(),
                "displayName", candidate.displayName(),
                "categoryCode", candidate.categoryCode(),
                "hasImage", !candidate.imageAssetId().isBlank()));
    }

    private DeliveryResult sendAnswer(String userId, String contextToken, AiChatService.AssistantAnswer answer) {
        List<AiArtifact> imageArtifacts = answer.artifacts().stream()
                .filter(artifact -> artifact != null && artifact.type() == AiArtifact.Type.IMAGE
                        && artifact.bytes() != null && artifact.bytes().length > 0)
                .toList();
        int availableImageCount = imageArtifacts.size();
        int sentImageCount = 0;
        for (AiArtifact artifact : imageArtifacts) {
            try {
                sendImage(userId, contextToken, artifact.bytes());
                sentImageCount++;
            } catch (RuntimeException failure) {
                return new DeliveryResult(availableImageCount, sentImageCount, safeDeliveryError(failure));
            }
        }
        if (answer.text() != null && !answer.text().isBlank()) {
            try {
                sendText(userId, contextToken, answer.text());
            } catch (RuntimeException failure) {
                return new DeliveryResult(availableImageCount, sentImageCount, safeDeliveryError(failure));
            }
        }
        return new DeliveryResult(availableImageCount, sentImageCount, "");
    }

    private void sendImage(String userId, String contextToken, byte[] bytes) {
        ManagedBotInstanceManager managed = managedInstances == null ? null : managedInstances.getIfAvailable();
        if (managed != null && managed.sendImage(userId, contextToken, bytes)) return;
        bot.sendImage(userId, contextToken, bytes);
    }

    private void sendText(String userId, String contextToken, String text) {
        ManagedBotInstanceManager managed = managedInstances == null ? null : managedInstances.getIfAvailable();
        if (managed != null && managed.sendText(userId, contextToken, text)) return;
        bot.sendText(userId, contextToken, text);
    }

    private static String safeDeliveryError(RuntimeException failure) {
        if (failure == null) return "unknown delivery failure";
        String message = failure.getMessage();
        return failure.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message.strip());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static ResponseEntity<?> validateLocal(String userId, HttpServletRequest request) {
        String remote = request == null ? "" : request.getRemoteAddr();
        if (!("127.0.0.1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote) || "::1".equals(remote))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", "该验收接口仅允许本机调用"));
        }
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "userId 不能为空"));
        }
        return null;
    }

    public record ReplayRequest(String userId, String prompt) { }
    public record DryRunRequest(String userId, String prompt, Boolean clearMemory, Boolean shadowMode) { }
    public record SeedRequest(String userId) { }
    public record BootstrapFixtureRequest(String targetUserId, Long sourceAppUserId) { }
    public record WardrobeFixtureRequest(String userId, String marker) { }
    public record ReanalyzePhotoRequest(String userId, String imageAssetId, Integer imageVersion) { }
    public record SnapshotRequest(String userId) { }
    public record ExternalAnchorRequest(String userId, String candidateCode) { }
    private record DeliveryResult(int availableImageCount, int sentImageCount, String error) { }
}
