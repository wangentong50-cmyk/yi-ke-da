package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.*;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Journey-owned selections, independent of the one currently active outfit. No UI-size retention cap. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontGarmentHistoryService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final FashionDatasetCandidateService candidates;
    public StorefrontGarmentHistoryService(JdbcTemplate jdbc,ObjectMapper json,FashionDatasetCandidateService candidates) {
        this.jdbc=jdbc;this.json=json;this.candidates=candidates;
    }
    public List<FashionExternalCandidate> selected(String journey,String user) {
        if(journey==null||journey.isBlank()||user==null||user.isBlank())return List.of();
        var events=jdbc.query("""
            SELECT 'OUTFIT' kind,v.option_json facts,v.created_at occurred,v.source_request_id event_id
            FROM storefront_outfit_versions v JOIN storefront_journeys j ON j.id=v.journey_id AND j.scoped_user_id=v.scoped_user_id
            WHERE v.journey_id=? AND v.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)
            UNION ALL
            SELECT 'SELECT' kind,r.payload_json facts,r.updated_at occurred,r.request_id event_id
            FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id
            WHERE r.journey_id=? AND j.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)
                AND r.request_kind='SELECT' AND r.status='COMPLETE' AND r.http_status=200
                AND JSON_EXTRACT(r.response_json,'$.accepted')=true
            ORDER BY occurred DESC,event_id DESC
            """,(rs,n)->new Event(rs.getString("kind"),rs.getString("facts"),rs.getTimestamp("occurred").toInstant()),journey,user,journey,user);
        List<Page> pages=events.stream().anyMatch(e->"SELECT".equals(e.kind()))?jdbc.query("""
            SELECT JSON_EXTRACT(t.payload_json,'$.attachments') attachments,t.created_at
            FROM storefront_web_timeline t JOIN storefront_journeys j ON j.id=t.journey_id
            WHERE t.journey_id=? AND j.scoped_user_id=? AND t.role='assistant'
                AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)
            ORDER BY t.id DESC
            """,(rs,n)->new Page(rs.getString(1),rs.getTimestamp(2).toInstant()),journey,user):List.of();
        var retained=new LinkedHashMap<String,FashionExternalCandidate>();
        for(var event:events)try {
            if("OUTFIT".equals(event.kind())) {
                var option=json.readValue(event.facts(),FashionSelectedOutfitStore.Option.class);
                for(var g:option.garments())if("EXTERNAL_CANDIDATE".equals(g.scope()))
                    candidates.findByCandidateCode(g.candidateCode())
                        .filter(c->StorefrontVisualGuideService.retainedSourceMatches(c,g))
                        .ifPresent(c->retained.putIfAbsent(c.candidateCode(),c));
            } else {
                var action=json.treeToValue(json.readTree(event.facts()).path("action"),SelectionAction.class);
                if(!Set.of("CATALOG_CANDIDATE","EXTERNAL_COMPANION","TEMPORARY_EXTERNAL_CANDIDATE").contains(action.type()))continue;
                var c=candidates.findByCandidateCode(action.candidateId()).orElse(null);
                if(c==null)continue;
                // A successful selection must also have a matching, versioned displayed image.
                for(var page:pages) {
                    if(page.created().isAfter(event.occurred())||page.attachments()==null)continue;
                    boolean found=false;
                    for(var attachment:json.readTree(page.attachments())) {
                        if(!attachment.path("selectionAction").isObject())continue;
                        if(!action.equals(json.treeToValue(attachment.path("selectionAction"),SelectionAction.class)))continue;
                        var snapshot=StorefrontCandidatePresentation.snapshot(attachment);
                        if(snapshot!=null&&snapshot.matches(c))retained.putIfAbsent(c.candidateCode(),c);
                        found=true;break;
                    }
                    if(found)break;
                }
            }
        }catch(java.io.IOException|IllegalArgumentException invalid){/* Malformed historical rows cannot authorize a new anchor. */}
        return List.copyOf(retained.values());
    }
    private record Event(String kind,String facts,Instant occurred) { }
    private record Page(String attachments,Instant created) { }
}
