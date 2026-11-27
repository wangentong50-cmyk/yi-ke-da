package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.ColorIntentResolver;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Durable clarification is bound to server user/journey/request; a short answer resumes its original goal. */
@Deprecated(forRemoval=true)
public class ColorConversationService {
    private final JdbcTemplate jdbc;private final ColorPaletteService palette;private final ColorPolicyStore policies;
    public ColorConversationService(JdbcTemplate jdbc,ColorPaletteService palette,ColorPolicyStore policies){this.jdbc=jdbc;this.palette=palette;this.policies=policies;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ColorLongTailInterpreter interpreter;
    @Transactional public Prepared enrich(String user,String journey,String request,Prepared prepared){
        if(interpreter==null||prepared.question().isBlank()||prepared.prompt().matches("(?s).*(一点点|点缀).*"))return prepared;
        var codes=interpreter.candidates(prepared.prompt());
        var pending=jdbc.queryForList("SELECT request_id FROM fashion_color_clarifications WHERE scoped_user_id=? AND journey_id=? FOR UPDATE",user,journey);
        if(pending.isEmpty()||!request.equals(pending.getFirst().get("request_id")))
            throw new IllegalStateException("颜色条件已更新，请按最新对话重试");
        String translated=automaticPrompt(prepared.prompt(),codes);
        if(!translated.isBlank()) {
            jdbc.update("DELETE FROM fashion_color_clarifications WHERE scoped_user_id=? AND journey_id=?",user,journey);
            var resolved=prepare(user,journey,request,translated,codes,prepared.prompt());
            return new Prepared(resolved.prompt(),resolved.question(),interpretationNotice(prepared.prompt(),codes));
        }
        String question=interpreter.question(prepared.prompt(),prepared.question(),codes);
        jdbc.update("UPDATE fashion_color_clarifications SET question=? WHERE scoped_user_id=? AND journey_id=? AND request_id=?",question,user,journey,request);
        return new Prepared(prepared.prompt(),question);
    }
    public record Prepared(String prompt,String question,String notice){public Prepared(String prompt,String question){this(prompt,question,"");}}
    public static String automaticPrompt(String raw,List<String> codes){
        return automaticPrompt(raw,codes,ColorIntentResolver.unresolvedFamily(raw));
    }
    public static String automaticPrompt(String raw,List<String> codes,String family){
        var source=ColorIntentResolver.resolve(raw);
        if(codes.size()>3||codes.stream().anyMatch(c->!com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().containsKey(c))
                ||source.unresolved().size()!=1||source.longTerm()
                ||raw.matches("(?s).*(不要|不想|不需要|不喜欢|排除|少推荐|减少|取消|撤销|必须|只能|只要|一定要|不接受|一点点|点缀|本次对话|本次旅程|比如|假如|朋友说|别人说).*"))return "";
        var same=ColorLongTailInterpreter.sameFamilyCandidates(raw,codes);
        String representative=same.isEmpty()?family:same.getFirst();
        if(!com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(representative))return "";
        String translated=raw.replace(source.unresolved().getFirst(),com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(representative));
        var result=ColorIntentResolver.resolve(translated);
        if(result.needsClarification()||result.mentions().size()!=1)return "";
        var m=result.mentions().getFirst();
        return m.operation().equals("INCLUDE")&&m.requirement().equals("PREFERRED")&&!m.reference()?translated:"";
    }
    public static String interpretationNotice(String raw,List<String> codes){
        String term=String.join("、",ColorIntentResolver.resolve(raw).unresolved());
        String family=ColorIntentResolver.unresolvedFamily(raw);
        if(family.isBlank()&&!codes.isEmpty())family=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(codes.getFirst());
        return "“"+term+"”暂无准确对应，先看"+com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(family)+"系替代款。\n";
    }
    @Transactional public Prepared prepare(String user,String journey,String request,String prompt) {
        var event=jdbc.queryForList("SELECT policy_json FROM fashion_color_policy_events WHERE scoped_user_id=? AND journey_id=? AND request_id=?",user,journey,request);
        if(!event.isEmpty()) {
            var current=policies.load(user,journey);
            try {
                var recorded=new com.fasterxml.jackson.databind.ObjectMapper().readValue(String.valueOf(event.getFirst().get("policy_json")),com.example.ykdsummer.fashion.domain.ColorConstraint[].class);
                var interpretation=Arrays.stream(recorded).filter(com.example.ykdsummer.fashion.domain.ColorConstraint::interpreted).findFirst();
                if(interpretation.isPresent()){
                    var c=interpretation.get();
                    if(!current.constraints().contains(c))throw new IllegalStateException("颜色条件已更新，请按最新对话重试");
                    String translated=automaticPrompt(prompt,c.interpretedAlternatives(),c.interpretationFamily());
                    if(!translated.isBlank())return new Prepared(translated,"",interpretationNotice(prompt,c.interpretedAlternatives()));
                }
            } catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("颜色请求记录不可读",invalid);}
        }
        return prepare(user,journey,request,prompt,List.of(),"");
    }
    private Prepared prepare(String user,String journey,String request,String prompt,List<String> interpretations,String original) {
        var waiting=jdbc.queryForList("SELECT request_id,original_prompt,question FROM fashion_color_clarifications WHERE scoped_user_id=? AND journey_id=? FOR UPDATE",user,journey);
        String effective=prompt;
        if(!waiting.isEmpty()) {
            var old=waiting.getFirst();
            if(request.equals(old.get("request_id")))return new Prepared(prompt,String.valueOf(old.get("question")));
            var answer=ColorIntentResolver.resolve(prompt);
            if(prompt.length()<=30&&!prompt.matches("(?s).*(衬衫|上衣|裤|裙|外套|推荐|搜索|帮我找).*" )&&!answer.needsClarification()&&answer.mentions().size()==1) {
                effective=String.valueOf(old.get("original_prompt"));
                for(var phrase:ColorIntentResolver.resolve(effective).unresolved())effective=effective.replace(phrase,answer.mentions().getFirst().phrase());
            } else if(prompt.length()<=15&&(prompt.contains("点缀")||prompt.contains("浅一点"))) {
                return new Prepared(prompt,"原来的衣物要求已保留。点缀面积和未定义浅色暂不能可靠筛选，请补充已知的具体色名或参考图。");
            }
            jdbc.update("DELETE FROM fashion_color_clarifications WHERE scoped_user_id=? AND journey_id=?",user,journey);
        }
        var result=ColorIntentResolver.resolve(effective);
        if(result.needsClarification()) {
            palette.propose(result.unresolved());
            jdbc.update("INSERT INTO fashion_color_clarifications(scoped_user_id,journey_id,request_id,original_prompt,question) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE request_id=VALUES(request_id),original_prompt=VALUES(original_prompt),question=VALUES(question),updated_at=CURRENT_TIMESTAMP",user,journey,request,effective,result.question());
        }
        if(!result.needsClarification()&&!result.longTerm()&&!result.mentions().isEmpty()) {
            String previousCategory="ALL";
            var previous=jdbc.query("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",(rs,n)->rs.getString(1),journey,user);
            if(!previous.isEmpty())try{previousCategory=new com.fasterxml.jackson.databind.ObjectMapper().readTree(previous.getFirst()).path("query").path("category").asText("ALL");}catch(Exception e){throw new IllegalStateException("当前品类资料不可读",e);}
            final String fallbackCategory=previousCategory.isBlank()?"ALL":previousCategory;
            String anchored=original.isBlank()?"":ColorIntentResolver.unresolvedFamily(original);
            String family=anchored.isBlank()&&!interpretations.isEmpty()?com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(interpretations.getFirst()):anchored;
            var constraints=result.mentions().stream().filter(m->!m.reference()).map(m->new com.example.ykdsummer.fashion.domain.ColorConstraint(m.category().equals("ALL")&&!prompt.contains("衣服")?fallbackCategory:m.category(),m.code(),
                com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.valueOf(m.operation()),com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.valueOf(m.strength()),
                m.code().equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(m.code()))?com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.FAMILY:com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.SHADE,
                com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.valueOf(m.coverage()),com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.valueOf(m.lifetime()),original.isBlank()?m.phrase():"近色解释："+original.substring(0,Math.min(210,original.length())),
                com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.valueOf(m.requirement()),m.relatedPenalty(),interpretations,family)).toList();
            var policy=policies.apply(user,journey,request,constraints,false);

        }
        return new Prepared(effective,result.question());
    }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=3600000,initialDelay=3600000)
    public void cleanup(){jdbc.update("DELETE FROM fashion_color_clarifications WHERE updated_at < CURRENT_TIMESTAMP - INTERVAL 2 DAY");jdbc.update("DELETE FROM fashion_color_term_proposals WHERE status='PENDING' AND created_at < CURRENT_TIMESTAMP - INTERVAL 90 DAY");}
}
