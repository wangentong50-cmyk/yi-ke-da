package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;
import java.util.*;
import java.math.BigDecimal;

/** Every color is semantically verified before the existing transactional batch writer is called. */
@Deprecated(forRemoval=true)
public class ColorLongTermPreferenceService {
    private final LlmToolRoutePlanner verifier;private final ObjectProvider<FashionCoreService> core;
    public ColorLongTermPreferenceService(LlmToolRoutePlanner verifier,ObjectProvider<FashionCoreService> core){this.verifier=verifier;this.core=core;}
    public Optional<String> handle(String user,String raw){
        var result=ColorIntentResolver.resolve(raw);
        if(!result.longTerm()||result.mentions().isEmpty()||result.needsClarification()||result.mentions().stream().anyMatch(m->!m.lifetime().equals("LONG_TERM")))return Optional.empty();
        var store=core.getIfAvailable();if(store==null)return Optional.of("偏好存储暂不可用，这次还没有保存，请稍后重试。");
        var updates=new ArrayList<FashionPreferenceUpdate>();
        for(var m:result.mentions()) {
            if(m.operation().equals("REMOVE"))return Optional.empty(); // existing deletion workflow retains its authorization checks
            String polarity=m.operation().equals("EXCLUDE")?"NEGATIVE":"POSITIVE";
            String strength=polarity.equals("POSITIVE")?"PREFER":m.strength().equals("SOFT")?"SOFT":"EXCLUDE";
            String category=m.category().equals("ALL")?"":m.category();
            if(!verifier.verifiesLongTermPreference(raw,"COLOR",m.code(),polarity,category,strength))return Optional.of("我还没能完整确认这些长期颜色偏好，尚未保存。请确认适用的衣物类别，以及是禁止还是少推荐。");
            if(Set.of("TOP","BOTTOM","OUTERWEAR").contains(category))return Optional.empty();
            updates.add(new FashionPreferenceUpdate("COLOR",m.code(),polarity,BigDecimal.ONE,BigDecimal.ONE,
                strength.equals("SOFT")?"USER_DECLARED_SOFT":"USER_DECLARED",raw.substring(0,Math.min(raw.length(),240)),category.isBlank()?"EXPLICIT_GLOBAL":"CATEGORY",category));
        }
        store.updatePreferences(user,updates);
        return Optional.of("已保存这些长期颜色偏好："+result.mentions().stream().map(m->FashionColorTaxonomy.label(m.code())+(m.operation().equals("EXCLUDE")?(m.strength().equals("SOFT")?"少推荐":"不推荐"):"优先推荐")).toList()+"。适用类别按本次要求记录。");
    }
}
