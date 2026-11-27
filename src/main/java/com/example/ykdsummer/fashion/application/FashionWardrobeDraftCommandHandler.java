package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.GarmentCutoutTask;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.domain.FashionRequestIntent;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * Handles unambiguous natural-language changes to the single garment draft currently awaiting confirmation.
 *
 * <p>The Agent still owns the general tool-calling workflow. This narrow guard prevents a conversational model
 * from claiming that a clearly requested garment revision was submitted when no durable task was created.</p>
 */
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionWardrobeDraftCommandHandler {
    private static final Logger log = LoggerFactory.getLogger(FashionWardrobeDraftCommandHandler.class);
    private static final Pattern REVISION_REQUEST = Pattern.compile(
            "(?is).*(加长|改长|变长|延长|加一点长度|加点长度|短一点|改短|变短|缩短|"
                    + "变瘦|改瘦|瘦一点|变窄|改窄|窄一点|变宽|改宽|宽一点|颜色改|改颜色|"
                    + "调整颜色|修改颜色|改.{0,4}版型|调整.{0,4}版型|版型.{0,4}(改|调整)|"
                    + "(修改|调整|优化|修正).{0,4}(衣长|裤长|袖长|边缘|轮廓|背景)|"
                    + "(衣长|裤长|袖长|边缘|轮廓|背景).{0,4}(修改|调整|优化|修正)|"
                    + "重新裁|裁一下|重新抠|重新提取|抠图改|继续改|再改).*"
    );
    private static final Pattern ORIGINAL_PHOTO_SOURCE = Pattern.compile(
            "(?is).*(原图|原始图片|原始照片|上传的照片|最初照片|重新抠|重新提取|重新裁).*"
    );
    private static final Pattern AMBIGUOUS_ORIGINAL_WORD = Pattern.compile("(?is).*原版.*");
    private static final Pattern CURRENT_DRAFT_SOURCE = Pattern.compile(
            "(?is).*(这一版|这版|当前版|最新版|刚才那版|刚生成的|继续改|再改|再短|再长|再窄|再宽).*"
    );
    private static final Pattern PREVIOUS_DRAFT_SOURCE = Pattern.compile("(?is).*(上一版|前一版).*");
    private static final Pattern NUMBERED_DRAFT_SOURCE = Pattern.compile(
            "(?is)(?:基于|按|用|从)?(?:第([一二三四五六七八九十])版|第?(\\d{1,2})版)"
    );
    private static final Set<String> SHORT_AFFIRMATIVES = Set.of(
            "嗯", "嗯嗯", "好", "好的", "好呀", "好哒", "可以", "可以的", "行", "行啊", "确认", "确认一下",
            "同意", "要", "就这个", "就它", "开始吧", "弄吧", "做吧", "没问题",
            "ok", "okay", "yes", "y", "yeah", "yep", "sure", "confirm"
    );
    private static final Pattern EXPLICIT_WARDROBE_CONFIRMATION = Pattern.compile(
            "(?is).*(确认|加入|放入|放进|放到|存入).*(衣橱|衣柜|橱窗).*"
    );
    private static final Pattern ALL_SELECTION_CONFIRMATION = Pattern.compile(
            "(?is).*(都要|全都要|全部要|都提取|全部提取|都处理|全部处理|两件都|这些都|一起提取|全选).*"
    );
    private static final Pattern STATUS_REQUEST = Pattern.compile(
            "(?is).*(好了吗|好了么|好了嘛|完成了吗|完成了么|完成了嘛|处理完了吗|"
                    + "图片呢|草稿呢|抠图呢|进度|处理到哪|处理怎么样|还在处理|生成怎么样).*"
    );

    private final FashionWardrobeIngestionService ingestion;

    public FashionWardrobeDraftCommandHandler(FashionWardrobeIngestionService ingestion) {
        this.ingestion = ingestion;
    }

    /**
     * Returns empty when the request is not explicit enough, or when several pending garments require a choice.
     * The caller then delegates the turn to the normal Agent flow.
     */
    public Optional<String> handle(String externalUserId, String message) {
        Optional<String> revision = handleExplicitRevision(externalUserId, message);
        if (revision.isPresent()) return revision;
        if (externalUserId == null || externalUserId.isBlank() || message == null) {
            return Optional.empty();
        }
        String request = message.strip();
        if (STATUS_REQUEST.matcher(request).matches()) {
            return handleStatusRequest(externalUserId);
        }
        if (ALL_SELECTION_CONFIRMATION.matcher(request).matches()) {
            return handleAllSelection(externalUserId);
        }
        Optional<String> namedSelection = handleNamedSelection(externalUserId, request);
        if (namedSelection.isPresent()) return namedSelection;
        if (!isAffirmativeConfirmation(request)) return Optional.empty();

        List<ClothingCandidate> finalCandidates = ingestion.awaitingFinalConfirmationCandidates(externalUserId);
        List<ClothingCandidate> selectionCandidates = ingestion.pendingSelectionCandidates(externalUserId);
        if (finalCandidates.size() + selectionCandidates.size() > 1) return Optional.empty();
        if (finalCandidates.isEmpty() && selectionCandidates.isEmpty()) {
            return Optional.empty();
        }
        if (finalCandidates.size() == 1) {
            ClothingCandidate candidate = finalCandidates.getFirst();
            List<GarmentDraftVersion> versions = ingestion.draftVersions(externalUserId, candidate.id());
            Integer requestedVersion = draftVersion(request);
            if (requestedVersion == null && request.contains("原版")) requestedVersion = 1;
            if (requestedVersion != null) {
                int selectedVersion = requestedVersion;
                if (versions.stream().noneMatch(version -> version.versionNumber() == selectedVersion)) {
                    return Optional.of("没有找到第" + selectedVersion + "版草稿。当前可选："
                            + versionChoices(versions) + "。");
                }
                ingestion.confirmCandidate(externalUserId, candidate.id(), selectedVersion);
                log.info("Fashion garment version confirmation submitted, user={}, candidate={}, version={}",
                        anonymize(externalUserId), candidate.id(), selectedVersion);
                return Optional.of("这件衣物的第" + selectedVersion + "版已加入你的衣橱。");
            }
            if (versions.size() > 1) {
                return Optional.of("这件衣物有多个草稿版本，请明确说“确认第几版加入衣橱”："
                        + versionChoices(versions) + "。");
            }
            ingestion.confirmCandidate(externalUserId, candidate.id());
            log.info("Fashion garment final confirmation submitted, user={}, candidate={}", anonymize(externalUserId), candidate.id());
            return Optional.of("这件衣物已加入你的衣橱。");
        }
        ClothingCandidate candidate = selectionCandidates.getFirst();
        ingestion.selectCandidatesForCutout(externalUserId, List.of(candidate.id()));
        log.info("Fashion garment cutout submitted from confirmation, user={}, candidate={}", anonymize(externalUserId), candidate.id());
        return Optional.of("已提交这件衣物的抠图草稿生成。完成后会自动把图片和属性发给你确认。");
    }

    /**
     * True for a follow-up that can be resolved from durable wardrobe workflow state.
     * A new image request still goes through the Agent's visual tools, while confirmations,
     * status checks and explicit candidate selections must reach this state machine even when
     * the image was hydrated from a previous turn.
     */
    public static boolean isDeterministicFollowUp(String message) {
        if (message == null || message.isBlank()) return false;
        String request = message.strip();
        if (STATUS_REQUEST.matcher(request).matches()
                || ALL_SELECTION_CONFIRMATION.matcher(request).matches()
                || EXPLICIT_WARDROBE_CONFIRMATION.matcher(request).matches()
                || isAffirmativeConfirmation(request)) {
            return true;
        }
        FashionRequestIntent intent = FashionRequestIntent.parse(request);
        return intent.action() == FashionRequestIntent.Action.EXTRACT
                && intent.entity() != FashionRequestIntent.Entity.UNKNOWN;
    }

    private Optional<String> handleNamedSelection(String externalUserId, String request) {
        FashionRequestIntent intent = FashionRequestIntent.parse(request);
        if (intent.action() != FashionRequestIntent.Action.EXTRACT
                && intent.action() != FashionRequestIntent.Action.SAVE
                || intent.entity() == FashionRequestIntent.Entity.UNKNOWN
                || intent.entity() == FashionRequestIntent.Entity.GARMENT) {
            return Optional.empty();
        }
        String requestedColor = requestedColor(request);
        if (intent.action() == FashionRequestIntent.Action.SAVE) {
            List<ClothingCandidate> finalCandidates = ingestion.awaitingFinalConfirmationCandidates(externalUserId);
            List<ClothingCandidate> finalMatches = matchingCandidates(finalCandidates, intent, requestedColor);
            if (finalMatches.size() == 1) {
                return confirmNamedCandidate(externalUserId, request, finalMatches.getFirst());
            }
            if (finalMatches.size() > 1) {
                return disambiguation(finalMatches, intent);
            }

            // A named “加入衣橱” request may arrive before the cutout is generated. Keep the
            // candidate lineage and submit only the requested item; never re-analyze currentImage.
            List<ClothingCandidate> pending = ingestion.latestPendingSelectionBatch(externalUserId);
            List<ClothingCandidate> pendingMatches = matchingCandidates(pending, intent, requestedColor);
            if (pendingMatches.size() == 1) {
                return submitNamedCandidate(externalUserId, pendingMatches.getFirst());
            }
            if (pendingMatches.size() > 1) {
                return disambiguation(pendingMatches, intent);
            }
            return Optional.of("上一轮识别的衣物里暂时没有找到明确的" + intent.entityLabel()
                    + "。请重新发送原始服装图片，我会先识别候选，再按你指定的单品处理。");
        }

        List<ClothingCandidate> pending = ingestion.latestPendingSelectionBatch(externalUserId);
        if (pending.isEmpty()) return Optional.empty();
        List<ClothingCandidate> matches = matchingCandidates(pending, intent, requestedColor);
        if (matches.size() == 1) {
            return submitNamedCandidate(externalUserId, matches.getFirst());
        }
        if (matches.isEmpty()) {
            return Optional.of("刚才识别的这批衣物中没有找到明确的" + intent.entityLabel()
                    + "候选。请重新发送包含目标衣物的清晰图片。");
        }
        return disambiguation(matches, intent);
    }

    private Optional<String> confirmNamedCandidate(String externalUserId, String request, ClothingCandidate candidate) {
        List<GarmentDraftVersion> versions = ingestion.draftVersions(externalUserId, candidate.id());
        Integer requestedVersion = draftVersion(request);
        if (requestedVersion == null && request.contains("原版")) requestedVersion = 1;
        if (requestedVersion != null) {
            int selectedVersion = requestedVersion;
            if (versions.stream().noneMatch(version -> version.versionNumber() == selectedVersion)) {
                return Optional.of(candidateName(candidate) + "没有找到第" + selectedVersion + "版草稿。当前可选："
                        + versionChoices(versions) + "。");
            }
            ingestion.confirmCandidate(externalUserId, candidate.id(), selectedVersion);
            log.info("Fashion named garment final confirmation submitted, user={}, candidate={}, version={}",
                    anonymize(externalUserId), candidate.id(), selectedVersion);
            return Optional.of(candidateName(candidate) + "的第" + selectedVersion + "版已加入你的衣橱。");
        }
        if (versions.size() > 1) {
            return Optional.of(candidateName(candidate) + "有多个草稿版本，请明确说“确认第几版加入衣橱”："
                    + versionChoices(versions) + "。");
        }
        ingestion.confirmCandidate(externalUserId, candidate.id());
        log.info("Fashion named garment final confirmation submitted, user={}, candidate={}",
                anonymize(externalUserId), candidate.id());
        return Optional.of(candidateName(candidate) + "已加入你的衣橱。");
    }

    private Optional<String> submitNamedCandidate(String externalUserId, ClothingCandidate candidate) {
        ingestion.selectCandidatesForCutout(externalUserId, List.of(candidate.id()));
        log.info("Fashion named garment cutout submitted, user={}, candidate={}, entity={}",
                anonymize(externalUserId), candidate.id(), candidate.categoryCode());
        return Optional.of("已按你的要求提交" + candidateName(candidate)
                + "的抠图任务。任务已写入数据库，完成后会自动发送草稿图和属性供你确认。");
    }

    private static List<ClothingCandidate> matchingCandidates(
            List<ClothingCandidate> candidates,
            FashionRequestIntent intent,
            String requestedColor
    ) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        return candidates.stream()
                .filter(intent::matchesCandidate)
                .filter(candidate -> requestedColor.isBlank() || requestedColor.equals(candidateColor(candidate)))
                .toList();
    }

    private static Optional<String> disambiguation(List<ClothingCandidate> matches, FashionRequestIntent intent) {
        String choices = matches.stream().map(FashionWardrobeDraftCommandHandler::candidateName)
                .distinct().reduce((left, right) -> left + "、" + right).orElse(intent.entityLabel());
        return Optional.of("识别到多个" + intent.entityLabel() + "候选：" + choices
                + "。请再说明颜色或位置，我不会替你猜选哪一件。");
    }

    private static String requestedColor(String request) {
        String text = request == null ? "" : request;
        if (text.contains("米白")) return "米白色";
        if (text.contains("白色") || text.contains("白")) return "白色";
        if (text.contains("浅灰") || text.contains("花灰")) return "灰色";
        if (text.contains("灰色") || text.contains("灰")) return "灰色";
        if (text.contains("藏青") || text.contains("深蓝")) return "藏青色";
        if (text.contains("牛仔蓝") || text.contains("浅蓝")) return "浅蓝色";
        if (text.contains("蓝色") || text.contains("蓝")) return "蓝色";
        if (text.contains("黑色") || text.contains("黑")) return "黑色";
        if (text.contains("棕色") || text.contains("棕")) return "棕色";
        if (text.contains("卡其")) return "卡其色";
        if (text.contains("红色") || text.contains("红")) return "红色";
        if (text.contains("绿色") || text.contains("绿")) return "绿色";
        if (text.contains("黄色") || text.contains("黄")) return "黄色";
        return "";
    }

    private static String candidateColor(ClothingCandidate candidate) {
        String label = FashionItemNamer.colorLabel(candidate.colorPrimary());
        return label.isBlank() ? candidate.colorPrimary() == null ? "" : candidate.colorPrimary() : label;
    }

    private Optional<String> handleAllSelection(String externalUserId) {
        List<ClothingCandidate> selectionCandidates = ingestion.latestPendingSelectionBatch(externalUserId);
        List<ClothingCandidate> finalCandidates = latestSourceBatch(
                ingestion.awaitingFinalConfirmationCandidates(externalUserId));
        if (!selectionCandidates.isEmpty() && !finalCandidates.isEmpty()) {
            return Optional.of("当前既有待提取衣物，也有已完成待确认的草稿。请说明是“全部提取”，还是“全部加入衣橱”。");
        }
        if (!selectionCandidates.isEmpty()) {
            List<String> candidateIds = selectionCandidates.stream().map(ClothingCandidate::id).toList();
            List<GarmentCutoutTask> tasks = ingestion.selectCandidatesForCutout(externalUserId, candidateIds);
            log.info("Fashion garment batch cutout submitted from explicit all-selection, user={}, candidates={}, tasks={}",
                    anonymize(externalUserId), candidateIds.size(), tasks.size());
            return Optional.of("已真实提交 " + tasks.size()
                    + " 件衣物的抠图任务。任务记录已写入数据库，完成后会逐件自动发送草稿图和属性供你确认。");
        }
        if (!finalCandidates.isEmpty()) {
            return Optional.of("这批衣物的草稿已经生成，但“都要”还不能确定你是否对每张草稿都满意。"
                    + "请明确说“全部加入衣橱”，或逐张提出修改。");
        }
        return Optional.empty();
    }

    private Optional<String> handleStatusRequest(String externalUserId) {
        List<ClothingCandidate> candidates = ingestion.latestActiveWorkflowBatch(externalUserId);
        if (candidates.isEmpty()) return Optional.empty();
        StringBuilder reply = new StringBuilder("我刚查询了数据库里的真实衣物任务状态：");
        for (ClothingCandidate candidate : candidates) {
            reply.append("\n- ").append(candidateName(candidate)).append("：")
                    .append(candidateStatus(externalUserId, candidate));
        }
        return Optional.of(reply.toString());
    }

    private String candidateStatus(String externalUserId, ClothingCandidate candidate) {
        Optional<GarmentCutoutTask> latestTask = ingestion.latestCutoutTask(externalUserId, candidate.id());
        if (latestTask.isPresent()) {
            GarmentCutoutTask task = latestTask.orElseThrow();
            return switch (task.status()) {
                case PENDING -> "任务已真实提交，当前正在排队，尚未开始生成。";
                case PROCESSING -> "任务已真实提交，当前正在生成图片。";
                case SUCCEEDED -> "最近一次任务已完成，草稿图片已经生成。";
                case FAILED -> "最近一次任务生成失败，目前没有继续在后台处理，可以重新提交。";
                case CANCELLED -> "最近一次任务已取消，目前没有继续处理。";
                case EXPIRED -> "最近一次任务已过期，目前没有继续处理。";
            };
        }
        return switch (candidate.status()) {
            case PENDING_SELECTION -> "尚未提交抠图任务，仍在等待你确认要提取。";
            case AWAITING_FINAL_CONFIRMATION -> "草稿已经生成，正在等待你确认是否加入衣橱。";
            case FINAL_CONFIRMED -> "已经确认并加入衣橱。";
            case RETAKE_REQUIRED -> "还没有提交任务，需要补充更清晰或更完整的图片。";
            case FAILED -> "当前没有运行中的任务，最近处理失败，可以重新提交。";
            case REJECTED, EXPIRED -> "当前没有运行中的任务。";
            case CUTOUT_SUBMITTED -> "数据库状态异常：候选标记为已提交，但没有找到对应任务；系统不会假装仍在处理。";
        };
    }

    private static List<ClothingCandidate> latestSourceBatch(List<ClothingCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        ClothingCandidate latest = candidates.stream()
                .max(java.util.Comparator.comparing(
                        value -> value.createdAt() == null ? java.time.Instant.EPOCH : value.createdAt()))
                .orElseThrow();
        return candidates.stream()
                .filter(candidate -> candidate.sourceAssetVersionId() == latest.sourceAssetVersionId())
                .sorted(java.util.Comparator.comparingInt(ClothingCandidate::candidateIndex))
                .toList();
    }

    private static String candidateName(ClothingCandidate candidate) {
        return FashionItemNamer.nameFor(candidate.categoryCode(), candidate.colorPrimary(),
                candidate.displayName() + " " + candidate.analysisAttributesJson(), candidate.fitCode(), "");
    }

    /**
     * Executes only explicit garment-image revisions. This can run before the Agent because it never interprets a
     * short conversational acknowledgement as confirmation and asks instead of guessing when the source is unclear.
     */
    public Optional<String> handleExplicitRevision(String externalUserId, String message) {
        if (externalUserId == null || externalUserId.isBlank() || message == null) {
            return Optional.empty();
        }
        String request = message.strip();
        if (REVISION_REQUEST.matcher(request).matches()) {
            List<ClothingCandidate> candidates = ingestion.awaitingFinalConfirmationCandidates(externalUserId);
            if (candidates.size() != 1) return Optional.empty();
            ClothingCandidate candidate = candidates.getFirst();
            if (ORIGINAL_PHOTO_SOURCE.matcher(request).matches()) {
                List<GarmentDraftVersion> versions = ingestion.draftVersions(externalUserId, candidate.id());
                int outputVersion = nextVersionNumber(versions);
                ingestion.retryCutout(externalUserId, candidate.id(), request);
                log.info("Fashion garment recut submitted from original photo, user={}, candidate={}",
                        anonymize(externalUserId), candidate.id());
                return Optional.of("已基于原始上传照片提交第" + outputVersion
                        + "版生成。已有草稿会保留，完成后会自动发送新版本。");
            }
            List<GarmentDraftVersion> versions = ingestion.draftVersions(externalUserId, candidate.id());
            if (AMBIGUOUS_ORIGINAL_WORD.matcher(request).matches()) {
                return Optional.of(sourceQuestion(versions));
            }
            Integer requestedVersion = draftVersion(request);
            if (requestedVersion == null && PREVIOUS_DRAFT_SOURCE.matcher(request).matches()) {
                requestedVersion = previousDraftVersion(versions);
                if (requestedVersion == null) return Optional.of(sourceQuestion(versions));
            }
            if (requestedVersion != null) {
                int outputVersion = nextVersionNumber(versions);
                ingestion.reviseDraft(externalUserId, candidate.id(), requestedVersion, request);
                log.info("Fashion garment draft revision submitted, user={}, candidate={}, sourceVersion={}",
                        anonymize(externalUserId), candidate.id(), requestedVersion);
                return Optional.of("已提交基于第" + requestedVersion + "版草稿生成第" + outputVersion
                        + "版。旧版本会保留，完成后会自动发送新版本。");
            }
            if (CURRENT_DRAFT_SOURCE.matcher(request).matches()) {
                int sourceVersion = currentVersionNumber(versions);
                int outputVersion = nextVersionNumber(versions);
                ingestion.reviseDraft(externalUserId, candidate.id(), sourceVersion, request);
                log.info("Fashion garment draft revision submitted, user={}, candidate={}, sourceVersion=current",
                        anonymize(externalUserId), candidate.id());
                return Optional.of("已提交基于当前第" + sourceVersion + "版草稿生成第" + outputVersion
                        + "版。旧版本会保留，完成后会自动发送新版本。");
            }
            return Optional.of(sourceQuestion(versions));
        }
        return Optional.empty();
    }

    private static String anonymize(String userId) {
        return Integer.toHexString(userId.hashCode());
    }

    /**
     * Short confirmations are intentionally accepted only after the caller proves there is one durable candidate.
     * This makes "OK" pleasant in chat without treating arbitrary messages as an irreversible wardrobe action.
     */
    private static boolean isAffirmativeConfirmation(String value) {
        String normalized = value == null ? "" : value.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，,。.!！?？~～]+", "");
        if (normalized.isBlank() || normalized.contains("不要") || normalized.contains("别")
                || normalized.contains("不行") || normalized.contains("先不") || normalized.contains("算了")) {
            return false;
        }
        return SHORT_AFFIRMATIVES.contains(normalized)
                || EXPLICIT_WARDROBE_CONFIRMATION.matcher(normalized).matches();
    }

    private static Integer draftVersion(String request) {
        Matcher matcher = NUMBERED_DRAFT_SOURCE.matcher(request == null ? "" : request);
        if (!matcher.find()) return null;
        String value = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return switch (value) {
                case "一" -> 1;
                case "二" -> 2;
                case "三" -> 3;
                case "四" -> 4;
                case "五" -> 5;
                case "六" -> 6;
                case "七" -> 7;
                case "八" -> 8;
                case "九" -> 9;
                case "十" -> 10;
                default -> null;
            };
        }
    }

    private static Integer previousDraftVersion(List<GarmentDraftVersion> versions) {
        if (versions == null || versions.size() < 2) return null;
        int current = versions.stream().filter(GarmentDraftVersion::current)
                .mapToInt(GarmentDraftVersion::versionNumber).findFirst()
                .orElseGet(() -> versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElse(0));
        java.util.OptionalInt previous = versions.stream().mapToInt(GarmentDraftVersion::versionNumber)
                .filter(value -> value < current).max();
        return previous.isPresent() ? previous.getAsInt() : null;
    }

    private static String sourceQuestion(List<GarmentDraftVersion> versions) {
        int current = versions == null ? 0 : versions.stream().filter(GarmentDraftVersion::current)
                .mapToInt(GarmentDraftVersion::versionNumber).findFirst()
                .orElseGet(() -> versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElse(0));
        String draft = current > 0 ? "当前第" + current + "版草稿" : "已有草稿";
        return "这次要基于原始上传照片重新生成，还是基于" + draft + "继续修改？也可以直接说“基于第一版改”。";
    }

    private static int currentVersionNumber(List<GarmentDraftVersion> versions) {
        if (versions == null || versions.isEmpty()) {
            throw new IllegalStateException("No completed garment draft is available for editing");
        }
        return versions.stream().filter(GarmentDraftVersion::current)
                .mapToInt(GarmentDraftVersion::versionNumber).findFirst()
                .orElseGet(() -> versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElseThrow());
    }

    private static int nextVersionNumber(List<GarmentDraftVersion> versions) {
        return versions == null ? 1
                : versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElse(0) + 1;
    }

    private static String versionChoices(List<GarmentDraftVersion> versions) {
        return versions.stream().map(version -> "第" + version.versionNumber() + "版")
                .reduce((left, right) -> left + "、" + right).orElse("暂无可选版本");
    }
}
