package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.localchat.*;
import com.fasterxml.jackson.databind.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Resolves image identity from an owned timeline/event; browser labels and URLs are never authority. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontImageQuoteService {
    public static final int MAX_QUOTES=4;
    public record Selector(String requestId,String role,int index,long eventId){}
    public record View(Selector selector,String kind,String name,String url){}
    public record Reference(Selector selector,String kind,String name,String url,String sourceSha256,String modelAssetId,int modelVersion,String candidateCode,String facts){}
    private record Source(View view,LocalImageAssetStore.StoredImage image,String owner,SelectionAction action,String task){}
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final LocalImageAssetStore images;private final LocalChatEventStore events;private final StorefrontTurnStore turns;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private FashionDatasetCandidateService candidates;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private FashionExternalSelectionStore external;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private TemporaryGarmentReferenceStore temporary;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private OutfitImageProvenanceStore provenance;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private FashionExternalOutfitPageStore outfitPages;
    @org.springframework.beans.factory.annotation.Autowired(required=false)private StorefrontPhotoObservationService observations;
    public StorefrontImageQuoteService(JdbcTemplate jdbc,ObjectMapper json,LocalImageAssetStore images,LocalChatEventStore events,StorefrontTurnStore turns){this.jdbc=jdbc;this.json=json;this.images=images;this.events=events;this.turns=turns;}
    public Selector parse(String value){try{if(value==null||value.length()>1500)throw new IllegalArgumentException();return json.readValue(value,Selector.class);}catch(Exception invalid){throw new IllegalArgumentException("图片引用无效，请重新点击引用");}}
    public List<Selector> parseMany(String value){
        try{
            if(value==null||value.length()>MAX_QUOTES*1500)throw new IllegalArgumentException();
            var root=json.readTree(value);if(!root.isArray()||root.isEmpty()||root.size()>MAX_QUOTES)throw new IllegalArgumentException();
            var result=new ArrayList<Selector>();for(var item:root)result.add(json.treeToValue(item,Selector.class));
            if(new HashSet<>(result).size()!=result.size())throw new IllegalArgumentException();
            return List.copyOf(result);
        }catch(Exception invalid){throw new IllegalArgumentException("一次可引用1至4张不同图片，请重新选择");}
    }
    public List<Reference> resolveMany(String journey,String user,List<Selector> selectors,String request){
        if(selectors==null||selectors.isEmpty()||selectors.size()>MAX_QUOTES||new HashSet<>(selectors).size()!=selectors.size())throw new IllegalArgumentException("一次可引用1至4张不同图片");
        // Validate the entire selection before materializing any owned model assets.
        for(var selector:selectors)source(journey,user,selector);
        return selectors.stream().map(s->resolve(journey,user,s,request)).toList();
    }
    public View prepare(String journey,String user,Selector selector){return source(journey,user,selector).view();}
    public Reference resolve(String journey,String user,Selector selector,String request){
        var source=source(journey,user,selector);byte[] bytes=images.readBytes(source.image());if(bytes==null||bytes.length==0)throw new IllegalArgumentException("引用图片已失效，请重新选择");
        String sha=LocalImageAssetStore.sha256(bytes),candidate=source.action()==null?"":source.action().candidateId(),facts="";
        if(source.view().kind().equals("CATALOG_ITEM")){
            var c=candidates==null?null:candidates.findByCandidateCode(candidate).orElse(null);
            if(c==null||!sha.equals(c.imageSha256()))throw new IllegalArgumentException("商品图片身份已更新，请重新引用当前商品");
            try{facts=json.writeValueAsString(Map.of("candidateCode",c.candidateCode(),"name",c.displayName(),"category",c.categoryCode(),"subCategory",c.subCategoryCode(),"color",c.colorPrimary(),"fit",c.fitCode(),"pattern",c.patternCode()));}catch(Exception invalid){throw new IllegalStateException(invalid);}
        }
        var observed=source.view().kind().equals("OWN_PHOTO")&&observations!=null
            ?observations.quotedSource(journey,user,selector.requestId(),source.image().assetId(),source.image().version(),sha):Optional.<LocalImageAssetStore.StoredImage>empty();
        var model=observed.isPresent()?observed.get():source.owner().equals(user)?source.image():source.view().kind().equals("OWN_PHOTO")
            ?images.saveIncomingIdempotent(user,"引用本人照片",bytes,source.image().mediaType(),"quote:"+selector.requestId()+":"+selector.index()+":"+sha,false)
            :images.saveGeneratedDetached(user,"引用图片："+source.view().name(),bytes,"",source.image().mediaType());
        if(observed.isEmpty()&&source.view().kind().equals("OWN_PHOTO")&&temporary!=null){
            var known=temporary.active(user,images).stream().filter(r->sha.equals(r.contentHash())).findFirst();
            if(known.isPresent())model=images.find(user,known.get().assetId(),known.get().version()).orElse(model);
        }
        return new Reference(selector,source.view().kind(),source.view().name(),source.view().url(),sha,model.assetId(),model.version(),candidate,facts);
    }
    public LocalImageAssetStore.StoredImage activate(String journey,String user,Reference ref){
        return activate(journey,user,ref,true);
    }
    public LocalImageAssetStore.StoredImage activate(String journey,String user,Reference ref,boolean selectCatalogAnchor){
        var source=source(journey,user,ref.selector());var bytes=images.readBytes(source.image());
        if(bytes==null||!LocalImageAssetStore.sha256(bytes).equals(ref.sourceSha256())||!source.view().kind().equals(ref.kind()))throw new IllegalArgumentException("引用图片已变化，请重新点击引用");
        var model=images.find(user,ref.modelAssetId(),ref.modelVersion()).filter(i->ref.sourceSha256().equals(LocalImageAssetStore.sha256(images.readBytes(i)))).orElseThrow(()->new IllegalArgumentException("引用图片暂不可用，请重新引用"));
        if(ref.kind().equals("CATALOG_ITEM")){
            var c=candidates==null?null:candidates.findByCandidateCode(ref.candidateCode()).orElse(null);
            if(c==null||!ref.sourceSha256().equals(c.imageSha256()))throw new IllegalArgumentException("被引用商品已更新");
            if(selectCatalogAnchor&&external!=null)external.selectAnchor(user,new com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding("EXTERNAL_CANDIDATE",c.candidateCode(),c.sourceLookCode(),c.sourceLookId(),c.sourceItemIndex(),c.imageSha256(),c.imageAssetId(),c.imageAssetVersion(),1,Instant.now(),Instant.now().plusSeconds(1800)));
        }
        PipelineDiagnostics.record("IMAGE_QUOTE_BOUND",Map.of("sourceRequest",ref.selector().requestId(),"eventId",ref.selector().eventId(),"kind",ref.kind(),"asset",model.assetId(),"version",model.version(),"sha256",ref.sourceSha256(),"candidate",ref.candidateCode()));
        return model;
    }
    /** Resolve the selected image's own frozen garments without restoring or mutating a current outfit. */
    public List<FashionSelectedOutfitStore.Garment> outfit(String journey,String user,Reference ref){
        var source=source(journey,user,ref.selector());
        if("CATALOG_ITEM".equals(ref.kind())){
            var c=candidates==null?null:candidates.findByCandidateCode(ref.candidateCode()).orElse(null);
            if(c==null||!ref.sourceSha256().equals(c.imageSha256()))return List.of();
            String role=com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.sameCategoryFamily(c.categoryCode(),"BOTTOM")?"BOTTOM":com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.sameCategoryFamily(c.categoryCode(),"OUTERWEAR")?"OUTERWEAR":"TOP";
            return List.of(new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),role,c.subCategoryCode(),c.colorPrimary(),FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),c.imageAssetVersion()));
        }
        if(!"RESULT_IMAGE".equals(ref.kind()))return List.of();
        if(source.action()!=null&&"EXTERNAL_OUTFIT".equals(source.action().type())&&outfitPages!=null){
            var action=source.action();
            var exact=outfitPages.find(user,action.recommendationId()).stream()
                .filter(o->o.rank()==action.ordinal()&&FashionExternalOutfitPageStore.optionKey(o).equals(action.optionId())).toList();
            if(exact.size()==1)return exact.getFirst().garments();
            throw new IllegalArgumentException("这张搭配候选的原衣物已失效，请重新找款后引用");
        }
        if(provenance!=null&&!source.task().isBlank()){
            var pinned=provenance.find(user,journey,source.task());if(pinned.isPresent())return pinned.get().garments();
        }
        // Compatibility for previously generated results: follow only the exact owned workflow's source chain.
        String request=ref.selector().requestId();var visited=new HashSet<String>();
        for(int depth=0;depth<5&&!request.isBlank()&&visited.add(request);depth++){
            var options=jdbc.query("SELECT option_json FROM storefront_outfit_versions WHERE journey_id=? AND scoped_user_id=? AND source_request_id=?",
                (rs,n)->{try{return json.readValue(rs.getString(1),FashionSelectedOutfitStore.Option.class);}catch(Exception invalid){throw new IllegalStateException("Invalid quoted outfit",invalid);}},journey,user,request);
            if(options.size()==1)return options.getFirst().garments();
            var requests=jdbc.query("SELECT r.request_kind,r.payload_json FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND j.scoped_user_id=? AND r.request_id=? AND r.status='COMPLETE' AND r.http_status=200",
                (rs,n)->Map.of("kind",rs.getString(1),"payload",rs.getString(2)),journey,user,request);
            if(requests.size()!=1||!"WORKFLOW".equals(requests.getFirst().get("kind")))break;
            var payload=read(requests.getFirst().get("payload"));
            if(!Set.of("TRY_ON","TRY_ON_PHOTO").contains(payload.path("actionId").asText()))break;
            request=payload.path("sourceRequestId").asText();
        }
        return List.of();
    }
    public List<TemporaryGarmentReferenceStore.Reference> ownReferences(String user,Reference ref){
        if(temporary==null)return List.of();
        return temporary.active(user,images).stream().filter(g->!"OWN_PHOTO".equals(ref.kind())||g.assetId().equals(ref.modelAssetId())&&g.version()==ref.modelVersion()).limit(8).toList();
    }
    private Source source(String journey,String user,Selector s){
        if(s==null||s.requestId()==null||s.requestId().isBlank()||s.requestId().length()>160||s.index()<0||s.index()>30||!Set.of("user","assistant").contains(s.role()))throw new IllegalArgumentException("图片引用信息不完整");
        Integer owned=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6)",Integer.class,journey,user);if(owned==null||owned!=1)throw new IllegalArgumentException("本次体验已结束，不能继续引用旧图片");
        String owner,url,name,kind,task="";SelectionAction action=null;
        if(s.eventId()>0){
            var event=events.after(user,s.eventId()-1).stream().filter(e->e.id()==s.eventId()&&"IMAGE".equals(e.type())).findFirst().orElseThrow(()->new IllegalArgumentException("这张结果图片已过期"));
            if(!"assistant".equals(s.role())||s.index()!=0||!s.requestId().equals(turns.eventOrigins(journey,user,List.of(event.taskId())).get(event.taskId())))throw new IllegalArgumentException("结果图片不属于本次对话");
            owner=user;url="/api/storefront/assets/"+event.assetId()+"/"+event.assetVersion();name="已生成的穿搭图片";kind="RESULT_IMAGE";
            task=event.taskId();
        }else{
            var rows=jdbc.query("SELECT payload_json FROM storefront_web_timeline WHERE journey_id=? AND request_id=? AND role=?",(rs,n)->read(rs.getString(1)),journey,s.requestId(),s.role());
            if(rows.size()!=1)throw new IllegalArgumentException("找不到这张图片的原消息，请刷新后重新引用");var attachment=rows.getFirst().path("attachments").path(s.index());
            if(!attachment.path("mediaType").asText().startsWith("image/"))throw new IllegalArgumentException("此内容不能作为图片引用");
            url=attachment.path("dataUrl").asText();name=attachment.path("name").asText("图片");owner="storefront-timeline:"+journey;
            if(attachment.path("selectionAction").isObject())action=json.convertValue(attachment.get("selectionAction"),SelectionAction.class);
            kind="user".equals(s.role())?"OWN_PHOTO":action!=null&&Set.of("CATALOG_CANDIDATE","EXTERNAL_COMPANION","TEMPORARY_EXTERNAL_CANDIDATE").contains(action.type())?"CATALOG_ITEM":"RESULT_IMAGE";
        }
        String prefix=owner.equals(user)?"/api/storefront/assets/":"/api/storefront/timeline-assets/";
        if(!url.startsWith(prefix))throw new IllegalArgumentException("图片缺少有效的资源引用，请刷新后再试");
        String[] parts=url.substring(prefix.length()).split("/",-1);if(parts.length!=2||!parts[0].matches("[a-zA-Z0-9_-]{1,128}")||!parts[1].matches("[1-9][0-9]{0,8}"))throw new IllegalArgumentException("图片资源无效");
        var image=images.find(owner,parts[0],Integer.parseInt(parts[1])).orElseThrow(()->new IllegalArgumentException("图片已过期或不存在，请重新选择"));
        return new Source(new View(s,kind,name,url),image,owner,action,task);
    }
    private JsonNode read(String value){try{return json.readTree(value);}catch(Exception invalid){throw new IllegalStateException("图片消息无法读取",invalid);}}
}
