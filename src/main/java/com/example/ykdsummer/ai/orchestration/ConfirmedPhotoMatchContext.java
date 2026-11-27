package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import java.util.List;

/** Exact customer choice, set only after backend ownership/version checks. */
public final class ConfirmedPhotoMatchContext implements AutoCloseable {
    public record Selection(String userId, LlmToolRoutePlanner.Reference reference, String targetCategory,
            com.example.ykdsummer.fashion.application.SearchEvidenceContext.Source search,String originalRole) {
        public Selection(String userId,LlmToolRoutePlanner.Reference reference,String targetCategory){this(userId,reference,targetCategory,null,"BOTTOM".equals(targetCategory)?"TOP":"BOTTOM");}
    }
    private static final ThreadLocal<Selection> CURRENT = new ThreadLocal<>();
    private final Selection previous;
    private ConfirmedPhotoMatchContext(Selection value) { previous=CURRENT.get(); CURRENT.set(value); }
    public static ConfirmedPhotoMatchContext open(String user, TemporaryGarmentReferenceStore.Reference garment, String target) {
        return new ConfirmedPhotoMatchContext(new Selection(user,
                new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",garment.id(),garment.assetId(),garment.version()),target,null,originalRole(garment)));
    }
    public static ConfirmedPhotoMatchContext open(String user,TemporaryGarmentReferenceStore.Reference garment,String target,
            com.example.ykdsummer.fashion.application.SearchEvidenceContext.Source search) {
        var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",garment.id(),garment.assetId(),garment.version());
        if(search==null||!search.verified()||owner==null||!owner.userId().equals(user)||!search.user().equals(user)||!search.journey().equals(owner.journeyId())
            ||System.currentTimeMillis()-search.savedAt()>120_000||!search.plan().references().equals(List.of(ref))||!search.plan().targetSlot().equals(target))
            throw new IllegalArgumentException("已确认检索单与当前照片或会话不一致");
        return new ConfirmedPhotoMatchContext(new Selection(user,ref,target,search,originalRole(garment)));
    }
    public static com.example.ykdsummer.fashion.application.SearchEvidenceContext.Source searchSource(){
        var s=current();var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        return s!=null&&s.search()!=null&&owner!=null&&owner.userId().equals(s.userId())&&owner.journeyId().equals(s.search().journey())?s.search():null;
    }
    public static LlmToolRoutePlanner.Plan executablePlan(){var source=searchSource();return source==null?null:source.plan();}
    public static Selection current() { return CURRENT.get(); }
    public static boolean active() { return current()!=null; }
    public static boolean hasVerifiedOutfitPlan(){
        var source=searchSource();var selected=current();
        if(source==null||selected==null||!source.verified())return false;
        var plan=source.plan();var kept=plan.constraints().preserved();
        return plan.selectedTools().equals(List.of("search_quoted_companions"))&&plan.source().equals("EXTERNAL_CANDIDATE")&&!plan.generateImage()
            &&plan.references().equals(List.of(selected.reference()))&&plan.targetSlot().equals(selected.targetCategory())
            &&kept.size()==1&&kept.getFirst().origin().equals("OWN_PHOTO")&&kept.getFirst().id().equals(selected.reference().id())&&kept.getFirst().role().equals(selected.originalRole());
    }
    /** The verified delivery mode and its actual callable tool must share one authority. */
    public static java.util.Set<String> permittedTools(){
        var source=searchSource();
        if(hasVerifiedOutfitPlan())return java.util.Set.of("search_quoted_companions");
        return java.util.Set.of("search_temporary_garment_candidates","review_temporary_garment_photo");
    }
    public static void refreshReference(String user,TemporaryGarmentReferenceStore.Reference before,TemporaryGarmentReferenceStore.Reference after){
        var current=CURRENT.get();if(current==null)return;
        if(!current.userId().equals(user)||!current.reference().id().equals(before.id())||!before.assetId().equals(after.assetId())||before.version()!=after.version()||!before.anchorId().equals(after.anchorId())||!before.contentHash().equals(after.contentHash())||!before.category().equals(after.category()))throw new IllegalArgumentException("复核不能更换已确认的本人衣物");
        var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",after.id(),after.assetId(),after.version());
        var search=current.search();
        if(search!=null)search=new com.example.ykdsummer.fashion.application.SearchEvidenceContext.Source(search.user(),search.journey(),search.request(),search.evidenceText(),search.plan().withReferences(List.of(ref)),search.savedAt(),search.verified());
        CURRENT.set(new Selection(user,ref,current.targetCategory(),search,current.originalRole()));
    }
    private static String originalRole(TemporaryGarmentReferenceStore.Reference garment){
        if(java.util.Set.of("TOP","BOTTOM","OUTERWEAR").contains(garment.category()))return garment.category();
        throw new IllegalArgumentException("本人照片衣物部位不可用");
    }
    /** The choice was already authorized by the owner/version-checked photo workflow.
     * Bind its source; do not ask a model to recreate that authority or accept arbitrary IDs. */
    public static com.fasterxml.jackson.databind.JsonNode bindOriginal(com.fasterxml.jackson.databind.JsonNode proposal){
        var s=current();var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        if(s==null||owner==null||!owner.userId().equals(s.userId())||!"ROUTE".equals(proposal.path("decision").asText())
            ||!"TEMPORARY_IMAGE".equals(proposal.path("source").asText()))return proposal;
        var refs=proposal.path("references");var ref=s.reference();
        if(refs.size()!=1||!refs.path(0).path("type").asText().equals(ref.type())||!refs.path(0).path("id").asText().equals(ref.id())
            ||!refs.path(0).path("assetId").asText().equals(ref.assetId())||refs.path(0).path("version").asInt()!=ref.version())return proposal;
        if(!proposal.path("targetSlot").asText().equals(s.targetCategory()))return proposal;
        var tools=proposal.path("tools");boolean search=false;
        for(var tool:tools){if(tool.asText().equals("search_temporary_garment_candidates"))search=true;
            else if(!tool.asText().equals("review_temporary_garment_photo"))return proposal;}
        if(!search||proposal.path("generateImage").asBoolean())return proposal;
        var kept=proposal.path("constraints").path("preserved");
        var copy=com.example.ykdsummer.fashion.domain.FashionPreservedGarment.bindConfirmed(proposal,s.originalRole(),com.example.ykdsummer.fashion.domain.FashionPreservedGarment.OWN_PHOTO,ref.id());
        PipelineDiagnostics.record("CONFIRMED_PHOTO_ORIGIN_BOUND",java.util.Map.of("reference",ref.id(),"role",s.originalRole(),"origin","OWN_PHOTO","modelOrigin",kept.path(0).path("origin").asText("")));
        return copy;
    }
    public static String routingFacts() {
        var s=current(); if(s==null)return "";
        return "\n[后台已确认的本人衣物搭配]\n"+s.reference()+"；目标类别="+s.targetCategory()
                +"。用户已确定保留这件本人衣物；旧商品选款不能覆盖该引用。"
                +(s.search()!=null&&s.search().plan().selectedTools().contains("search_quoted_companions")?"已核验要求完整搭配图，使用 search_quoted_companions，按保存的outfitCount交付多套可选搭配；":"使用 search_temporary_garment_candidates；仅当缺少视觉证据时可先加 review_temporary_garment_photo，")
                +"source="+(s.search()==null?"TEMPORARY_IMAGE":s.search().plan().source())+"是新衣物的检索来源；constraints.preserved=[{role:"+s.originalRole()+",origin:OWN_PHOTO,id:"+s.reference().id()+"}]是保留原件，两者不是同一字段。references完整复制上述唯一引用，searchMode=COMPANION。"
                +"照片锚点和目标部位固定；仍须准确保留原文中的牛仔裤等细品类。品类、颜色等目标条件经过语义核验后统一保存，不无依据新增风格等条件。普通正向颜色要求使用PREFERRED，明确只要/必须且不接受替代才REQUIRED。浅色是明度LIGHT，不是具体COLOR，也不是MINIMAL风格。"
                +"不能更换锚点、自动选款或试穿。\n[/后台已确认的本人衣物搭配]";
    }
    public static String problem(LlmToolRoutePlanner.Plan plan) {
        var s=current(); if(s==null||plan==null)return "";
        if(plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE)return "已确认本人衣物及目标类别，应执行该搭配检索";
        boolean exactOutfit=hasVerifiedOutfitPlan()&&s.search().plan().equals(plan);
        if((!exactOutfit&&(!plan.selectedTools().contains("search_temporary_garment_candidates")||!java.util.Set.of("search_temporary_garment_candidates","review_temporary_garment_photo").containsAll(plan.selectedTools())))
                ||!(exactOutfit?"EXTERNAL_CANDIDATE":"TEMPORARY_IMAGE").equals(plan.source())||!plan.references().equals(List.of(s.reference()))
                ||!s.targetCategory().equals(plan.targetSlot())||plan.generateImage())
            return "本人衣物搭配必须使用后台已确认的唯一TEMPORARY_GARMENT引用、目标类别和临时衣物搭配检索工具";
        return "";
    }
    @Override public void close() { if(previous==null)CURRENT.remove();else CURRENT.set(previous); }
}
