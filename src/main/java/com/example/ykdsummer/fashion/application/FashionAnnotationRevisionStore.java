package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(prefix="app.persistence",name="enabled",havingValue="true")
public class FashionAnnotationRevisionStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    public FashionAnnotationRevisionStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public void capture(String code,JsonNode annotation,List<String> issues,boolean publish){
        try{
            String raw=json.writeValueAsString(annotation);
            if(raw.length()>250_000)throw new IllegalArgumentException("Annotation budget exceeded");
            String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
            jdbc.update("""
                INSERT INTO fashion_annotation_revisions
                (revision_id,reference_code,content_hash,taxonomy_version,schema_version,source_code,review_status,issues_json,annotation_json)
                VALUES (?,?,?,?,?,'LOCAL_IMPORT',?,?,?)
                ON DUPLICATE KEY UPDATE revision_id=revision_id
                """,UUID.randomUUID().toString(),code,hash,FashionAnnotationGovernance.VERSION,
                annotation.path("schemaVersion").asText("UNKNOWN"),issues.isEmpty()?(publish?"VALIDATED_IMPORT":"DRAFT"):"REVIEW_REQUIRED",json.writeValueAsString(issues),raw);
        }catch(RuntimeException failure){throw failure;}catch(Exception failure){throw new IllegalStateException("Cannot preserve annotation revision",failure);}
    }
}
