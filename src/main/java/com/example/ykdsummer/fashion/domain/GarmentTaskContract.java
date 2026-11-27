package com.example.ykdsummer.fashion.domain;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import java.util.*;

/** Durable, server-bound obligations. A copied/cropped image keeps its canonical source identity. */
public record GarmentTaskContract(String taskId,int revision,String user,String journey,String sourceRequest,
        List<FashionSelectedOutfitStore.Garment> preserved,LlmToolRoutePlanner.Constraints conditions,Map<String,Object> query,Set<String> shownCandidates) {
    public GarmentTaskContract(String taskId,int revision,String user,String journey,String sourceRequest,List<FashionSelectedOutfitStore.Garment> preserved,LlmToolRoutePlanner.Constraints conditions){this(taskId,revision,user,journey,sourceRequest,preserved,conditions,Map.of());}
    public GarmentTaskContract(String taskId,int revision,String user,String journey,String sourceRequest,List<FashionSelectedOutfitStore.Garment> preserved,LlmToolRoutePlanner.Constraints conditions,Map<String,Object> query){this(taskId,revision,user,journey,sourceRequest,preserved,conditions,query,Set.of());}
    public GarmentTaskContract {
        shownCandidates=shownCandidates==null?Set.of():Set.copyOf(shownCandidates);
        query=query==null?Map.of():Map.copyOf(query);
        preserved=List.copyOf(preserved);Objects.requireNonNull(conditions);
        if(taskId==null||taskId.isBlank()||revision<1||user==null||user.isBlank()||journey==null||journey.isBlank()
                ||preserved.isEmpty()||preserved.size()>3||preserved.stream().map(FashionSelectedOutfitStore.Garment::role).distinct().count()!=preserved.size())
            throw new IllegalArgumentException("Invalid garment task");
        var fixed=preserved.stream().map(FashionSelectedOutfitStore.Garment::role).toList();
        if(conditions.garments().stream().anyMatch(g->fixed.contains(g.role())))
            throw new IllegalArgumentException("PRESERVED_ROLE_RETRIEVED: 保留的原衣物不能再次作为待检索目标");
    }
    public GarmentTaskContract withShown(Collection<String> codes){var all=new LinkedHashSet<>(shownCandidates);all.addAll(codes);return new GarmentTaskContract(taskId,revision,user,journey,sourceRequest,preserved,conditions,query,all);}
    public void verify(FashionSelectedOutfitStore.Option option) {
        for(var original:preserved){
            var matching=option.garments().stream().filter(g->g.role().equals(original.role())).toList();
            if(matching.size()!=1||!identity(original).equals(identity(matching.getFirst())))
                throw new IllegalArgumentException("PRESERVED_GARMENT_CHANGED: 必须保留原"+original.displayName()+"，不能换成其他同色或同类衣物");
        }
        for(var target:conditions.garments()){
            var matching=option.garments().stream().filter(g->g.role().equals(target.role())).toList();
            if(matching.size()!=1||!FashionAttributeCatalog.sameCategoryFamily(target.category(),matching.getFirst().categoryCode()))
                throw new IllegalArgumentException("TARGET_GARMENT_MISMATCH: 缺少本次要求的新衣物部位");
        }
    }
    public static List<Object> identity(FashionSelectedOutfitStore.Garment g) {
        var o=g.origin();
        return List.of(g.scope(),g.role(),g.scope().equals("TEMPORARY_UPLOAD")?"":g.candidateCode(),g.wardrobeItemId(),
                o==null?g.assetOwner():o.sourceOwner(),o==null?g.assetId():o.sourceAssetId(),o==null?g.assetVersion():o.sourceVersion());
    }
}
