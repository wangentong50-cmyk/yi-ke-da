package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.domain.FashionColorTaxonomy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable, owner/version-fenced field decisions. Never alters a user's search target or long-term preferences. */
@Service
@ConditionalOnExpression("${app.persistence.enabled:false} && ${app.fashion.photo-recognition.enabled:true}")
public class PhotoRecognitionWorkflow {
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final LocalImageAssetStore images;private final TemporaryGarmentReferenceStore references;
    private boolean colorReviewEnabled;
    private boolean directionEnabled;
    @org.springframework.beans.factory.annotation.Value("${app.fashion.photo-direction.enabled:true}") void setDirectionEnabled(boolean value){directionEnabled=value;}
    @org.springframework.beans.factory.annotation.Value("${app.fashion.photo-color-review.enabled:true}") void setColorReviewEnabled(boolean value){colorReviewEnabled=value;}
    public PhotoRecognitionWorkflow(JdbcTemplate jdbc,ObjectMapper json,LocalImageAssetStore images,TemporaryGarmentReferenceStore references){this.jdbc=jdbc;this.json=json;this.images=images;this.references=references;}
    public record View(String id,int revision,String status,String imageUrl,TemporaryGarmentImageAnalyzer.Result result,String resumePrompt){}
    public record Decision(String id,int revision,String requestId,String garmentId,String mode,String color,String category,String fit,List<List<Double>> polygon,String pattern){}
    public record TextDecision(boolean pending,boolean accepted,String message,String resumePrompt){}
    /** Called only after the customer explicitly chooses an observed source garment. */
    @Transactional public void activateObserved(String user,String prompt,TemporaryGarmentImageAnalyzer.Result result){
        source(user,result);record(user,prompt,result);
        String key=hash(user+"|"+result.assetId()+":"+result.version());
        jdbc.update("UPDATE fashion_photo_recognitions SET status=?,original_json=?,result_json=?,resume_prompt=?,revision=revision+1 WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status IN ('SUPERSEDED','TEXT_ONLY')",state(result),encode(result),encode(result),prompt,scopeFor(user),user,key);
        jdbc.update("UPDATE fashion_photo_recognitions SET resume_prompt=? WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status='NEEDS_CONFIRMATION'",prompt,scopeFor(user),user,key);
        // Switching the retained slot may reopen this same photo. Never replace its first inventory.
        jdbc.update("UPDATE fashion_photo_recognitions SET status=?,result_json=?,resume_prompt=?,revision=revision+1 WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status IN ('READY','NEEDS_DIRECTION')",
            state(result),encode(result),prompt,scopeFor(user),user,key);
        references.rememberAnalysis(user,result);
    }
    public static String scopeFor(String user){String journey=RecommendationPreferenceContext.journeyFor(user);return journey.isBlank()?"channel:"+hash(user).substring(0,32):journey;}
    private record Row(String id,int revision,String status,String original,String result,String prompt){}
    @Transactional public void beginAnalyzing(String user,String event,String prompt,LocalImageAssetStore.StoredImage image){
        String sha=image.contentHash();if(sha==null||!sha.matches("[0-9a-f]{64}"))sha=LocalImageAssetStore.sha256(images.readBytes(image));
        var pending=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.UNCERTAIN,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION+"-queued",com.example.ykdsummer.common.security.OpaqueUserKey.from(user),hash((event==null?"":event)+"\n"+(prompt==null?"":prompt)),image.assetId(),image.version(),sha,"正在识别",List.of());
        record(user,prompt,pending);
        if(colorReviewEnabled||directionEnabled){var saved=jdbc.query("SELECT id,revision,status,original_json,result_json,resume_prompt FROM fashion_photo_recognitions WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status IN ('READY','NEEDS_CONFIRMATION','NEEDS_RETAKE')",(rs,n)->new Row(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),scopeFor(user),user,hash(user+"|"+image.assetId()+":"+image.version()));for(var r:saved)if(!TemporaryGarmentImageAnalyzer.SCHEMA_VERSION.equals(decode(r.result()).schemaVersion())||colorReviewEnabled&&PhotoColorReviewService.missingRequiredReview(decode(r.result())))jdbc.update("UPDATE fashion_photo_recognitions p SET status='ANALYZING',original_json=?,result_json=? WHERE id=? AND revision=? AND status=? AND expires_at>CURRENT_TIMESTAMP(6) AND NOT EXISTS (SELECT 1 FROM fashion_photo_recognition_decisions d WHERE d.recognition_id=p.id)",encode(pending),encode(pending),r.id(),r.revision(),r.status());}
    }
    public boolean active(String user,String asset,int version){Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM fashion_photo_recognitions p WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status NOT IN ('SUPERSEDED','TEXT_ONLY') AND expires_at>CURRENT_TIMESTAMP(6) AND NOT EXISTS (SELECT 1 FROM storefront_journeys j WHERE j.id=p.journey_id AND (j.ended_at IS NOT NULL OR j.expires_at<=CURRENT_TIMESTAMP(6)))",Integer.class,scopeFor(user),user,hash(user+"|"+asset+":"+version));return count!=null&&count>0;}
    @Transactional public void record(String user,String prompt,TemporaryGarmentImageAnalyzer.Result result){
        String journey=scopeFor(user);if(result==null||result.assetId().isBlank())return;
        if(!Set.of(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,TemporaryGarmentImageAnalyzer.Status.UNCERTAIN,TemporaryGarmentImageAnalyzer.Status.PARTIAL,TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING,TemporaryGarmentImageAnalyzer.Status.UNAVAILABLE,TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE,TemporaryGarmentImageAnalyzer.Status.ASSET_CHANGED).contains(result.status()))return;
        var original=images.find(user,result.assetId(),result.version()).orElse(null);if(original==null||!"uploaded".equalsIgnoreCase(original.source()))return;
        String key=hash(user+"|"+result.assetId()+":"+result.version());String id=UUID.randomUUID().toString();
        jdbc.update("INSERT IGNORE INTO fashion_photo_recognitions(id,journey_id,scoped_user_id,image_key,status,original_json,result_json,resume_prompt,expires_at) VALUES(?,?,?,?,?,?,?,?,?)",id,journey,user,key,state(result),encode(result),encode(result),prompt==null?"":prompt.substring(0,Math.min(prompt.length(),8000)),java.sql.Timestamp.from(Instant.now().plus(TemporaryGarmentReferenceStore.RETENTION)));
        // Use the durable queue order, not comparisons between application and database clocks.
        // An old or cancelled task returning later must never supersede a newer photo.
        jdbc.update("UPDATE fashion_photo_recognitions older JOIN fashion_photo_recognitions current ON current.journey_id=older.journey_id AND current.scoped_user_id=older.scoped_user_id SET older.status='SUPERSEDED' WHERE current.journey_id=? AND current.scoped_user_id=? AND current.image_key=? AND current.status NOT IN ('SUPERSEDED','TEXT_ONLY') AND older.created_at<current.created_at AND older.image_key<>current.image_key AND JSON_UNQUOTE(JSON_EXTRACT(older.original_json,'$.turnBinding'))<>JSON_UNQUOTE(JSON_EXTRACT(current.original_json,'$.turnBinding'))",journey,user,key);
        if(!result.schemaVersion().endsWith("-queued"))jdbc.update("UPDATE fashion_photo_recognitions SET status=?,original_json=?,result_json=? WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status IN ('REANALYZING','ANALYZING')",state(result),encode(result),encode(result),journey,user,key);
    }
    private Row row(String journey,String user,String id,boolean lock){
        return jdbc.query("SELECT id,revision,status,original_json,result_json,resume_prompt FROM fashion_photo_recognitions WHERE id=? AND journey_id=? AND scoped_user_id=? AND status<>'SUPERSEDED' AND expires_at>CURRENT_TIMESTAMP(6)"+(lock?" FOR UPDATE":""),(rs,n)->new Row(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),id,journey,user).stream().findFirst().orElseThrow(()->new IllegalArgumentException("这份识别已过期或不属于本次照片，请重新上传"));
    }
    public List<View> current(String journey,String user){
        // Old releases accidentally analyzed try-on uploads as garment anchors. Those records
        // must not reopen direction/color questions when the customer asks to fit an outfit.
        var rows=jdbc.query("""
            SELECT id,revision,status,original_json,result_json,resume_prompt
              FROM fashion_photo_recognitions p
             WHERE journey_id=? AND scoped_user_id=? AND status<>'SUPERSEDED' AND expires_at>CURRENT_TIMESTAMP(6)
             ORDER BY created_at DESC,id DESC LIMIT 24
            """,(rs,n)->new Row(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),journey,user);
        var views=new ArrayList<View>();for(var r:rows){if("TEXT_ONLY".equals(r.status())){views.add(view(r));continue;}try{var result=decode(r.result());var image=source(user,result,false);if(isLegacyPersonUpload(journey,user,result,image))continue;r=reconcileUnconfirmed(user,r);views.add(view(r));}catch(IllegalArgumentException invalid){var v=view(r);views.add(new View(v.id(),v.revision(),"NEEDS_RETAKE",v.imageUrl(),v.result(),v.resumePrompt()));}}return List.copyOf(views);
    }

    private boolean isLegacyPersonUpload(String journey, String user, TemporaryGarmentImageAnalyzer.Result result,
                                         LocalImageAssetStore.StoredImage image) {
        if (result.status() != TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION) return false;
        var requests = jdbc.queryForList("""
            SELECT request_id FROM storefront_web_request
             WHERE journey_id=? AND request_kind='MESSAGE'
               AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.workflowAction'))
                   IN ('TRY_ON_SELECTED_OUTFIT','TRY_ON_TEMPORARY_OUTFIT','TRY_ON_SINGLE')
            """, String.class, journey);
        return requests.stream().anyMatch(request -> {
            long event = com.example.ykdsummer.ai.model.LocalRequestIdentity.messageId(user, request);
            String binding = LocalImageAssetStore.sha256((event + "\n" + image.prompt()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return binding.equals(result.turnBinding());
        });
    }
    /** Re-evaluate untouched old-policy observations once; never rewrite a user's decision. */
    private Row reconcileUnconfirmed(String user,Row r){
        var result=decode(r.result());
        if(r.revision()!=1||!"NEEDS_CONFIRMATION".equals(r.status())||result.garments().isEmpty()
                ||result.garments().stream().anyMatch(g->g.evidence()==null||g.evidence().effectiveSource().startsWith("USER_"))
                ||result.garments().stream().allMatch(g->"IGNORED".equals(g.evidence().state())||g.evidence().pixels()!=null&&PhotoPixelColorObserver.VERSION.equals(g.evidence().pixels().path("arbitrationVersion").asText())))return r;
        var original=source(user,result);var bytes=images.readBytes(original);
        var garments=PhotoGarmentTargetSelector.select(result.garments(),r.prompt()).stream().map(g->"IGNORED".equals(g.evidence().state())?g:PhotoPixelColorObserver.observe(bytes,result.contentHash(),g,"USER_SELECTED_REGION".equals(g.evidence().regionSource()))).toList();
        garments=PhotoPixelColorObserver.checkOverlaps(garments);
        if(colorReviewEnabled)garments=requireReview(result,garments);
        garments=garments.stream().map(g->TemporaryGarmentImageAnalyzer.fineColorCheck(g,r.prompt())).toList();
        var status=garments.stream().anyMatch(g->g.evidence().pending())?TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION:TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND;
        var updated=new TemporaryGarmentImageAnalyzer.Result(status,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),result.summary(),garments);
        var next=new Row(r.id(),r.revision()+1,state(updated),r.original(),encode(updated),r.prompt());
        if(jdbc.update("UPDATE fashion_photo_recognitions SET revision=?,status=?,result_json=? WHERE id=? AND revision=? AND status='NEEDS_CONFIRMATION'",next.revision(),next.status(),next.result(),r.id(),r.revision())==0)return r;
        afterCommit(()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,updated);if(status==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND)references.remember(user,updated);});return next;
    }
    public boolean pending(String journey,String user){return current(journey,user).stream().anyMatch(v->Set.of("NEEDS_DIRECTION","NEEDS_CONFIRMATION","REANALYZING","ANALYZING","NEEDS_RETAKE").contains(v.status()));}
    /** Conservative fallback for channels without the web card. Search requests are never treated as confirmations. */
    @Transactional public TextDecision confirmFromText(String user,String text){
        String journey=scopeFor(user);var pending=current(journey,user).stream().filter(v->Set.of("NEEDS_CONFIRMATION","NEEDS_RETAKE").contains(v.status())).toList();
        if(current(journey,user).stream().anyMatch(v->Set.of("ANALYZING","REANALYZING").contains(v.status())))return new TextDecision(true,false,"照片仍在识别，请稍后确认结果；原需求已保留。","");
        if(pending.isEmpty())return new TextDecision(false,false,"","");var view=pending.getFirst();String input=text==null?"":text.strip();
        if(input.equals("不使用照片")||input.equals("本次不使用照片")){var updated=decide(journey,user,new Decision(view.id(),view.revision(),UUID.randomUUID().toString(),null,"TEXT_ONLY",null,null,null,List.of(),null));return new TextDecision(false,true,"本次不使用照片，原来的文字条件保留。",updated.resumePrompt());}
        String guidance=textGuidance(user);
        if(input.length()>64||java.util.regex.Pattern.compile("找|想要|推荐|买|搭配|换|不要|不喜欢").matcher(input).find())return new TextDecision(true,false,guidance,"");
        String direct=TemporaryGarmentImageAnalyzer.colorCode(input);boolean explicit=input.matches(".*(上衣|上装|下装|裤子|外套|连衣裙|衬衫|T恤).*")||!"UNKNOWN".equals(direct)||input.contains("这件")||input.contains("照片")||input.contains("实际")||input.contains("确认");
        if(!explicit)return new TextDecision(true,false,guidance,"");
        String color=direct;
        if("UNKNOWN".equals(color))color=FashionColorTaxonomy.shades().entrySet().stream().filter(e->input.contains(e.getValue().label())).sorted(Comparator.comparingInt((Map.Entry<String,FashionColorTaxonomy.Shade> e)->e.getValue().label().length()).reversed()).map(Map.Entry::getKey).findFirst().orElse("UNKNOWN");
        var options=view.result().garments().stream().filter(g->g.evidence()!=null&&g.evidence().pending()).toList();
        if(options.size()!=1||pending.size()!=1)return new TextDecision(true,false,"有多件衣物需要确认，请点聊天里对应衣物的选项。","");
        var g=options.getFirst();String category=null;
        if(input.matches(".*(上衣|衬衫|T恤|上装).*"))category="TOP";else if(input.matches(".*(裤子|下装|半身裙).*"))category="BOTTOM";else if(input.matches(".*(外套|大衣|夹克).*"))category="OUTERWEAR";else if(input.contains("连衣裙"))category="ONE_PIECE";
        var fields=g.evidence().confirmationFields();
        boolean hasColor=fields.contains("COLOR")&&!"UNKNOWN".equals(color),hasCategory=fields.contains("CATEGORY")&&category!=null;
        if(!hasColor&&!hasCategory)return new TextDecision(true,false,guidance,"");
        String mode=hasColor&&hasCategory?"CONFIRM_FIELDS":"CONFIRM_ONE_FIELD";
        var updated=decide(journey,user,new Decision(view.id(),view.revision(),UUID.randomUUID().toString(),g.anchorId(),mode,hasColor?color:null,hasCategory?category:null,null,List.of(),null));
        boolean stillPending=pending(journey,user);
        return new TextDecision(stillPending,true,stillPending?textGuidance(user):"已保留你确认的衣物属性，继续原来的搭配需求。",updated.resumePrompt());
    }

    public String textGuidance(String user){return userQuestion(current(scopeFor(user),user));}
    public static String userQuestion(List<View> views){
        if(views.stream().anyMatch(v->"NEEDS_DIRECTION".equals(v.status())))return PhotoMatchingIntent.QUESTION;
        if(views.stream().anyMatch(v->Set.of("ANALYZING","REANALYZING").contains(v.status())))return "正在识别照片中的衣物，请稍等，原需求已保留。";
        for(var v:views)if("NEEDS_CONFIRMATION".equals(v.status()))for(var g:v.result().garments())if(g.evidence()!=null&&g.evidence().pending()){
            String name=switch(g.category()){case "TOP"->"上衣";case "BOTTOM"->"下装";case "OUTERWEAR"->"外套";default->"衣物";};
            if(g.evidence().confirmationFields().contains("CATEGORY"))return "照片里这件要保留的是上衣、下装，还是外套？选一下就可以。";
            if(PhotoColorReviewService.technicalFailure(g)&&g.evidence().confirmationFields().equals(List.of("COLOR")))return "视觉复核暂未完成。目前识别为"+FashionColorTaxonomy.label(g.color())+name+"，按这个继续，还是更正实际主色？";
            if(g.evidence().confirmationFields().contains("COLOR"))return "这件"+name+"主要是什么颜色？可以直接回复颜色，或点下面的选项；图案和其他已识别属性会保留。";
        }
        if(views.stream().anyMatch(v->"NEEDS_RETAKE".equals(v.status())))return "这次照片识别没有得到可用的衣物结果。请点下面的重新识别，或补拍要保留的衣服；你的搭配需求已保留。";
        return "";
    }
    /** Publishes a direction-specific verification only into its claimed revision; retains first inventory. */
    @Transactional public View finishDirection(String journey,String user,String id,int revision,String prompt,TemporaryGarmentImageAnalyzer.Result result){
        var r=row(journey,user,id,true);var previous=decode(r.result());
        if(r.revision()!=revision||!"REANALYZING".equals(r.status()))throw new IllegalArgumentException("照片或方向已更新，未采用旧结果");
        if(!previous.assetId().equals(result.assetId())||previous.version()!=result.version()||!previous.contentHash().equals(result.contentHash()))throw new IllegalArgumentException("原照片身份不一致");
        source(user,result);
        jdbc.update("UPDATE fashion_photo_recognitions SET status=?,result_json=?,resume_prompt=? WHERE id=? AND revision=? AND status='REANALYZING'",state(result),encode(result),prompt,r.id(),revision);
        afterCommit(()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,result);if(result.status()==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND)references.remember(user,result);});
        return view(new Row(r.id(),revision,state(result),r.original(),encode(result),prompt));
    }

    public LocalImageAssetStore.StoredImage source(String user,TemporaryGarmentImageAnalyzer.Result result){return source(user,result,true);}
    private LocalImageAssetStore.StoredImage source(String user,TemporaryGarmentImageAnalyzer.Result result,boolean readPixels){
        var asset=images.find(user,result.assetId(),result.version()).orElseThrow(()->new IllegalArgumentException("原照片不可用，请补拍或重新上传"));
        byte[] bytes=readPixels?images.readBytes(asset):null;
        if(!"uploaded".equalsIgnoreCase(asset.source())||!result.contentHash().matches("[0-9a-f]{64}")||!result.contentHash().equals(!readPixels&&asset.contentHash()!=null&&asset.contentHash().matches("[0-9a-f]{64}")?asset.contentHash():LocalImageAssetStore.sha256(bytes==null?images.readBytes(asset):bytes)))throw new IllegalArgumentException("原图身份无法核实，请重新上传");
        if(readPixels&&!Boolean.TRUE.equals(PhotoImageQuality.inspect(bytes).get("usable")))throw new IllegalArgumentException("原图无法可靠解码，请补拍或重新上传清晰照片");return asset;
    }
    public LocalImageAssetStore.StoredImage image(String journey,String user,String id){return source(user,decode(row(journey,user,id,false).result()));}
    public View get(String journey,String user,String id){var r=row(journey,user,id,false);if(!"TEXT_ONLY".equals(r.status()))source(user,decode(r.result()));return view(r);}
    @Transactional public View decide(String journey,String user,Decision d){
        if(d==null||d.requestId()==null)throw new IllegalArgumentException("确认请求缺少编号");
        try{if(!UUID.fromString(d.requestId()).toString().equals(d.requestId()))throw new IllegalArgumentException();}catch(Exception invalid){throw new IllegalArgumentException("确认请求编号无效");}
        Row r=row(journey,user,d.id(),true);var result=decode(r.result());var original="TEXT_ONLY".equals(d.mode())?null:source(user,result);String requestHash=hash(encode(d));
        if(!"TEXT_ONLY".equals(d.mode())&&Set.of("ANALYZING","REANALYZING").contains(r.status()))throw new IllegalArgumentException("照片正在识别，请等待结果");
        if("NEEDS_DIRECTION".equals(r.status())&&!"TEXT_ONLY".equals(d.mode()))throw new IllegalArgumentException(PhotoMatchingIntent.QUESTION);
        var saved=jdbc.query("SELECT request_hash,result_json FROM fashion_photo_recognition_decisions WHERE recognition_id=? AND request_id=?",(rs,n)->Map.of("hash",rs.getString(1),"result",rs.getString(2)),d.id(),d.requestId());
        if(!saved.isEmpty()){if(!requestHash.equals(saved.getFirst().get("hash")))throw new IllegalArgumentException("同一请求编号不能用于不同确认");return decodeView(saved.getFirst().get("result"));}
        if(r.revision()!=d.revision())throw new IllegalArgumentException("识别已更新，请使用最新确认卡");
        if("TEXT_ONLY".equals(d.mode())){
            var ignored=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.PARTIAL,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),"用户明确不使用这张照片作为衣物参考",List.of());
            var next=new Row(r.id(),r.revision()+1,"TEXT_ONLY",r.original(),encode(ignored),r.prompt());var view=view(next);
            jdbc.update("UPDATE fashion_photo_recognitions SET revision=?,status='TEXT_ONLY',result_json=? WHERE id=?",next.revision(),next.result(),r.id());
            jdbc.update("INSERT INTO fashion_photo_recognition_decisions(recognition_id,request_id,request_hash,previous_revision,result_json) VALUES(?,?,?,?,?)",r.id(),d.requestId(),requestHash,r.revision(),encode(view));
            afterCommit(()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,ignored);});return view;
        }
        if("MANUAL_GARMENT".equals(d.mode())){
            if(result.garments().size()>=8)throw new IllegalArgumentException("每张照片最多确认八件衣物");
            if(!Boolean.TRUE.equals(PhotoImageQuality.inspect(images.readBytes(original)).get("usable")))throw new IllegalArgumentException("原图无法可靠取色，请重新上传清晰照片");
            var manual=new PhotoGarmentEvidence("UNKNOWN","UNKNOWN","UNKNOWN","",BigDecimal.ZERO,BigDecimal.ZERO,List.of(),"USER_REGION_REQUIRED",null,"NEEDS_CONFIRMATION","请指定衣物区域、颜色和品类","UNRESOLVED");
            var items=new ArrayList<>(result.garments());items.add(new TemporaryGarmentImageAnalyzer.Garment("manual-"+UUID.randomUUID(),"UNKNOWN","UNKNOWN","UNKNOWN","待你指定的衣物","",BigDecimal.ZERO,"UNKNOWN",BigDecimal.ZERO,manual));
            var updated=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),result.summary(),items);
            var next=new Row(r.id(),r.revision()+1,"NEEDS_CONFIRMATION",r.original(),encode(updated),r.prompt());var view=view(next);
            jdbc.update("UPDATE fashion_photo_recognitions SET revision=?,status='NEEDS_CONFIRMATION',result_json=? WHERE id=?",next.revision(),next.result(),r.id());
            jdbc.update("INSERT INTO fashion_photo_recognition_decisions(recognition_id,request_id,request_hash,previous_revision,result_json) VALUES(?,?,?,?,?)",r.id(),d.requestId(),requestHash,r.revision(),encode(view));
            afterCommit(()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,updated);});return view;
        }
        if(result.garments().isEmpty())throw new IllegalArgumentException("没有可定位衣物，请重新上传清晰照片");
        var garments=new ArrayList<TemporaryGarmentImageAnalyzer.Garment>();boolean found=false;
        for(var g:result.garments()){
            if(!g.anchorId().equals(d.garmentId())){garments.add(g);continue;}found=true;
            var e=g.evidence();if(e==null)throw new IllegalArgumentException("旧识别缺少证据，请重新识别");
            if("IGNORE_GARMENT".equals(d.mode())){
                e=e.revised(e.polygon(),e.regionSource(),e.pixels(),"IGNORED","用户明确本次不使用这件衣物","USER_IGNORED",List.of());
                garments.add(new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),e));continue;
            }
            if("RESET".equals(d.mode())){
                var raw=decode(r.original()).garments().stream().filter(x->x.anchorId().equals(g.anchorId())).findFirst().orElse(new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),e.visionCategory(),e.visionColor(),"UNKNOWN",g.visibleDescription(),g.region(),BigDecimal.ZERO,e.visionFit(),BigDecimal.ZERO,e));
                var rawEvidence=raw.evidence();e=rawEvidence.revised(rawEvidence.polygon(),rawEvidence.regionSource(),rawEvidence.pixels(),"NEEDS_CONFIRMATION","已撤回更正，请重新确认","UNRESOLVED",null);
                garments.add(new TemporaryGarmentImageAnalyzer.Garment(raw.anchorId(),raw.category(),raw.color(),raw.pattern(),raw.visibleDescription(),raw.region(),raw.confidence(),raw.fit(),raw.fitConfidence(),e));continue;
            }
            if("REGION".equals(d.mode())){
                if(!PhotoPixelColorObserver.validRegion(d.polygon(),true))throw new IllegalArgumentException("请在衣物内部圈定有效区域，不能取整张照片");
                e=e.revised(d.polygon(),"USER_SELECTED_REGION",null,"NEEDS_CONFIRMATION","区域重新取色","UNRESOLVED",null);
                var raw=new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),e.visionCategory(),e.visionColor(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),e.visionFit(),g.fitConfidence(),e);
                var observed=PhotoPixelColorObserver.observe(images.readBytes(original),result.contentHash(),raw,true);
                if(colorReviewEnabled){var stale=json.createObjectNode().put("version",PhotoColorReviewService.VERSION).put("status","STALE_REGION").put("reviewCount",0).put("repairCount",0);var oe=observed.evidence();var fields=new LinkedHashSet<>(oe.confirmationFields());fields.add("COLOR");observed=new TemporaryGarmentImageAnalyzer.Garment(observed.anchorId(),observed.category(),observed.color(),observed.pattern(),observed.visibleDescription(),observed.region(),observed.confidence(),observed.fit(),observed.fitConfidence(),oe.revised(oe.polygon(),oe.regionSource(),oe.pixels(),"NEEDS_CONFIRMATION","区域已更改，之前的视觉复核不适用于新区；请确认主色或重新识别","UNRESOLVED",List.copyOf(fields)).reviewed(stale));}
                garments.add(observed);continue;
            }
            if(!Set.of("CONFIRM","CONFIRM_FIELDS","CONFIRM_ONE_FIELD","BROAD","UNSPECIFIED").contains(d.mode()))throw new IllegalArgumentException("确认操作无效");
            boolean single="CONFIRM_ONE_FIELD".equals(d.mode());
            boolean fieldsOnly="CONFIRM_FIELDS".equals(d.mode())||single;
            if(single&&((d.color()==null)==(d.category()==null)||d.fit()!=null||d.pattern()!=null||!e.confirmationFields().contains(d.color()!=null?"COLOR":"CATEGORY")))throw new IllegalArgumentException("请只回答当前待确认的一个属性");
            if(fieldsOnly&&!single&&e.confirmationFields().contains("COLOR")&&(d.color()==null||d.color().isBlank()))throw new IllegalArgumentException("请确认这件衣物的实际主色");
            if(fieldsOnly&&!single&&e.confirmationFields().contains("CATEGORY")&&(d.category()==null||d.category().isBlank()))throw new IllegalArgumentException("请确认这件衣物的品类");
            String color=fieldsOnly&&d.color()==null?g.color():TemporaryGarmentImageAnalyzer.colorCode(d.color());
            if("UNSPECIFIED".equals(d.mode()))color="UNKNOWN";
            else if("UNKNOWN".equals(color)&&!(fieldsOnly&&d.color()==null))throw new IllegalArgumentException("颜色名称尚未识别，请选择颜色或明确不限颜色");
            if("BROAD".equals(d.mode())&&!"MULTICOLOR".equals(color))color=FashionColorTaxonomy.family(color);
            String category=valid(fieldsOnly&&d.category()==null?g.category():d.category(),single&&d.category()==null&&e.confirmationFields().contains("CATEGORY")?Set.of("TOP","BOTTOM","ONE_PIECE","OUTERWEAR","SHOES","BAG","ACCESSORY","UNKNOWN"):Set.of("TOP","BOTTOM","ONE_PIECE","OUTERWEAR","SHOES","BAG","ACCESSORY"),"请确认衣物品类");
            String fit=valid(d.fit()==null?g.fit():d.fit(),Set.of("REGULAR","SLIM","LOOSE","RELAXED","OVERSIZED","UNKNOWN"),"版型选项无效");
            String pattern=valid(d.pattern()==null?g.pattern():d.pattern(),Set.of("SOLID","STRIPED","CHECKED","PRINTED","PLAID","UNKNOWN"),"图案选项无效");
            if(!pattern.equals(g.pattern()))e=e.patterns(null);
            var remaining=new ArrayList<>(e.confirmationFields());
            if(single)remaining.remove(d.color()!=null?"COLOR":"CATEGORY");else remaining.clear();
            e=remaining.isEmpty()?e.decided("USER_CONFIRMED","UNSPECIFIED".equals(d.mode())?"用户明确选择本次不限定照片颜色":"用户已确认本次衣物属性"):e.revised(e.polygon(),e.regionSource(),e.pixels(),"NEEDS_CONFIRMATION","已保留你确认的属性，只需继续回答剩余问题","USER_PARTIAL",remaining);
            garments.add(new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),category,color,pattern,g.visibleDescription(),g.region(),fieldsOnly&&d.category()==null?g.confidence():BigDecimal.ONE,fit,"UNKNOWN".equals(fit)?BigDecimal.ZERO:fieldsOnly&&d.fit()==null?g.fitConfidence():BigDecimal.ONE,e));
        }
        if(!found)throw new IllegalArgumentException("这件衣物不属于本次照片");
        garments=new ArrayList<>(PhotoPixelColorObserver.checkOverlaps(garments));
        boolean allIgnored=garments.stream().allMatch(g->g.evidence()!=null&&"IGNORED".equals(g.evidence().state()));
        var status=allIgnored?TemporaryGarmentImageAnalyzer.Status.PARTIAL:garments.stream().anyMatch(g->g.evidence()!=null&&g.evidence().pending())?TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION:TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND;
        var updated=new TemporaryGarmentImageAnalyzer.Result(status,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),allIgnored?"用户明确不使用这张照片里的衣物作为本次参考":result.summary(),garments);
        var next=new Row(r.id(),r.revision()+1,allIgnored?"TEXT_ONLY":state(updated),r.original(),encode(updated),r.prompt());var view=view(next);
        jdbc.update("UPDATE fashion_photo_recognitions SET revision=?,status=?,result_json=? WHERE id=?",next.revision(),next.status(),next.result(),r.id());
        jdbc.update("INSERT INTO fashion_photo_recognition_decisions(recognition_id,request_id,request_hash,previous_revision,result_json) VALUES(?,?,?,?,?)",r.id(),d.requestId(),requestHash,r.revision(),encode(view));
        // Update the cache only after the transaction commits. A rollback must not expose uncommitted user facts.
        Runnable publish=()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,updated);if(status==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND)references.remember(user,updated);};
        afterCommit(publish);
        return view;
    }
    public TemporaryGarmentImageAnalyzer.Result latestResult(String journey,String user,String asset,int version){
        String key=hash(user+"|"+asset+":"+version);var result=jdbc.query("SELECT result_json FROM fashion_photo_recognitions WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status NOT IN ('SUPERSEDED','REANALYZING','ANALYZING') AND expires_at>CURRENT_TIMESTAMP(6)",(rs,n)->decode(rs.getString(1)),journey,user,key).stream().findFirst().orElse(null);
        return colorReviewEnabled&&PhotoColorReviewService.missingRequiredReview(result)||directionEnabled&&unscopedAutomatic(result)?null:result;
    }
    /** Full original inventory plus per-garment decisions, independent of the last chosen direction. */
    public TemporaryGarmentImageAnalyzer.Result completeInventory(String journey,String user,String id){
        var saved=row(journey,user,id,false);var original=decode(saved.original());var current=decode(saved.result());source(user,original);
        if(!original.assetId().equals(current.assetId())||original.version()!=current.version()||!original.contentHash().equals(current.contentHash()))throw new IllegalArgumentException("完整衣物记录与当前原照片身份不一致");
        var garments=new LinkedHashMap<String,TemporaryGarmentImageAnalyzer.Garment>();original.garments().forEach(g->garments.put(g.anchorId(),g));
        var decisions=jdbc.query("SELECT result_json FROM fashion_photo_recognition_decisions WHERE recognition_id=? ORDER BY previous_revision,request_id",(rs,n)->{
            try{return json.readValue(rs.getString(1),View.class).result();}catch(Exception invalid){throw new IllegalStateException("Invalid garment decision",invalid);}
        },id);
        var snapshots=new ArrayList<>(decisions);snapshots.add(decode(saved.result()));
        for(var snapshot:snapshots){
            if(snapshot==null||!original.assetId().equals(snapshot.assetId())||original.version()!=snapshot.version()||!original.contentHash().equals(snapshot.contentHash()))continue;
            for(var g:snapshot.garments())if(g.evidence()==null||!"IGNORED".equals(g.evidence().state())){
                var before=garments.get(g.anchorId());
                if(before!=null&&before.evidence()!=null&&before.evidence().effectiveSource().startsWith("USER_")
                    &&(g.evidence()==null||!g.evidence().effectiveSource().startsWith("USER_")))continue;
                garments.put(g.anchorId(),g);
            }
        }
        return new TemporaryGarmentImageAnalyzer.Result(original.status(),original.schemaVersion(),original.userScope(),original.turnBinding(),original.assetId(),original.version(),original.contentHash(),original.summary(),List.copyOf(garments.values()));
    }
    public View automaticReviewSnapshot(String user,String asset,int version){
        var saved=jdbc.query("SELECT id,revision,status,original_json,result_json,resume_prompt FROM fashion_photo_recognitions WHERE journey_id=? AND scoped_user_id=? AND image_key=? AND status IN ('READY','NEEDS_CONFIRMATION') AND expires_at>CURRENT_TIMESTAMP(6)",(rs,n)->new Row(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),scopeFor(user),user,hash(user+"|"+asset+":"+version)).stream().findFirst().orElseThrow(()->new IllegalArgumentException("这张照片当前没有可复查的识别记录"));
        source(user,decode(saved.result()));return view(saved);
    }
    @Transactional public View publishAutomaticReview(String user,View expected,TemporaryGarmentImageAnalyzer.Result result){
        var saved=row(scopeFor(user),user,expected.id(),true);
        if(saved.revision()!=expected.revision()||!saved.status().equals(expected.status()))throw new IllegalArgumentException("照片确认状态已更新，旧复核未采用");
        var before=decode(saved.result());source(user,result);
        if(!before.assetId().equals(result.assetId())||before.version()!=result.version()||!before.contentHash().equals(result.contentHash())||before.garments().size()!=result.garments().size())throw new IllegalArgumentException("复核不能更换原图或衣物");
        for(var g:before.garments()){
            var next=result.garments().stream().filter(v->v.anchorId().equals(g.anchorId())).findFirst().orElseThrow(()->new IllegalArgumentException("复核遗漏原衣物"));
            if(g.evidence()!=null&&"USER_CONFIRMED".equals(g.evidence().effectiveSource())&&!g.equals(next))throw new IllegalArgumentException("人工确认的衣物不能被自动复核覆盖");
            if(!g.category().equals(next.category()))throw new IllegalArgumentException("复核不能切换已选衣物的部位");
        }
        var next=new Row(saved.id(),saved.revision()+1,state(result),saved.original(),encode(result),saved.prompt());
        jdbc.update("UPDATE fashion_photo_recognitions SET revision=?,status=?,result_json=? WHERE id=? AND revision=?",next.revision(),next.status(),next.result(),saved.id(),saved.revision());
        afterCommit(()->{references.invalidateImage(user,result.assetId(),result.version());references.rememberAnalysis(user,result);if(result.status()==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND)references.remember(user,result);});
        return view(next);
    }
    @Transactional public void prepareRetry(String journey,String user,String id,int revision){
        var r=row(journey,user,id,true);if(r.revision()!=revision||Set.of("ANALYZING","REANALYZING").contains(r.status()))throw new IllegalArgumentException("识别已更新或仍在处理中，请使用最新按钮");source(user,decode(r.result()));
        jdbc.update("UPDATE fashion_photo_recognitions SET revision=revision+1,status='REANALYZING' WHERE id=?",id);
        afterCommit(()->references.invalidateImage(user,decode(r.result()).assetId(),decode(r.result()).version()));
    }
    public void finishRetry(String journey,String user,String id){jdbc.update("UPDATE fashion_photo_recognitions SET status='NEEDS_RETAKE' WHERE id=? AND journey_id=? AND scoped_user_id=? AND status='REANALYZING'",id,journey,user);}
    private static void afterCommit(Runnable work){if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){work.run();}});else work.run();}
    @org.springframework.scheduling.annotation.Scheduled(initialDelay=60000,fixedDelay=3600000) public void purgeExpired(){jdbc.update("DELETE FROM fashion_photo_recognitions WHERE expires_at<CURRENT_TIMESTAMP(6)");}
    private List<TemporaryGarmentImageAnalyzer.Garment> requireReview(TemporaryGarmentImageAnalyzer.Result result,List<TemporaryGarmentImageAnalyzer.Garment> garments){
        return garments.stream().map(g->{var single=new TemporaryGarmentImageAnalyzer.Result(result.status(),result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),result.summary(),List.of(g));if(!PhotoColorReviewService.missingRequiredReview(single))return g;var e=g.evidence();if(e==null)e=new PhotoGarmentEvidence(g.color(),g.category(),g.fit(),"",BigDecimal.ZERO,BigDecimal.ZERO,List.of(),"UNKNOWN",null,"NEEDS_CONFIRMATION","缺少证据","UNRESOLVED");var fields=new LinkedHashSet<>(e.confirmationFields());fields.add("COLOR");return new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),e.revised(e.polygon(),e.regionSource(),e.pixels(),"NEEDS_CONFIRMATION","旧识别尚无本次必做视觉复核，请重新识别或确认实际主色","UNRESOLVED",List.copyOf(fields)));}).toList();
    }
    private static boolean unscopedAutomatic(TemporaryGarmentImageAnalyzer.Result result){return result!=null&&!TemporaryGarmentImageAnalyzer.SCHEMA_VERSION.equals(result.schemaVersion())&&result.garments().stream().anyMatch(g->g.evidence()==null||!"USER_CONFIRMED".equals(g.evidence().effectiveSource())&&!"IGNORED".equals(g.evidence().state()));}
    private View view(Row r){
        var result=decode(r.result());String status=r.status();
        if(directionEnabled&&Set.of("READY","NEEDS_CONFIRMATION").contains(status)&&unscopedAutomatic(result)){
            var scope=PhotoMatchingIntent.resolve(r.prompt());
            if(scope.needsDirection()){
                result=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),PhotoMatchingIntent.QUESTION,List.of());status="NEEDS_DIRECTION";
            }else{
                var relevant=PhotoMatchingIntent.relevant(result.garments(),scope).stream().filter(g->g.evidence()==null||!"IGNORED".equals(g.evidence().state())).toList();
                var scopedStatus=relevant.isEmpty()?TemporaryGarmentImageAnalyzer.Status.PARTIAL:relevant.stream().anyMatch(g->g.evidence()!=null&&g.evidence().pending())?TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION:TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND;
                result=new TemporaryGarmentImageAnalyzer.Result(scopedStatus,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),relevant.isEmpty()?"旧照片没有可采用的相关衣物，请重新识别或补拍；原需求已保留。":result.summary(),relevant);status=state(result);
            }
        }
        if(colorReviewEnabled&&"READY".equals(status)&&PhotoColorReviewService.missingRequiredReview(result)){
            result=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,result.schemaVersion(),result.userScope(),result.turnBinding(),result.assetId(),result.version(),result.contentHash(),result.summary(),requireReview(result,result.garments()));status="NEEDS_CONFIRMATION";
        }
        return new View(r.id(),r.revision(),status,"/api/storefront/photo-recognition/"+r.id()+"/image",result,r.prompt());
    }
    private static String state(TemporaryGarmentImageAnalyzer.Result r){return r.schemaVersion().endsWith("-queued")?"ANALYZING":r.status()==TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION?"NEEDS_DIRECTION":r.status()==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND?"READY":r.status()==TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION?"NEEDS_CONFIRMATION":r.status()==TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING?"NO_CLOTHING":"NEEDS_RETAKE";}
    private static String valid(String value,Set<String> allowed,String error){if(value==null||!allowed.contains(value))throw new IllegalArgumentException(error);return value;}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private TemporaryGarmentImageAnalyzer.Result decode(String value){try{return json.readValue(value,TemporaryGarmentImageAnalyzer.Result.class);}catch(Exception e){throw new IllegalStateException("识别资料无法读取",e);}}
    private View decodeView(String value){try{return json.readValue(value,View.class);}catch(Exception e){throw new IllegalStateException(e);}}
    private static String hash(String value){return LocalImageAssetStore.sha256(value.getBytes(StandardCharsets.UTF_8));}
}
