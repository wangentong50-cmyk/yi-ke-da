package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Human review samples the stored original only and fences concurrent catalog/index changes. */
@Service
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled"},havingValue="true")
public class FashionColorReviewService {
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final LocalImageAssetStore images;
    public FashionColorReviewService(JdbcTemplate jdbc,ObjectMapper json,LocalImageAssetStore images){this.jdbc=jdbc;this.json=json;this.images=images;}
    public record Review(String version,String primary,List<String> secondary,List<List<Double>> polygon,boolean completeVisiblePalette,boolean confirmed,boolean fineShadeConfirmed){
        public Review(String version,String primary,List<String> secondary,List<List<Double>> polygon,boolean completeVisiblePalette,boolean confirmed){this(version,primary,secondary,polygon,completeVisiblePalette,confirmed,false);}
    }
    public List<Map<String,Object>> queue(long after) {
        return jdbc.queryForList("""
            SELECT g.id,l.reference_code,g.item_index,g.display_name,g.color_primary,
              COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.status')),'LABEL_ONLY') AS evidence_status,
              COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.secondaryCoverage')),'UNKNOWN') AS coverage
            FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
            WHERE l.reference_status='ACTIVE' AND g.id>?
              AND (COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.status')),'')<>'ACCEPTED'
                OR COALESCE(JSON_UNQUOTE(JSON_EXTRACT(g.attributes_json,'$.colorProfile.secondaryCoverage')),'') NOT IN ('COMPLETE','CONFIRMED_EMPTY'))
            ORDER BY g.id LIMIT 50
            """,Math.max(0,after));
    }
    private record Row(long id,long lookId,String code,String primary,String secondary,String attributes,String originalAsset,int originalVersion,String sha){}
    private Row row(long id,boolean lock) {
        return jdbc.query("SELECT g.id,g.reference_look_id,l.reference_code,g.color_primary,g.color_secondary_json,g.attributes_json,l.image_asset_id,l.image_asset_version,l.sha256 FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id WHERE g.id=? AND l.reference_status='ACTIVE'"+(lock?" FOR UPDATE":""),
            (rs,n)->new Row(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getInt(8),rs.getString(9)),id).stream().findFirst().orElseThrow(()->new IllegalArgumentException("商品不存在或已停用"));
    }
    private String version(Row r){return LocalImageAssetStore.sha256((r.attributes()+"|"+r.primary()+"|"+r.secondary()+"|"+r.sha()+"|"+r.originalAsset()+":"+r.originalVersion()).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    private byte[] original(Row r){var image=images.find(FashionReferenceImportService.PUBLIC_ASSET_OWNER,r.originalAsset(),r.originalVersion()).orElseThrow(()->new IllegalArgumentException("原图已不可用，不能使用生成图替代取色"));
        byte[] bytes=images.readBytes(image);if(!LocalImageAssetStore.sha256(bytes).equals(r.sha()))throw new IllegalArgumentException("原图指纹不一致，请重新导入核实");return bytes;}
    public byte[] original(long id){return original(row(id,false));}
    public Map<String,Object> detail(long id){var r=row(id,false);try{return Map.of("id",id,"version",version(r),"primary",r.primary(),"secondary",json.readTree(r.secondary()==null?"[]":r.secondary()),"attributes",json.readTree(r.attributes()),"imageUrl","/admin/color-review/"+id+"/image");}catch(Exception e){throw new IllegalStateException("商品颜色资料无法读取",e);}}
    public ObjectNode preview(long id,Review review){return observe(row(id,false),review);}
    private ObjectNode observe(Row r,Review review) {
        if(review==null||!version(r).equals(review.version()))throw new IllegalArgumentException("资料已更新，请重新加载后复核");
        if(!FashionColorTaxonomy.recognized(review.primary())||review.primary().startsWith("EXACT"))throw new IllegalArgumentException("请选择实际主色");
        if(review.secondary()==null||review.secondary().size()>12||review.secondary().stream().anyMatch(c->!FashionColorTaxonomy.recognized(c)))throw new IllegalArgumentException("辅色资料无效");
        try {
            var attrs=(ObjectNode)json.readTree(r.attributes());
            attrs.remove("colorProfile");
            attrs.set("colors",json.valueToTree(Map.of("primaryCode",FashionColorTaxonomy.code(review.primary()),"secondaryCodes",review.secondary().stream().map(FashionColorTaxonomy::code).distinct().toList())));
            attrs.set("colorSampling",json.valueToTree(Map.of("regionApproved",true,"completeVisiblePalette",review.completeVisiblePalette(),"fineShadeConfirmed",review.fineShadeConfirmed(),"polygon",review.polygon()==null?List.of():review.polygon())));
            return FashionOriginalColorSampler.observe(original(r),r.sha(),attrs);
        }catch(IllegalArgumentException e){throw e;}catch(Exception e){throw new IllegalArgumentException("取色区域或资料无效",e);}
    }
    @Transactional
    public Map<String,Object> publish(long id,Review review,String reviewer) {
        if(review==null||!review.confirmed())throw new IllegalArgumentException("请明确确认已复核原图区域和颜色");
        var r=row(id,true);var observed=observe(r,review);
        if(!"ACCEPTED".equals(observed.path("colorProfile").path("status").asText()))throw new IllegalArgumentException("颜色证据未通过，请检查区域和实际主色，不能强制发布");
        String revision=UUID.randomUUID().toString();
        var audit=json.createObjectNode();audit.put("garmentId",id);audit.put("reviewer",reviewer);audit.put("previousVersion",version(r));audit.put("revision",revision);
        try{audit.set("before",json.readTree(r.attributes()));}catch(Exception e){throw new IllegalStateException(e);}
        audit.set("after",observed);
        jdbc.update("INSERT INTO fashion_annotation_revisions(revision_id,reference_code,content_hash,taxonomy_version,schema_version,source_code,review_status,issues_json,annotation_json) VALUES(?,?,?,?,?,'HUMAN_COLOR_REVIEW','HUMAN_REVIEWED','[]',?)",
            revision,r.code(),LocalImageAssetStore.sha256(audit.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),FashionColorTaxonomy.version(),"color-review-v1",audit.toString());
        jdbc.update("UPDATE fashion_reference_garments SET color_primary=?,color_secondary_json=?,attributes_json=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",FashionColorTaxonomy.code(review.primary()),observed.path("colors").path("secondaryCodes").toString(),observed.toString(),id);
        jdbc.update("""
            INSERT INTO fashion_reference_semantic_index_jobs(reference_look_id,operation,status,attempts,next_attempt_at,content_hash,failure_summary,generation)
            VALUES(?,'UPSERT','PENDING',0,CURRENT_TIMESTAMP,'','',1)
            ON DUPLICATE KEY UPDATE operation='UPSERT',status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP,
              lease_until=NULL,content_hash='',failure_summary='',generation=generation+1
            """,r.lookId());
        return Map.of("published",true,"revision",revision,"indexStatus","PENDING","profile",observed.path("colorProfile"));
    }
}
