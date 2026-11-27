package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import java.util.*;

/** Explicit, owner-checked image selection for this request, independent of the current-image pointer. */
public final class QuotedImageContext implements AutoCloseable {
    public record Image(String kind,String assetId,int version,String sha256,String candidateCode,String sourceRequestId,String facts,
            String user,String journey,String prompt,List<FashionSelectedOutfitStore.Garment> garments,List<TemporaryGarmentReferenceStore.Reference> ownGarments,List<Image> sources){
        public Image(String kind,String assetId,int version,String sha256,String candidateCode,String sourceRequestId,String facts,String user,String journey,String prompt,List<FashionSelectedOutfitStore.Garment> garments,List<TemporaryGarmentReferenceStore.Reference> ownGarments){this(kind,assetId,version,sha256,candidateCode,sourceRequestId,facts,user,journey,prompt,garments,ownGarments,List.of());}
        public Image(String kind,String assetId,int version,String sha256,String candidateCode,String sourceRequestId,String facts){this(kind,assetId,version,sha256,candidateCode,sourceRequestId,facts,"","","",List.of(),List.of());}
        public Image{garments=garments==null?List.of():List.copyOf(garments);ownGarments=ownGarments==null?List.of():List.copyOf(ownGarments);sources=sources==null?List.of():List.copyOf(sources);}
    }
    private static final ThreadLocal<Image> CURRENT=new ThreadLocal<>();
    private static final ThreadLocal<FashionSelectedOutfitStore.Option> ASSEMBLED=new ThreadLocal<>();
    private final Image previous;
    private final FashionSelectedOutfitStore.Option previousOutfit;
    private QuotedImageContext(Image value){previous=CURRENT.get();previousOutfit=ASSEMBLED.get();ASSEMBLED.remove();CURRENT.set(value);}
    public static QuotedImageContext open(Image value){return new QuotedImageContext(value);}
    public static QuotedImageContext openAll(List<Image> values){
        if(values==null||values.isEmpty()||values.size()>4)throw new IllegalArgumentException("一次可引用1至4张图片");
        if(values.size()==1)return open(values.getFirst());
        var first=values.getFirst();var garments=new LinkedHashMap<String,FashionSelectedOutfitStore.Garment>();var own=new LinkedHashMap<String,TemporaryGarmentReferenceStore.Reference>();
        for(var value:values){
            if(!Objects.equals(first.user(),value.user())||!Objects.equals(first.journey(),value.journey())||!Objects.equals(first.prompt(),value.prompt())||!value.sources().isEmpty())throw new IllegalArgumentException("图片引用不属于同一请求");
            for(var g:value.garments())garments.putIfAbsent(garmentKey(g),g);
            for(var g:value.ownGarments())own.putIfAbsent(g.id(),g);
        }
        return open(new Image("MULTI_IMAGE",first.assetId(),first.version(),first.sha256(),"",first.sourceRequestId(),"用户按顺序引用多张图片",first.user(),first.journey(),first.prompt(),List.copyOf(garments.values()),List.copyOf(own.values()),values));
    }
    private static String garmentKey(FashionSelectedOutfitStore.Garment g){return g.scope()+"|"+g.assetOwner()+"|"+g.assetId()+"|"+g.assetVersion()+"|"+g.role()+"|"+g.candidateCode();}
    public static List<Image> images(){var q=current();return q==null?List.of():q.sources().isEmpty()?List.of(q):q.sources();}
    public static boolean matches(String asset,int version){return images().stream().anyMatch(q->q.assetId().equals(asset)&&q.version()==version);}
    public static Optional<Image> uniqueImage(String asset){var found=images().stream().filter(q->q.assetId().equals(asset)).toList();return !found.isEmpty()&&found.stream().map(Image::version).distinct().count()==1?Optional.of(found.getFirst()):Optional.empty();}
    public static boolean ownSource(String asset,int version){return images().stream().anyMatch(q->q.kind().equals("OWN_PHOTO")&&q.assetId().equals(asset)&&q.version()==version);}
    public static List<Integer> sourceNumbers(FashionSelectedOutfitStore.Garment garment){var sources=images();return java.util.stream.IntStream.range(0,sources.size()).filter(i->sources.get(i).garments().stream().anyMatch(g->garmentKey(g).equals(garmentKey(garment)))).map(i->i+1).boxed().toList();}
    private static String bindings(){var q=current();if(q==null)return "";return java.util.stream.IntStream.range(0,q.garments().size()).mapToObj(i->Map.of("id","quoted:"+i,"role",q.garments().get(i).role(),"images",sourceNumbers(q.garments().get(i)))).toList().toString();}
    public static Image current(){return CURRENT.get();}
    public static String facts(){var q=current();return q==null?"":"\n[内部明确引用图片]"+q+"。这是用户明确指定的对象，不能借用另一个当前选款。MULTI_IMAGE的sources按用户选择顺序对应图1至图4，每张都是独立资源，不能只读第一张。references必须包含每张的IMAGE_ASSET、assetId及version。全局garments合并各图冻结衣物并去重，按此顶层数组顺序对应QUOTED来源的id：quoted:0、quoted:1等，不能给每张图从0重新编号。多张图中有相同部位时按本轮描述选择；无法确定才询问，不能擅自把两件上衣拼成上衣加裤子。RESULT_IMAGE不能作为本人原照片重新识别；应使用这里冻结的garments还原原单品。ownGarments是可用本人衣物，OWN_PHOTO来源id必须使用其中精确的tg_引用。"
        +"全局句柄与图片序号对照="+bindings()+"。快照已列出准确句柄时直接使用；仅缺少句柄/角色时用resolve_quoted_garments查看；明确要求图中的裤子配本人上衣时，调用compose_quoted_outfit，items=[{origin:QUOTED,id:对应裤子编号},{origin:OWN_PHOTO,id:本人上衣tg_引用}]。无需重新检索已经指定的两件，不把图中衣物的描述性颜色误加成新检索条件。需要新找另一部位时用search_quoted_companions：constraints.preserved填写要保留的QUOTED/OWN_PHOTO句柄，garments仅填新目标；工具直接返回保留原件的可选搭配，不用find_external_outfits重选原件。"
        +"不得使用select_temporary_garment_candidate或compose_temporary_garment_outfit_board来操作别的当前候选。仅明确要求试穿时调用try_on_quoted_outfit；普通搭配只出真实单品拼图。引用本身不代表试穿、生图或写偏好授权。使用IMAGE_ASSET引用此图片的精确assetId和version。找不到原衣物来源时说明并让用户选择具体单品，不能虚构衣物ID。[/内部明确引用图片]";}
    public static boolean scoped(){var q=current();var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();return q!=null&&owner!=null&&owner.userId().equals(q.user())&&owner.journeyId().equals(q.journey());}
    /** Clarify the real slot conflict after an unexecutable plan; never invent an omitted garment. */
    public record SelectionChoice(int imageNumber,String displayName) { }
    public static List<SelectionChoice> selectionChoices(){
        var q=current();if(q==null||images().size()<2||q.garments().size()<2)return List.of();
        if(q.garments().stream().map(FashionSelectedOutfitStore.Garment::role).distinct().count()!=1)return List.of();
        var seen=new HashSet<String>();var result=new ArrayList<SelectionChoice>();var sources=images();
        for(int i=0;i<sources.size();i++){
            var garments=sources.get(i).garments();
            if(garments.size()==1&&seen.add(garmentKey(garments.getFirst())))
                result.add(new SelectionChoice(i+1,garments.getFirst().displayName()));
        }
        return result.size()<2?List.of():List.copyOf(result);
    }
    public static String selectionQuestion(){
        var q=current();if(q==null||images().size()<2||q.garments().size()<2)return "";
        var roles=q.garments().stream().map(FashionSelectedOutfitStore.Garment::role).distinct().toList();
        if(roles.size()!=1)return "";
        String label=switch(roles.getFirst()){case "TOP"->"上衣";case "BOTTOM"->"裤子";case "OUTERWEAR"->"外套";default->"衣服";};
        var options=java.util.stream.IntStream.range(0,images().size()).filter(i->!images().get(i).garments().isEmpty()).mapToObj(i->"图"+(i+1)+"的"+images().get(i).garments().getFirst().displayName()).toList();
        return "这次引用了多件"+label+"，请选择要用的那件："+String.join("、",options)+"。其他要求会保留。";
    }
    public static void bind(FashionSelectedOutfitStore.Option option){if(!scoped())throw new IllegalArgumentException("引用会话归属已变化");ASSEMBLED.set(option);}
    public static FashionSelectedOutfitStore.Option assembled(){return scoped()?ASSEMBLED.get():null;}
    public static boolean permits(String tool){
        var q=current();if(q==null)return true;
        if(Set.of("list_retained_garments","compose_retained_outfit").contains(tool))return false;
        boolean own=images().stream().anyMatch(i->i.kind().equals("OWN_PHOTO"));
        if(Set.of("resolve_quoted_garments","compose_quoted_outfit","try_on_quoted_outfit","search_quoted_companions").contains(tool))return scoped()&&(tool.equals("resolve_quoted_garments")||!q.garments().isEmpty()||own);
        if(!own&&Set.of("analyze_image_garments","search_temporary_garment_candidates","review_temporary_garment_photo").contains(tool))return false;
        if(!q.kind().equals("CATALOG_ITEM")&&tool.equals("recommend_external_companion_garments"))return false;
        // Existing selected-outfit / person-photo tools would act on a different mutable selection.
        return !Set.of("virtual_try_on_selected_outfit","virtual_try_on_temporary_outfit","virtual_try_on_wardrobe_item","replace_selected_outfit_garment","compose_temporary_garment_outfit_board","show_selected_outfit_board","save_person_tryon_template","restore_image_version","select_current_outfit","select_temporary_garment_candidate","recommend_cross_source_companion","compose_external_outfit_board","select_external_companion_garment","select_recommended_outfit","select_wardrobe_preview_item").contains(tool);
    }
    public static String problem(LlmToolRoutePlanner.Plan plan){
        var q=current();if(q==null||plan==null||plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE)return "";
        if(plan.selectedTools().stream().anyMatch(n->!permits(n)))return "引用请求不能操作另一个当前搭配或把生成结果当本人原图；请对已引用图片执行对应操作";
        if(plan.references().stream().filter(r->r.type().equals("IMAGE_ASSET")).anyMatch(r->!matches(r.assetId(),r.version())))return "引用资源：计划包含本轮未授权图片或错误版本，不能扩大引用范围";
        if(images().stream().anyMatch(i->plan.references().stream().noneMatch(r->r.type().equals("IMAGE_ASSET")&&r.assetId().equals(i.assetId())&&r.version()==i.version())))return "必须在references保留每张明确引用图片的IMAGE_ASSET、assetId和精确version";
        if(q.kind().equals("CATALOG_ITEM")&&plan.selectedTools().contains("recommend_external_companion_garments")&&!"EXTERNAL_CANDIDATE".equals(plan.source()))return "引用商品的搭配检索必须保持EXTERNAL_CANDIDATE来源";
        return "";
    }
    /** Resource provenance belongs to the authenticated quote payload, not to
     * the model's ability to copy every opaque asset/version correctly. This
     * binds only existing authorized sources; garment choices stay unchanged. */
    public static LlmToolRoutePlanner.Plan bindImageReferences(LlmToolRoutePlanner.Plan plan){
        if(current()==null||plan==null||plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE
                ||plan.selectedTools().stream().anyMatch(n->!permits(n)))return plan;
        // Never repair away a foreign reference or a model-selected wrong version.
        if(plan.references().stream().filter(r->r.type().equals("IMAGE_ASSET")).anyMatch(r->!matches(r.assetId(),r.version())))return plan;
        var refs=new java.util.LinkedHashMap<String,LlmToolRoutePlanner.Reference>();
        for(var image:images()){
            var ref=new LlmToolRoutePlanner.Reference("IMAGE_ASSET",image.assetId(),image.assetId(),image.version());
            refs.put(ref.type()+":"+ref.assetId()+":"+ref.version(),ref);
        }
        for(var ref:plan.references())if(!ref.type().equals("IMAGE_ASSET"))refs.put(ref.type()+":"+ref.id()+":"+ref.assetId()+":"+ref.version(),ref);
        var bound=plan.withReferences(java.util.List.copyOf(refs.values()));
        if(!bound.references().equals(plan.references()))PipelineDiagnostics.record("QUOTED_IMAGE_SOURCES_BOUND",java.util.Map.of("quotedImages",images().size(),"boundReferences",bound.references().size(),"garmentChoicesUnchanged",true));
        return bound;
    }
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);if(previousOutfit==null)ASSEMBLED.remove();else ASSEMBLED.set(previousOutfit);}
}
