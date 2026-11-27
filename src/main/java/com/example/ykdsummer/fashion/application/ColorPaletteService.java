package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Versioned palette payloads are atomically published; existing IDs and meanings cannot be repurposed. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class ColorPaletteService implements ApplicationRunner {
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final TransactionTemplate tx;
    public ColorPaletteService(JdbcTemplate jdbc,ObjectMapper json,TransactionTemplate tx){this.jdbc=jdbc;this.json=json;this.tx=tx;}
    public record Publication(long expectedRevision,Map<String,FashionColorTaxonomy.Shade> colors,Map<String,String> aliases){}
    @Override public void run(ApplicationArguments args){
        tx.executeWithoutResult(s->{
            jdbc.update("INSERT IGNORE INTO fashion_color_palette_state(id,revision) VALUES(1,1)");
            jdbc.update("INSERT IGNORE INTO fashion_color_palette_versions(revision,payload_json,published_by) VALUES(1,?,'BUILTIN_SEED')",encode(FashionColorTaxonomy.snapshot()));
        });reload();
    }
    public Map<String,Object> current(){return Map.of("revision",revision(),"palette",FashionColorTaxonomy.snapshot());}
    private long revision(){return jdbc.queryForObject("SELECT revision FROM fashion_color_palette_state WHERE id=1",Long.class);}
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=30000,initialDelay=30000)
    public void reload(){
        var rows=jdbc.query("SELECT v.payload_json FROM fashion_color_palette_versions v JOIN fashion_color_palette_state s ON s.revision=v.revision WHERE s.id=1",(rs,n)->rs.getString(1));
        if(!rows.isEmpty())try{FashionColorTaxonomy.install(json.readValue(rows.getFirst(),FashionColorTaxonomy.Palette.class));}catch(Exception e){throw new IllegalStateException("Published color palette is invalid",e);}
    }
    public synchronized Map<String,Object> publish(Publication value,String reviewer){
        tx.executeWithoutResult(s->{
            long old=jdbc.queryForObject("SELECT revision FROM fashion_color_palette_state WHERE id=1 FOR UPDATE",Long.class);
            if(value==null||old!=value.expectedRevision())throw new IllegalArgumentException("色库版本已更新，请重新加载");
            var stored=jdbc.queryForObject("SELECT payload_json FROM fashion_color_palette_versions WHERE revision=?",String.class,old);
            FashionColorTaxonomy.Palette previous;try{previous=json.readValue(stored,FashionColorTaxonomy.Palette.class);}catch(Exception e){throw new IllegalStateException(e);}
            if(value.colors()==null||!value.colors().entrySet().containsAll(previous.shades().entrySet()))throw new IllegalArgumentException("已发布颜色 ID 和定义必须保留；纠错需独立数据迁移");
            var aliases=new LinkedHashMap<String,String>();
            if(value.aliases()!=null)value.aliases().forEach((k,v)->{String key=k.strip().replace('-','_').replace(' ','_').toUpperCase(Locale.ROOT);if(aliases.putIfAbsent(key,v)!=null)throw new IllegalArgumentException("重复别名");});
            value.colors().forEach((k,v)->{if(aliases.containsKey(k)&&!aliases.get(k).equals(k)||aliases.containsKey(v.label())&&!aliases.get(v.label()).equals(k))throw new IllegalArgumentException("颜色名称或 ID 与别名冲突");aliases.put(k,k);aliases.put(v.label(),k);});
            // Validate without changing the globally visible snapshot before commit.
            var candidate=new FashionColorTaxonomy.Palette("color-palette-db-"+(old+1),value.colors(),aliases);
            FashionColorTaxonomy.validate(candidate);
            jdbc.update("INSERT INTO fashion_color_palette_versions(revision,payload_json,published_by) VALUES(?,?,?)",old+1,encode(candidate),reviewer);
            jdbc.update("UPDATE fashion_color_palette_state SET revision=? WHERE id=1",old+1);
            for(var alias:aliases.entrySet())if(!Objects.equals(previous.aliases().get(alias.getKey()),alias.getValue()))
                jdbc.update("UPDATE fashion_color_term_proposals SET status='APPROVED' WHERE term=? AND status='PENDING'",alias.getKey());
        });reload();return current();
    }
    public void propose(List<String> terms){for(String term:terms)if(!term.isBlank())jdbc.update("INSERT IGNORE INTO fashion_color_term_proposals(term,palette_version) VALUES(?,?)",term.substring(0,Math.min(100,term.length())),FashionColorTaxonomy.version());}
    public List<Map<String,Object>> proposals(){return jdbc.queryForList("SELECT id,term,palette_version,status,created_at FROM fashion_color_term_proposals ORDER BY id DESC LIMIT 100");}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalArgumentException(e);}}
}
