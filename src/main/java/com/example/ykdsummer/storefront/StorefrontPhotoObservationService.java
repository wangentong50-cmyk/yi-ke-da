package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Durable observations of original uploads. Never opens interactive photo questions or selects a garment. */
@Service
@ConditionalOnExpression("${app.storefront.enabled:false} && ${app.persistence.enabled:false}")
public class StorefrontPhotoObservationService {
    public static final String VERSION=TemporaryGarmentImageAnalyzer.SCHEMA_VERSION+"-all-slots-v1";
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final LocalImageAssetStore images;
    private final TemporaryGarmentImageAnalyzer analyzer;private final TemporaryGarmentReferenceStore references;
    private final StorefrontTurnStore turns;
    private final StorefrontPhotoConsentStore consents;private final StorefrontProperties properties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentRecoveryStore recoveryStore;
    private PhotoRecognitionWorkflow recognition;
    @org.springframework.beans.factory.annotation.Autowired(required=false) void setRecognition(PhotoRecognitionWorkflow value){recognition=value;}
    private com.example.ykdsummer.persistence.ImageAssetMetadataStore metadata;
    @org.springframework.beans.factory.annotation.Autowired(required=false) void setMetadata(com.example.ykdsummer.persistence.ImageAssetMetadataStore value){metadata=value;}
    private final String worker="photo-observer-"+UUID.randomUUID();
    private final AtomicInteger running=new AtomicInteger();
    private final Map<String,Instant> activeLeases=new ConcurrentHashMap<>();
    private final Map<String,Future<?>> futures=new ConcurrentHashMap<>();
    private volatile boolean stopping;
    private final ExecutorService executor=Executors.newFixedThreadPool(2,r->{var t=new Thread(r,"storefront-photo-observer");t.setDaemon(true);return t;});
    public StorefrontPhotoObservationService(JdbcTemplate jdbc,ObjectMapper json,LocalImageAssetStore images,
            TemporaryGarmentImageAnalyzer analyzer,TemporaryGarmentReferenceStore references,StorefrontTurnStore turns,StorefrontPhotoConsentStore consents,StorefrontProperties properties){
        this.jdbc=jdbc;this.json=json;this.images=images;this.analyzer=analyzer;this.references=references;this.turns=turns;this.consents=consents;this.properties=properties;
    }
    public record Observation(String id,String journey,String user,String request,String asset,int version,String sourceAsset,int sourceVersion,
            String status,String result,Instant expiresAt,int generation,String failureCode,String retryRequest){
        public Observation(String id,String journey,String user,String request,String asset,int version,String sourceAsset,int sourceVersion,String status,String result,Instant expiresAt){this(id,journey,user,request,asset,version,sourceAsset,sourceVersion,status,result,expiresAt,0,"","");}
    }
    /** Only a DB enqueue on the foreground path; asset copying and vision run on the observer worker. */
    public void submit(String journey,String user,String request,String asset,int version){
        if(!consents.isGranted(journey,properties.getPhotoProcessingConsentVersion()))return;
        jdbc.update("""
            INSERT IGNORE INTO storefront_photo_observations
              (observation_id,journey_id,scoped_user_id,source_request_id,timeline_asset_id,timeline_asset_version,analysis_version,uploaded_at,expires_at)
            SELECT ?,j.id,j.scoped_user_id,r.request_id,?,?,?,r.created_at,LEAST(j.expires_at,DATE_ADD(r.created_at,INTERVAL 1 HOUR))
              FROM storefront_journeys j JOIN storefront_web_request r ON r.journey_id=j.id AND r.request_id=?
             WHERE j.id=? AND j.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)
               AND r.created_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 HOUR)
            """,UUID.randomUUID().toString(),asset,version,VERSION,request,journey,user);
        log("PHOTO_OBSERVATION_QUEUED",journey,request,asset+":v"+version);
    }
    private static final String COLUMNS="observation_id,journey_id,scoped_user_id,source_request_id,timeline_asset_id,timeline_asset_version,source_asset_id,source_asset_version,status,result_json,expires_at,retry_generation,failure_code,retry_request_id";
    private Observation row(java.sql.ResultSet r,int n)throws java.sql.SQLException{
        return new Observation(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getInt(6),r.getString(7),r.getInt(8),r.getString(9),r.getString(10),r.getTimestamp(11).toInstant(),r.getInt(12),r.getString(13),r.getString(14));
    }
    public Optional<Observation> latest(String journey,String user){
        if(!consents.isGranted(journey,properties.getPhotoProcessingConsentVersion()))return Optional.empty();
        // Do not silently fall back to an older picture after the latest picture expires.
        return jdbc.query("SELECT "+COLUMNS+" FROM storefront_photo_observations WHERE journey_id=? AND scoped_user_id=? AND analysis_version=? AND EXISTS(SELECT 1 FROM storefront_journeys j WHERE j.id=storefront_photo_observations.journey_id AND j.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)) ORDER BY uploaded_at DESC,id DESC LIMIT 1",this::row,journey,user,VERSION,user)
            .stream().findFirst().filter(v->v.expiresAt().isAfter(Instant.now()));
    }
    public Optional<Observation> owned(String journey,String user,String id){
        return jdbc.query("SELECT "+COLUMNS+" FROM storefront_photo_observations WHERE journey_id=? AND scoped_user_id=? AND observation_id=? AND analysis_version=? AND expires_at>CURRENT_TIMESTAMP(6)",this::row,journey,user,id,VERSION).stream().findFirst();
    }
    /** A quote names one historical upload, not whichever photo happens to be current. */
    public Optional<LocalImageAssetStore.StoredImage> quotedSource(String journey,String user,String request,String timelineAsset,int timelineVersion,String sha){
        if(!consents.isGranted(journey,properties.getPhotoProcessingConsentVersion()))return Optional.empty();
        var matches=jdbc.query("SELECT "+COLUMNS+" FROM storefront_photo_observations o WHERE journey_id=? AND scoped_user_id=? AND source_request_id=? AND timeline_asset_id=? AND timeline_asset_version=? AND analysis_version=? AND status IN ('READY','NEEDS_CONFIRMATION') AND expires_at>CURRENT_TIMESTAMP(6) AND EXISTS(SELECT 1 FROM storefront_journeys j WHERE j.id=o.journey_id AND j.scoped_user_id=o.scoped_user_id AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6))",this::row,journey,user,request,timelineAsset,timelineVersion,VERSION);
        if(matches.size()!=1)return Optional.empty();
        var o=matches.getFirst();var r=result(o);
        if(r==null||!com.example.ykdsummer.common.security.OpaqueUserKey.from(user).equals(r.userScope())||!sha.equals(r.contentHash())||!TemporaryGarmentImageAnalyzer.SCHEMA_VERSION.equals(r.schemaVersion()))return Optional.empty();
        var original=images.find(user,r.assetId(),r.version()).filter(i->{var bytes=images.readBytes(i);return bytes!=null&&sha.equals(LocalImageAssetStore.sha256(bytes));});
        if(original.isEmpty())return Optional.empty();
        // Restore reviewed slots only. Pending roles stay pending; no direction choice is made here.
        available(o,r);
        return original;
    }
    @Scheduled(fixedDelay=1500)
    public void poll(){
        if(stopping)return;
        activeLeases.forEach((token,deadline)->{
            if(deadline.isAfter(Instant.now()))jdbc.update("UPDATE storefront_photo_observations SET lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 45 SECOND) WHERE status='RUNNING' AND lease_owner=? AND lease_until>CURRENT_TIMESTAMP(6)",token);
            else {var f=futures.remove(token);if(f!=null)f.cancel(true);activeLeases.remove(token);}
        });
        jdbc.update("UPDATE storefront_photo_observations SET status='FAILED',failure_code='ATTEMPTS_EXHAUSTED',lease_owner=NULL,lease_until=NULL WHERE status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6) AND attempt_count>=2");
        while(running.get()<2){
            var ids=jdbc.queryForList("""
                SELECT o.observation_id FROM storefront_photo_observations o JOIN storefront_journeys j ON j.id=o.journey_id
                 WHERE o.expires_at>CURRENT_TIMESTAMP(6) AND j.expires_at>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL
                   AND o.analysis_version=? AND o.attempt_count<2
                   AND (o.status='QUEUED' OR o.status='RUNNING' AND o.lease_until<CURRENT_TIMESTAMP(6))
                 ORDER BY o.id LIMIT 1
                """,String.class,VERSION);
            if(ids.isEmpty())break;String id=ids.getFirst();
            String token=worker+":"+UUID.randomUUID();
            if(jdbc.update("UPDATE storefront_photo_observations SET status='RUNNING',lease_owner=?,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 45 SECOND),attempt_count=attempt_count+1 WHERE observation_id=? AND (status='QUEUED' OR status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6)) AND attempt_count<2",token,id)!=1)break;
            activeLeases.put(token,Instant.now().plusSeconds(150));
            running.incrementAndGet();var future=executor.submit(()->{try{run(id,token);}finally{activeLeases.remove(token);futures.remove(token);running.decrementAndGet();}});futures.put(token,future);
        }
        dispatchWaits();
    }
    private void run(String id,String token){
        var o=jdbc.query("SELECT "+COLUMNS+" FROM storefront_photo_observations WHERE observation_id=? AND lease_owner=? AND status='RUNNING'",this::row,id,token).stream().findFirst().orElse(null);
        if(o==null)return;
        try(var scope=RecommendationPreferenceContext.open(o.user(),o.journey(),executionRequest(o));
            var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(150)))){
            if(recoveryStore!=null)AgentExecutionBudgetHolder.current().ifPresent(b->recoveryStore.attach(b,o.journey(),o.user(),budgetKey(o),kind->true));
            PipelineDiagnostics.record("PHOTO_OBSERVATION_EXECUTION",Map.of("observation",o.id(),"generation",o.generation(),"budgetKey",budgetKey(o)));
            log("PHOTO_OBSERVATION_STARTED",o.journey(),o.request(),o.id());
            if(!consents.isGranted(o.journey(),properties.getPhotoProcessingConsentVersion()))throw new IllegalArgumentException("PHOTO_CONSENT_EXPIRED");
            var original=images.find("storefront-timeline:"+o.journey(),o.asset(),o.version()).filter(i->"uploaded".equalsIgnoreCase(i.source())).orElseThrow(()->new IllegalArgumentException("ORIGINAL_UNAVAILABLE"));
            byte[] bytes=images.readBytes(original);if(bytes==null||bytes.length==0)throw new IllegalArgumentException("ORIGINAL_EMPTY");
            var source=images.saveIncomingIdempotent(o.user(),"原照片衣物观察",bytes,original.mediaType(),"photo-observation:"+o.id(),false);
            images.markTemporaryVersion(o.user(),source,o.expiresAt());
            if(metadata!=null){metadata.record(o.user(),source,images instanceof OssImageAssetStore?"oss":"local");metadata.markTemporary(o.user(),source,o.expiresAt());}
            var result=analyzer.observe(o.user(),executionRequest(o),source.assetId(),source.version());
            if(stopping){release(id,token);return;}
            boolean found=!result.garments().isEmpty()&&Set.of(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION).contains(result.status());
            if(found&&o.result()!=null&&!o.result().isBlank()){
                var previous=result(o);
                if(previous!=null&&!previous.garments().isEmpty()&&previous.contentHash().equals(result.contentHash()))
                    result=mergeAlias(previous,result); // Keep missing slots and human decisions even on a successful partial rescan.
            }
            String state=found?(result.status()==TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND?"READY":"NEEDS_CONFIRMATION"):"FAILED";
            int changed=jdbc.update("UPDATE storefront_photo_observations SET source_asset_id=?,source_asset_version=?,status=?,result_json=CASE WHEN ? THEN ? ELSE result_json END,failure_code=?,lease_owner=NULL,lease_until=NULL WHERE observation_id=? AND lease_owner=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6) AND expires_at>CURRENT_TIMESTAMP(6)",source.assetId(),source.version(),state,found,encode(result),found?"":result.status().name(),o.id(),token);
            log(changed==1?"PHOTO_OBSERVATION_FINISHED":"PHOTO_OBSERVATION_LATE_IGNORED",o.journey(),o.request(),o.id()+":"+state);
        }catch(Exception failure){
            if(stopping){release(id,token);return;}
            String code=failure instanceof AiGatewayException gateway?gateway.kind().name():failure.getClass().getSimpleName();
            jdbc.update("UPDATE storefront_photo_observations SET status='FAILED',failure_code=?,lease_owner=NULL,lease_until=NULL WHERE observation_id=? AND lease_owner=? AND status='RUNNING'",code,o.id(),token);
            log("PHOTO_OBSERVATION_FAILED",o.journey(),o.request(),o.id()+":"+code);
        }
    }
    private void release(String id,String token){jdbc.update("UPDATE storefront_photo_observations SET status='QUEUED',lease_owner=NULL,lease_until=NULL WHERE observation_id=? AND lease_owner=? AND status='RUNNING'",id,token);}
    public TemporaryGarmentImageAnalyzer.Result result(Observation o){
        if(o.result()==null||o.result().isBlank())return null;
        try{
            var base=json.readValue(o.result(),TemporaryGarmentImageAnalyzer.Result.class);
            var confirmed=recognition==null?null:recognition.latestResult(o.journey(),o.user(),base.assetId(),base.version());
            if(confirmed==null&&recognition!=null){
                // Foreground direction/confirmation and the background observer can copy the
                // same upload to different owned asset IDs. Garment IDs belong to each analysis,
                // so overlay unique verified roles and keep the untouched complete inventory.
                var original=recognition.current(o.journey(),o.user()).stream()
                    .filter(v->"READY".equals(v.status()))
                    .map(PhotoRecognitionWorkflow.View::result)
                    .filter(r->r!=null&&base.contentHash().matches("[a-f0-9]{64}")
                        &&base.contentHash().equals(r.contentHash())
                        &&Set.of(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION).contains(r.status()))
                    .findFirst();
                if(original.isPresent()){
                    // current() already rejects expired, foreign and changed source pixels.
                    // Verify the source again before treating an alias as this original photo.
                    recognition.source(o.user(),original.get());
                    var selected=original.get();var canonical=selected;
                    if(base.garments().isEmpty()){
                        var view=recognition.current(o.journey(),o.user()).stream().filter(v->v.result().equals(selected)).findFirst().orElseThrow();
                        var inventory=recognition.completeInventory(o.journey(),o.user(),view.id());
                        if(inventory!=null)canonical=inventory;
                        return canonical;
                    }
                    return mergeAlias(base,canonical);
                }
            }
            if(confirmed==null||!base.contentHash().equals(confirmed.contentHash()))return base;
            var changed=new HashMap<String,TemporaryGarmentImageAnalyzer.Garment>();
            confirmed.garments().forEach(g->changed.put(g.anchorId(),g));
            var merged=new ArrayList<TemporaryGarmentImageAnalyzer.Garment>();
            base.garments().forEach(g->merged.add(changed.getOrDefault(g.anchorId(),g)));
            var known=base.garments().stream().map(TemporaryGarmentImageAnalyzer.Garment::anchorId).collect(java.util.stream.Collectors.toSet());
            confirmed.garments().stream().filter(g->!known.contains(g.anchorId())).forEach(merged::add);
            return withGarments(base,List.copyOf(merged),stateOf(merged));
        }catch(Exception invalid){throw new IllegalStateException("Invalid original-photo observation",invalid);}
    }
    public static String budgetKey(Observation o){return "photo:"+o.id()+(o.generation()==0?"":":g"+o.generation());}
    private static String executionRequest(Observation o){return o.generation()>0&&o.retryRequest()!=null&&!o.retryRequest().isBlank()?o.retryRequest():o.request();}
    private static TemporaryGarmentImageAnalyzer.Status stateOf(List<TemporaryGarmentImageAnalyzer.Garment> garments){
        return garments.stream().anyMatch(g->g.evidence()==null||g.evidence().pending()||"WAITING_DIRECTION".equals(g.evidence().state()))?TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION:TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND;
    }
    /** Local garment IDs are analysis-specific. Alias overlays require unique matching roles and identical pixels. */
    static TemporaryGarmentImageAnalyzer.Result mergeAlias(TemporaryGarmentImageAnalyzer.Result base,TemporaryGarmentImageAnalyzer.Result alias){
        if(!base.contentHash().equals(alias.contentHash()))throw new IllegalArgumentException("原照片指纹不一致");
        var merged=new ArrayList<>(base.garments());
        for(var g:alias.garments()){
            if(g.evidence()!=null&&"IGNORED".equals(g.evidence().state()))continue;
            var sameRole=merged.stream().filter(v->v.category().equals(g.category())).toList();
            if(sameRole.size()>1||alias.garments().stream().filter(v->v.category().equals(g.category())).count()>1)continue;
            if(sameRole.size()==1){
                var previous=sameRole.getFirst();
                if(previous.evidence()!=null&&previous.evidence().effectiveSource().startsWith("USER_")
                    &&(g.evidence()==null||!g.evidence().effectiveSource().startsWith("USER_")))continue;
                merged.set(merged.indexOf(previous),renamed(g,previous.anchorId()));
            }else{
                String id="alias-"+LocalImageAssetStore.sha256((alias.assetId()+":"+alias.version()+":"+g.anchorId()).getBytes(StandardCharsets.UTF_8)).substring(0,20);
                merged.add(renamed(g,id));
            }
        }
        return withGarments(base,merged,stateOf(merged));
    }
    private static TemporaryGarmentImageAnalyzer.Garment renamed(TemporaryGarmentImageAnalyzer.Garment g,String id){return new TemporaryGarmentImageAnalyzer.Garment(id,g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),g.evidence());}
    private void publish(Observation o,TemporaryGarmentImageAnalyzer.Result result){
        String encoded=encode(result);if(encoded.equals(o.result())||result.garments().isEmpty())return;
        jdbc.update("UPDATE storefront_photo_observations SET result_json=? WHERE observation_id=? AND journey_id=? AND scoped_user_id=? AND retry_generation=? AND result_json=? AND expires_at>CURRENT_TIMESTAMP(6)",encoded,o.id(),o.journey(),o.user(),o.generation(),o.result());
    }
    /** Review a newly selected slot from saved original regions instead of asking the user to repeat recognition. */
    public TemporaryGarmentImageAnalyzer.Result prepareGarment(Observation o,TemporaryGarmentImageAnalyzer.Result inventory,String garmentId){
        var g=inventory.garments().stream().filter(v->v.anchorId().equals(garmentId)).findFirst().orElseThrow(()->new IllegalArgumentException("原衣物编号已变化"));
        var e=g.evidence();
        boolean staleReadyReview=e!=null&&!e.pending()&&com.example.ykdsummer.ai.service.PhotoColorReviewService.missingRequiredReview(
            withGarments(inventory,List.of(g),TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND));
        boolean untouched=e==null||"WAITING_DIRECTION".equals(e.state())||"INITIAL_INVENTORY".equals(e.effectiveSource())||staleReadyReview;
        if(!untouched){publish(o,inventory);return inventory;}
        var reviewed=analyzer.verifyObservedGarment(o.user(),RecommendationPreferenceContext.current().requestId(),inventory,g.anchorId());
        if(!inventory.assetId().equals(reviewed.assetId())||inventory.version()!=reviewed.version()||!inventory.contentHash().equals(reviewed.contentHash())
            ||reviewed.garments().size()!=1||!reviewed.garments().getFirst().anchorId().equals(g.anchorId())||!reviewed.garments().getFirst().category().equals(g.category()))
            throw new IllegalStateException("原照片本次部位复核未完成，原衣物和其他部位已保留");
        var garments=new ArrayList<>(inventory.garments());garments.set(garments.indexOf(g),reviewed.garments().getFirst());
        var result=withGarments(inventory,garments,stateOf(garments));publish(o,result);
        PipelineDiagnostics.record("PHOTO_SLOT_REVIEWED",Map.of("observation",o.id(),"garment",g.anchorId(),"slot",g.category()));return result;
    }
    public String failureMessage(Observation o){return switch(o.failureCode()){
        case "AGENT_ROUND_LIMIT"->"这次识别的执行时限或调用额度已用完，照片和搭配条件已保留，可以重新识别。";
        case "ORIGINAL_UNAVAILABLE","IllegalArgumentException"->"原照片当前不可用，搭配条件已保留，请重新上传原照片。";
        case "ATTEMPTS_EXHAUSTED"->"这次后台识别未完成，照片和搭配条件已保留，可以重新识别。";
        default->"照片识别服务暂时未完成，原照片和搭配条件已保留，可以重新识别。";};}
    public List<TemporaryGarmentReferenceStore.Reference> available(Observation o){
        return available(o,result(o));
    }
    public List<TemporaryGarmentReferenceStore.Reference> available(Observation o,TemporaryGarmentImageAnalyzer.Result r){
        if(r==null)return List.of();
        var ready=r.garments().stream().filter(g->g.evidence()!=null&&!g.evidence().pending()&&!Set.of("IGNORED","WAITING_DIRECTION").contains(g.evidence().state())&&g.confidence().doubleValue()>=.7&&Set.of("TOP","BOTTOM","OUTERWEAR").contains(g.category())).toList();
        if(ready.isEmpty())return List.of();
        return references.restoreConfirmedAnalysis(o.user(),withGarments(r,ready,TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND),images);
    }
    public static TemporaryGarmentImageAnalyzer.Result withGarments(TemporaryGarmentImageAnalyzer.Result r,List<TemporaryGarmentImageAnalyzer.Garment> garments,TemporaryGarmentImageAnalyzer.Status status){
        return new TemporaryGarmentImageAnalyzer.Result(status,r.schemaVersion(),r.userScope(),r.turnBinding(),r.assetId(),r.version(),r.contentHash(),r.summary(),garments);
    }
    public Map<String,Object> context(String journey,String user){
        var value=latest(journey,user);if(value.isEmpty())return Map.of("status","NOT_OBSERVED");
        var o=value.get();var r=result(o);var refs=available(o);
        var garments=r==null?List.of():r.garments().stream().map(g->{
            var m=new LinkedHashMap<String,Object>();m.put("garmentId",g.anchorId());m.put("category",g.category());m.put("description",g.visibleDescription());m.put("color",g.color());m.put("fit",g.fit());m.put("pattern",g.pattern());
            m.put("status",g.evidence()==null||g.evidence().pending()||"WAITING_DIRECTION".equals(g.evidence().state())?"NEEDS_CONFIRMATION":"READY");
            refs.stream().filter(v->v.anchorId().equals(g.anchorId())).findFirst().ifPresent(v->m.put("referenceId",v.id()));return m;
        }).toList();
        return Map.of("observationId",o.id(),"photoId",o.asset(),"photoVersion",o.version(),"status",o.status(),"purpose","BACKGROUND_OBSERVATION","garments",garments);
    }
    public void await(String journey,String user,String request,Observation o,Object query,String raw,String garment){
        String resume=UUID.nameUUIDFromBytes((journey+":"+request+":photo-resume").getBytes(StandardCharsets.UTF_8)).toString();
        jdbc.update("UPDATE storefront_photo_observation_waits SET status='CANCELLED' WHERE journey_id=? AND scoped_user_id=? AND request_id<>? AND status='WAITING'",journey,user,request);
        jdbc.update("""
            INSERT INTO storefront_photo_observation_waits(journey_id,request_id,scoped_user_id,observation_id,payload_json,resume_request_id,expires_at)
            VALUES(?,?,?,?,?,?,LEAST(?,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 3 MINUTE)))
            ON DUPLICATE KEY UPDATE payload_json=VALUES(payload_json)
            """,journey,request,user,o.id(),encode(Map.of("query",query,"raw",raw,"garmentId",garment)),resume,Timestamp.from(o.expiresAt()));
        log("PHOTO_MATCH_WAITING",journey,request,o.id());
    }
    private void dispatchWaits(){
        var waits=jdbc.queryForList("""
            SELECT w.journey_id,w.request_id,w.resume_request_id FROM storefront_photo_observation_waits w
              JOIN storefront_photo_observations o ON o.observation_id=w.observation_id
              JOIN storefront_journeys j ON j.id=w.journey_id AND j.scoped_user_id=w.scoped_user_id
             WHERE w.status='WAITING' AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)
               AND (o.status NOT IN ('QUEUED','RUNNING') OR w.expires_at<CURRENT_TIMESTAMP(6) OR o.expires_at<CURRENT_TIMESTAMP(6)) LIMIT 12
            """);
        for(var w:waits){String journey=w.get("journey_id").toString(),request=w.get("request_id").toString(),resume=w.get("resume_request_id").toString();
            if(turns.enqueuePhotoMatchResume(journey,resume,request))jdbc.update("UPDATE storefront_photo_observation_waits SET status='ENQUEUED' WHERE journey_id=? AND request_id=? AND status='WAITING'",journey,request);
        }
    }
    public record Waiting(String observation,String query,String raw,String garment,boolean timedOut){}
    public Optional<Waiting> waiting(String journey,String user,String request){
        return jdbc.query("SELECT observation_id,payload_json,expires_at FROM storefront_photo_observation_waits WHERE journey_id=? AND scoped_user_id=? AND request_id=? AND status IN ('WAITING','ENQUEUED')",(rs,n)->{
            try{var p=json.readTree(rs.getString(2));return new Waiting(rs.getString(1),p.path("query").toString(),p.path("raw").asText(),p.path("garmentId").asText(),rs.getTimestamp(3).toInstant().isBefore(Instant.now()));}catch(Exception e){throw new IllegalStateException(e);}
        },journey,user,request).stream().findFirst();
    }
    public void finishWait(String journey,String request){jdbc.update("UPDATE storefront_photo_observation_waits SET status='DONE' WHERE journey_id=? AND request_id=?",journey,request);}
    public boolean retry(String journey,String user,String id){
        return retry(journey,user,id,UUID.randomUUID().toString());
    }
    public boolean retry(String journey,String user,String id,String request){
        if(request==null||request.isBlank()||request.length()>100||latest(journey,user).filter(o->o.id().equals(id)).isEmpty())return false;
        // Keep the last good inventory, original TTL and the current generation on automatic redelivery.
        int changed=jdbc.update("UPDATE storefront_photo_observations SET status='QUEUED',attempt_count=0,failure_code='',retry_generation=retry_generation+1,retry_request_id=? WHERE journey_id=? AND scoped_user_id=? AND observation_id=? AND retry_request_id<>? AND status IN ('FAILED','READY','NEEDS_CONFIRMATION') AND expires_at>CURRENT_TIMESTAMP(6)",request,journey,user,id,request);
        if(changed==1){log("PHOTO_OBSERVATION_RETRY_GENERATION",journey,request,id);return true;}
        Integer same=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_photo_observations WHERE journey_id=? AND scoped_user_id=? AND observation_id=? AND retry_request_id=? AND expires_at>CURRENT_TIMESTAMP(6)",Integer.class,journey,user,id,request);
        return same!=null&&same==1;
    }
    public void activate(Observation o,TemporaryGarmentImageAnalyzer.Garment g,String prompt){
        if(recognition==null)throw new IllegalArgumentException("照片属性确认暂时不可用，请稍后重试");
        var r=withGarments(result(o),List.of(g),TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION);
        recognition.activateObserved(o.user(),prompt,r);
    }
    @Scheduled(initialDelay=3600000,fixedDelay=3600000)
    public void purgeExpired(){
        jdbc.update("DELETE FROM storefront_photo_observation_waits WHERE expires_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 HOUR)");
        jdbc.update("DELETE FROM storefront_photo_observations WHERE expires_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 HOUR)");
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private static void log(String event,String journey,String request,String detail){LoggerFactory.getLogger("PIPELINE_TRACE").info("event={} journey={} request={} detail={}",event,journey,request,detail);}
    @PreDestroy public void close(){stopping=true;executor.shutdownNow();}
}
