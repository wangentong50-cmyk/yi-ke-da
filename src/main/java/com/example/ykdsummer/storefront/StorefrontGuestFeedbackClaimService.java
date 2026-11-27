package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Claim only the authenticated guest session immediately before this member login, never device history. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontGuestFeedbackClaimService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final StorefrontCandidateFeedbackStore feedback;
    private final StorefrontCandidateFeedbackService service;
    public StorefrontGuestFeedbackClaimService(JdbcTemplate jdbc,ObjectMapper json,StorefrontCandidateFeedbackStore feedback,
            StorefrontCandidateFeedbackService service){this.jdbc=jdbc;this.json=json;this.feedback=feedback;this.service=service;}
    public void offer(StorefrontIdentityRepository.Session guest,StorefrontIdentityRepository.Session member) {
        if(guest==null||!"GUEST".equals(guest.principalType())||!"MEMBER".equals(member.principalType())
                ||guest.storeId()!=member.storeId()||!guest.deviceId().equals(member.deviceId())
                ||!guest.journey().active(Instant.now()))return;
        Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_candidate_feedback WHERE journey_id=? AND scoped_user_id=? AND status='ACTIVE'",Integer.class,guest.journeyId(),guest.scopedUserId());
        if(count==null||count==0)return;
        jdbc.update("INSERT INTO storefront_guest_feedback_claims(ticket,guest_journey_id,guest_user_id,member_user_id,member_session_hash,expires_at) VALUES(?,?,?,?,?,?)",
                UUID.randomUUID().toString(),guest.journeyId(),guest.scopedUserId(),member.scopedUserId(),member.sessionKeyHash(),java.sql.Timestamp.from(Instant.now().plusSeconds(900)));
    }
    public List<Map<String,Object>> offers(StorefrontIdentityRepository.Session member) {
        if(!"MEMBER".equals(member.principalType()))return List.of();
        return jdbc.query("SELECT ticket FROM storefront_guest_feedback_claims WHERE member_session_hash=? AND member_user_id=? AND claimed=FALSE AND expires_at>CURRENT_TIMESTAMP",
                (rs,n)->Map.<String,Object>of("ticket",rs.getString(1),"label","把刚才游客体验的反馈保存到我的账号"),member.sessionKeyHash(),member.scopedUserId());
    }
    @Transactional
    public int claim(StorefrontIdentityRepository.Session member,String ticket) {
        if(!"MEMBER".equals(member.principalType()))throw new IllegalArgumentException("请先登录会员");
        var rows=jdbc.query("SELECT guest_journey_id,guest_user_id,claimed FROM storefront_guest_feedback_claims WHERE ticket=? AND member_session_hash=? AND member_user_id=? AND expires_at>CURRENT_TIMESTAMP FOR UPDATE",
                (rs,n)->new Claim(rs.getString(1),rs.getString(2),rs.getBoolean(3)),ticket,member.sessionKeyHash(),member.scopedUserId());
        if(rows.isEmpty())throw new IllegalArgumentException("这条认领已失效，或不属于刚才的体验");
        Claim claim=rows.getFirst();if(claim.claimed())return 0;
        var events=jdbc.queryForList("SELECT * FROM storefront_candidate_feedback WHERE journey_id=? AND scoped_user_id=? AND status='ACTIVE'",claim.journey(),claim.user());
        int count=0;
        for(var event:events) {
            String sourceId=(String)event.get("feedback_id");var row=feedback.find(claim.journey(),sourceId,claim.user());
            var updates=feedback.updates(row).stream().filter(p->FashionVisualFeatures.DIMENSIONS.contains(p.dimensionCode())&&"CATEGORY".equals(p.scopeType())).toList();
            String id=UUID.nameUUIDFromBytes((ticket+":"+sourceId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            feedback.record(member.journeyId(),id,member.scopedUserId(),(String)event.get("candidate_code"),read((String)event.get("action_json")),
                    read((String)event.get("reasons_json")),updates,read((String)event.get("original_batch_json")));
            service.savePreferences(member.scopedUserId(),updates,member.journeyId(),id);
            feedback.saved(member.journeyId(),id,member.scopedUserId());count++;
        }
        jdbc.update("UPDATE storefront_guest_feedback_claims SET claimed=TRUE WHERE ticket=?",ticket);
        return count;
    }
    private Object read(String value){try{return json.readTree(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private record Claim(String journey,String user,boolean claimed){ }
}
