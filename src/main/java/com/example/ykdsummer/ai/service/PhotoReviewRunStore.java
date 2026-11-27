package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Per original-image call cap, reserved before network I/O and fenced by a lease. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class PhotoReviewRunStore {
    public record Lease(String key,String owner,int calls,String cached,boolean busy){}
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;
    public PhotoReviewRunStore(JdbcTemplate jdbc,PlatformTransactionManager manager){this.jdbc=jdbc;tx=new TransactionTemplate(manager);}
    public Lease claim(String user,LocalImageAssetStore.StoredImage image,String sha,String input,boolean force){
        String key=LocalImageAssetStore.sha256((user+"|"+image.assetId()+"|"+image.version()+"|"+sha+"|"+PhotoColorReviewService.VERSION).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return tx.execute(status->{
            jdbc.update("INSERT IGNORE INTO photo_color_review_runs(review_key,scoped_user_id,asset_id,asset_version,source_sha256,policy_version,input_hash,expires_at) VALUES(?,?,?,?,?,?,?,?)",key,user,image.assetId(),image.version(),sha,PhotoColorReviewService.VERSION,input,Timestamp.from(image.createdAt().plusSeconds(3600)));
            var rows=jdbc.queryForList("SELECT model_calls,result_json,input_hash,lease_until,expires_at FROM photo_color_review_runs WHERE review_key=? AND scoped_user_id=? FOR UPDATE",key,user);
            if(rows.isEmpty())return new Lease(key,"",3,null,true);var r=rows.getFirst();int calls=((Number)r.get("model_calls")).intValue();
            String cached=r.get("result_json")==null?null:r.get("result_json").toString();
            if(!((Timestamp)r.get("expires_at")).toInstant().isAfter(Instant.now()))return new Lease(key,"",calls,null,true);
            if(r.get("lease_until") instanceof Timestamp until&&until.toInstant().isAfter(Instant.now()))return new Lease(key,"",calls,null,true);
            if(cached!=null&&(!force&&input.equals(r.get("input_hash"))||calls>=3))return new Lease(key,"",calls,cached,false);
            String owner=UUID.randomUUID().toString();jdbc.update("UPDATE photo_color_review_runs SET lease_owner=?,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 160 SECOND),input_hash=? WHERE review_key=?",owner,input,key);
            return new Lease(key,owner,calls,null,false);
        });
    }
    public boolean reserve(Lease lease){return jdbc.update("UPDATE photo_color_review_runs SET model_calls=model_calls+1 WHERE review_key=? AND lease_owner=? AND model_calls<3 AND lease_until>CURRENT_TIMESTAMP(6) AND expires_at>CURRENT_TIMESTAMP(6)",lease.key(),lease.owner())==1;}
    public void checkpoint(Lease lease,String result){jdbc.update("UPDATE photo_color_review_runs SET result_json=? WHERE review_key=? AND lease_owner=? AND lease_until>CURRENT_TIMESTAMP(6) AND expires_at>CURRENT_TIMESTAMP(6)",result,lease.key(),lease.owner());}
    public void release(Lease lease){if(!lease.owner().isBlank())jdbc.update("UPDATE photo_color_review_runs SET lease_owner=NULL,lease_until=NULL WHERE review_key=? AND lease_owner=?",lease.key(),lease.owner());}
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=3600000)
    public void purge(){jdbc.update("DELETE FROM photo_color_review_runs WHERE expires_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 HOUR)");jdbc.update("DELETE FROM agent_request_recovery WHERE updated_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 7 DAY)");}
}
