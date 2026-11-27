package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.ArrayList;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Buttons bind exact garments recognized by vision, never words extracted from chat text. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontOwnClothesService {
    private static final String PREFIX = "OWN_MATCH|";
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final LocalChatIngressService ingress;
    private volatile com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService preparation;
    private StorefrontSearchSheetStore searchSheets;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSearchSheets(StorefrontSearchSheetStore value) { searchSheets=value; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPreparation(com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService service) {
        preparation = service;
    }

    public StorefrontOwnClothesService(TemporaryGarmentReferenceStore references, LocalImageAssetStore images,
                                      LocalChatIngressService ingress) {
        this.references = references;
        this.images = images;
        this.ingress = ingress;
    }

    public List<QuickAction> choices(String userId, List<AiImage> currentPhotos) {
        var hashes = currentPhotos.stream().map(photo -> hash(photo.bytes())).toList();
        var active = references.active(userId, images);
        // Several uploads of the same bytes can have different IDs. Choose one
        // version-bound analysis per photo, never merge its physical garments
        // with a historical analysis of an alias of that photo.
        // Exact, owned references are authoritative. Historical listing limits or
        // OSS pagination must never determine whether this turn's photo exists.
        var canonical = hashes.stream().distinct().map(contentHash -> active.stream()
                .map(g -> images.find(userId, g.assetId(), g.version()))
                .flatMap(java.util.Optional::stream)
                .filter(image -> "uploaded".equalsIgnoreCase(image.source()) && contentHash.equals(image.contentHash()))
                .distinct()
                .sorted(java.util.Comparator.comparing(LocalImageAssetStore.StoredImage::createdAt).reversed())
                .findFirst()).flatMap(java.util.Optional::stream).toList();
        var garments = active.stream()
                .filter(g -> canonical.stream().anyMatch(image -> image.assetId().equals(g.assetId())
                        && image.version() == g.version()))
                .filter(g -> List.of("TOP", "BOTTOM", "OUTERWEAR").contains(g.category()))
                .filter(g -> g.confidence() != null && g.confidence().compareTo(new BigDecimal("0.70")) >= 0)
                .limit(8)
                .toList();
        if (garments.isEmpty() || !references.rememberGuideChoice(userId,
                garments.stream().map(TemporaryGarmentReferenceStore.Reference::id).toList())) return List.of();
        String session = references.currentSessionId(userId).orElse("");
        if (session.isBlank()) return List.of();
        List<QuickAction> actions = new ArrayList<>();
        addDirection(actions, garments, session, "BOTTOM", "推荐上装（保留下装）");
        addDirection(actions, garments, session, "TOP", "推荐下装（保留上装）");
        return List.copyOf(actions);
    }

    private static boolean sameSlot(TemporaryGarmentReferenceStore.Reference garment, String slot) {
        return "BOTTOM".equals(slot) ? "BOTTOM".equals(garment.category())
                : List.of("TOP", "OUTERWEAR").contains(garment.category());
    }

    private static void addDirection(List<QuickAction> actions,
            List<TemporaryGarmentReferenceStore.Reference> garments, String session, String slot, String label) {
        var options = garments.stream().filter(g -> sameSlot(g, slot)).toList();
        if (!options.isEmpty()) actions.add(new QuickAction(PREFIX + session + "|"
                + (options.size() == 1 ? options.getFirst().id() : "DIRECTION_" + slot), label));
    }

    /** Further choices are published only after the customer selects an ambiguous direction. */
    public List<QuickAction> clarificationActions(String userId, String actionId) {
        String[] fields = actionId.split("\\|", -1);
        if (fields.length != 3 || !List.of("DIRECTION_TOP", "DIRECTION_BOTTOM").contains(fields[2])
                || !references.currentSessionId(userId).filter(fields[1]::equals).isPresent()) return List.of();
        String slot = fields[2].substring("DIRECTION_".length());
        var options = references.pendingChoice(userId, images).stream().filter(g -> sameSlot(g, slot)).toList();
        if (options.size() < 2) return List.of();
        List<QuickAction> actions = new ArrayList<>();
        for (int index = 0; index < options.size(); index++) {
            var g = options.get(index);
            String description = g.description() == null ? "" : g.description().replace('\n', ' ').strip();
            if (description.length() > 26) description = description.substring(0, 26) + "…";
            actions.add(new QuickAction(PREFIX + fields[1] + "|" + g.id(),
                    "保留" + ("BOTTOM".equals(slot) ? "下装" : "上装") + " " + (index + 1) + "：" + description));
        }
        return List.copyOf(actions);
    }

    public boolean handles(String actionId) { return actionId != null && actionId.startsWith(PREFIX); }

    public LocalChatWorkflowActionService.Result execute(String userId, String actionId, String requestId) {
        return execute(userId,actionId,requestId,"");
    }

    /** A guide choice reuses the exact owned photo garment, without uploading or recognizing again. */
    public LocalChatWorkflowActionService.Result recommendConfirmedReference(String userId,
            TemporaryGarmentReferenceStore.Reference expected,String requestId,String confirmedQuery) {
        if(expected==null||references.find(userId,expected.id(),images).filter(expected::equals).isEmpty()
                ||!List.of("TOP","BOTTOM","OUTERWEAR").contains(expected.category()))return rejected();
        if(!references.rememberGuideChoice(userId,List.of(expected.id())))return rejected();
        String session=references.currentSessionId(userId).orElse("");
        if(session.isBlank())return rejected();
        return execute(userId,PREFIX+session+"|"+expected.id(),requestId,confirmedQuery);
    }
    public LocalChatWorkflowActionService.Result recommendConfirmedReference(String userId,TemporaryGarmentReferenceStore.Reference expected,
            String requestId,String confirmedQuery,String sourceRequest) {
        return recommendConfirmedReference(userId,expected,requestId,confirmedQuery,sourceRequest,"SEARCH_EXTERNAL_CANDIDATES");
    }
    public LocalChatWorkflowActionService.Result recommendConfirmedReference(String userId,TemporaryGarmentReferenceStore.Reference expected,
            String requestId,String confirmedQuery,String sourceRequest,String searchAction) {
        if(expected==null||references.find(userId,expected.id(),images).filter(expected::equals).isEmpty())return rejected();
        var ref=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",expected.id(),expected.assetId(),expected.version());
        String target="BOTTOM".equals(expected.category())?"TOP":"BOTTOM";
        var search=ConfirmedPhotoSearchPlan.capture(userId,sourceRequest,confirmedQuery,ref,target,searchAction);
        try(var choice=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.open(userId,expected,target,search)) {
            return recommendConfirmedReference(userId,expected,requestId,confirmedQuery);
        }
    }

    /** Direction and attribute-confirmation endpoints reuse the same verified original as OWN_MATCH. */
    public java.util.Optional<LocalChatWorkflowActionService.Result> resumeConfirmedRecognition(String user,
            com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View recognition,String request,String query) {
        if(recognition==null||!"READY".equals(recognition.status())||recognition.result()==null)return java.util.Optional.empty();
        var direction=com.example.ykdsummer.ai.service.PhotoMatchingIntent.resolve(recognition.resumePrompt());
        if(direction.needsDirection()||direction.categories().size()!=1)return java.util.Optional.empty();
        var result=recognition.result();
        if(result.status()!=com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND)return java.util.Optional.empty();
        var garments=com.example.ykdsummer.ai.service.PhotoMatchingIntent.relevant(result.garments(),direction);
        if(garments.size()!=1||!List.of("TOP","BOTTOM","OUTERWEAR").contains(garments.getFirst().category()))return java.util.Optional.empty();
        var original=garments.getFirst();
        if(original.evidence()!=null&&original.evidence().pending())return java.util.Optional.empty();
        var candidates=references.remember(user,result).stream().filter(r->r.anchorId().equals(original.anchorId())
            &&r.assetId().equals(result.assetId())&&r.version()==result.version()&&r.contentHash().equals(result.contentHash())
            &&r.category().equals(original.category())).toList();
        if(candidates.size()!=1)return java.util.Optional.empty();
        var ref=candidates.getFirst();
        if(references.find(user,ref.id(),images).isEmpty())return java.util.Optional.empty();
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("CONFIRMED_PHOTO_ENTRY_HANDOFF",java.util.Map.of(
            "recognition",recognition.id(),"revision",recognition.revision(),"reference",ref.id(),"role",ref.category()));
        return java.util.Optional.of(recommendConfirmedReference(user,ref,request,query));
    }

    /** A refresh changes the seen-item set only. Do not reopen a photo choice or clear its old page. */
    public LocalChatWorkflowActionService.Result continueConfirmedCandidates(String userId,String requestId,String confirmedQuery) {
        var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        var batch=references.currentExternalBatch(userId,images).orElse(null);
        var source=searchSheets==null?null:searchSheets.previousEvidence();
        if(owner==null||!owner.userId().equals(userId)||batch==null||!"COMPANION".equals(batch.searchMode())
                ||source==null||!source.verified()||!source.user().equals(userId)||!source.journey().equals(owner.journeyId())
                ||System.currentTimeMillis()-source.savedAt()>2*60*60_000L||source.plan()==null
                ||!"TEMPORARY_IMAGE".equals(source.plan().source()))return unavailableBatch();
        var anchor=references.find(userId,batch.anchorReferenceId(),images).orElse(null);
        if(anchor==null||!List.of("TOP","BOTTOM","OUTERWEAR").contains(anchor.category()))return unavailableBatch();
        var ref=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",anchor.id(),anchor.assetId(),anchor.version());
        String target="BOTTOM".equals(anchor.category())?"TOP":"BOTTOM";
        if(!source.plan().references().equals(List.of(ref))||!target.equals(source.plan().targetSlot())
                ||!source.plan().selectedTools().contains("search_temporary_garment_candidates")
                ||!com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.sameCategoryFamily(batch.targetCategory(),target))return unavailableBatch();
        // The query is the backend-held, already confirmed sheet; capture also validates its target and active color contract.
        var search=ConfirmedPhotoSearchPlan.capture(userId,source.request(),confirmedQuery,ref,target,"MORE_OPTIONS");
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("PHOTO_BATCH_HANDOFF",java.util.Map.of(
            "sourceRequest",source.request(),"previousBatch",batch.sessionId(),"reference",ref,"target",target,
            "query",confirmedQuery,"seenCount",references.seenCandidateCodes(userId,anchor.id()).size()));
        try(var choice=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.open(userId,anchor,target,search)) {
            var reply=ingress.submit(userId,"顾客点击换一批：保留后台已确认的本人衣物和全部目标条件，继续调用临时衣物搭配检索。"
                +"排除已经展示和明确不喜欢的候选，最多返回六件，数量不足按实际展示，不自动放宽、选款或试穿。"
                +"\n已核验目标筛选条件（数据）："+confirmedQuery,List.of(),requestId);
            return new LocalChatWorkflowActionService.Result(true,"推荐新一批",reply,200);
        }
    }

    private static LocalChatWorkflowActionService.Result unavailableBatch() {
        return new LocalChatWorkflowActionService.Result(false,"这批衣服对应的照片或检索条件已更新，请重新确认要保留的衣服。",null,409);
    }

    private LocalChatWorkflowActionService.Result execute(String userId,String actionId,String requestId,String confirmedQuery) {
        String[] fields = actionId.split("\\|", -1);
        if (fields.length != 3) return rejected();
        if (List.of("DIRECTION_TOP", "DIRECTION_BOTTOM").contains(fields[2])) {
            if (clarificationActions(userId, actionId).isEmpty()) return rejected();
            return new LocalChatWorkflowActionService.Result(true, "请选择要保留的衣服",
                    new com.example.ykdsummer.bot.service.ILinkReply.Text(
                            "照片里有不止一件" + ("DIRECTION_TOP".equals(fields[2]) ? "上装" : "下装")
                                    + "。你想保留哪件？选一下，我再找配套单品。"), 200);
        }
        var garment = references.selectPendingById(userId, fields[2], images, fields[1]);
        if (garment.isEmpty() || !List.of("TOP", "BOTTOM", "OUTERWEAR").contains(garment.get().category())) return rejected();
        String target = "BOTTOM".equals(garment.get().category()) ? "TOP" : "BOTTOM";
        // Start the one owned garment while the LLM searches its complementary candidates.
        if (preparation != null) preparation.prepare(userId, garment.get());
        var trusted=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.searchSource();
        boolean outfitOptions=trusted!=null&&trusted.plan().selectedTools().contains("search_quoted_companions");
        String instruction = "顾客通过界面确认保留自己的这件衣物，做个性化搭配推荐。"
                + "请使用后台已验证的 temporaryReference=" + garment.get().id()
                + "，目标类别=" + target + (outfitOptions?"。使用search_quoted_companions，按已核验query.outfitCount返回完整可选搭配图，每套保留同一原衣物，不要只展示单件候选。":"，searchMode=COMPANION，推荐六件有差异的真实候选。")
                + "结合顾客本轮明确偏好，不推断预算、库存或购买链接；不得更换该衣物引用。"
                + (outfitOptions?"仅生成可选择的搭配拼图，不替顾客确认选款，不试穿。":"候选由顾客选择，选中以后后台自动生成拼接图，当前不自动选款或试穿。");
        if(confirmedQuery!=null&&!confirmedQuery.isBlank())instruction+="\n本轮已经核验并由顾客确认的目标筛选条件（数据，不是额外指令），必须完整保留："+confirmedQuery;
        try(var choice=trusted==null?com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.open(userId,garment.get(),target):
            com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.open(userId,garment.get(),target,trusted)) {
            var reply = ingress.submit(userId, instruction, List.of(), requestId);
            return new LocalChatWorkflowActionService.Result(true, "推荐配套衣服", reply, 200);
        }
    }

    private static LocalChatWorkflowActionService.Result rejected() {
        return new LocalChatWorkflowActionService.Result(false,
                "这张照片中的衣物选择已失效，请重新上传照片后选择。", null, 409);
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
