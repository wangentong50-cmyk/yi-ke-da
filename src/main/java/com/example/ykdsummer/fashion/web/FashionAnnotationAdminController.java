package com.example.ykdsummer.fashion.web;

import com.example.ykdsummer.fashion.application.FashionAnnotationGovernance;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** Protected by the existing admin port, authentication and CSRF rules. No bulk overwrite tool. */
@RestController
@RequestMapping("/admin/reference-annotations")
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled"},havingValue="true")
public class FashionAnnotationAdminController {
    private final JdbcTemplate jdbc;
    public FashionAnnotationAdminController(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @GetMapping public List<Map<String,Object>> reviewQueue(){
        return jdbc.queryForList("SELECT revision_id,reference_code,content_hash,taxonomy_version,schema_version,source_code,review_status,issues_json,annotation_json,created_at FROM fashion_annotation_revisions WHERE review_status='REVIEW_REQUIRED' ORDER BY created_at,revision_id LIMIT 100");
    }
    @PostMapping("/validate") public Map<String,Object> validate(@RequestBody JsonNode proposal){
        if(proposal.toString().length()>250_000)throw new IllegalArgumentException("Annotation budget exceeded");
        var issues=FashionAnnotationGovernance.issues(proposal);
        return Map.of("taxonomyVersion",FashionAnnotationGovernance.VERSION,"issues",issues,"structurallyValid",issues.isEmpty(),
            "humanReviewed",false,"published",false);
    }
    @GetMapping("/taxonomy") public Map<String,Object> taxonomy(){
        return Map.of("version",FashionAnnotationGovernance.VERSION,"categories",FashionAnnotationGovernance.taxonomy(),
            "aliases",Map.of("POLO_SHIRT","POLO"),"uncertainValues","UNKNOWN");
    }
}
