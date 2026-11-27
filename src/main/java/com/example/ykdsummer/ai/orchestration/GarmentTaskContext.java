package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.fashion.application.GarmentTaskContract;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.domain.FashionPreservedGarment;

/** Request transport only; the task store is the durable authority. */
public final class GarmentTaskContext implements AutoCloseable {
    private static final ThreadLocal<GarmentTaskContract> TASK=new ThreadLocal<>();
    private static final ThreadLocal<GarmentTaskContract> AVAILABLE=new ThreadLocal<>();
    private enum Outcome { ZERO, ZERO_WITH_SEEN, DELIVERED }
    private static final ThreadLocal<Outcome> ZERO_TARGET=new ThreadLocal<>();
    public record Lease(String worker,int epoch) { }
    private static final ThreadLocal<Lease> LEASE=new ThreadLocal<>();
    private final GarmentTaskContract previous;
    private final GarmentTaskContract previousAvailable;
    private final Lease previousLease;
    private final Outcome previousZero;
    private GarmentTaskContext(){previous=TASK.get();previousAvailable=AVAILABLE.get();previousLease=LEASE.get();previousZero=ZERO_TARGET.get();TASK.remove();AVAILABLE.remove();ZERO_TARGET.remove();}
    public static GarmentTaskContext open(){return new GarmentTaskContext();}
    public static GarmentTaskContext open(String worker,int epoch){var scope=open();LEASE.set(new Lease(worker,epoch));return scope;}
    public static Lease lease(){return LEASE.get();}
    public static GarmentTaskContract current(){
        var t=TASK.get();var o=RecommendationPreferenceContext.current();
        return t!=null&&o!=null&&t.user().equals(o.userId())&&t.journey().equals(o.journeyId())?t:null;
    }
    public static void bind(GarmentTaskContract task){
        var o=RecommendationPreferenceContext.current();
        if(o==null||!task.user().equals(o.userId())||!task.journey().equals(o.journeyId()))throw new IllegalArgumentException("FOREIGN_TASK: 任务不属于当前账号和旅程");
        TASK.set(task);
    }
    public static void verify(com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Option option){var t=current();if(t!=null)t.verify(option);}
    public static boolean preserved(com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Garment garment){var t=current();return t!=null&&t.preserved().stream().anyMatch(g->GarmentTaskContract.identity(g).equals(GarmentTaskContract.identity(garment)));}
    public static void offer(GarmentTaskContract task){var o=RecommendationPreferenceContext.current();if(o!=null&&task.user().equals(o.userId())&&task.journey().equals(o.journeyId()))AVAILABLE.set(task);}
    public static void clear(){TASK.remove();AVAILABLE.remove();ZERO_TARGET.remove();}
    public static void noQualifiedTarget(){noQualifiedTarget(false);}
    public static void noQualifiedTarget(boolean includedSeen){ZERO_TARGET.set(includedSeen?Outcome.ZERO_WITH_SEEN:Outcome.ZERO);}
    public static void delivered(){ZERO_TARGET.set(Outcome.DELIVERED);}
    public static boolean zeroTarget(){return ZERO_TARGET.get()==Outcome.ZERO||ZERO_TARGET.get()==Outcome.ZERO_WITH_SEEN;}
    public static boolean zeroAfterIncludingSeen(){return ZERO_TARGET.get()==Outcome.ZERO_WITH_SEEN;}
    public static GarmentTaskContract available(){var t=AVAILABLE.get();var o=RecommendationPreferenceContext.current();return t!=null&&o!=null&&t.user().equals(o.userId())&&t.journey().equals(o.journeyId())?t:null;}
    public static String facts(){
        var t=current();if(t==null)t=available();if(t==null)return "";
        var garments=t.preserved().stream().map(g->java.util.Map.of("role",g.role(),"candidateId",g.candidateCode(),"name",g.displayName(),"category",g.categoryCode(),"color",g.colorPrimary(),"assetId",g.assetId(),"version",g.assetVersion())).toList();
        var brief=java.util.Map.of("taskId",t.taskId(),"revision",t.revision(),"originalGarments",garments,"conditions",t.conditions(),"query",t.query(),"shownCount",t.shownCandidates().size());
        return "\n[可续接的衣物任务]"+brief+"。仅本轮继续该任务时沿用准确preserved句柄及conditions；用户改找全新衣物时不要自动保留。保留原件的新目录检索可用search_quoted_companions；已看候选由后端排除，无需模型重抄。[/可续接的衣物任务]";
    }
    /** Only callers with an already owner/version-checked handle may use this binding. */
    public static com.fasterxml.jackson.databind.JsonNode bindConfirmed(com.fasterxml.jackson.databind.JsonNode proposal,String role,String origin,String id){
        if(!FashionPreservedGarment.ORIGINS.contains(origin))throw new IllegalArgumentException("Unknown confirmed garment origin");
        var kept=proposal.path("constraints").path("preserved");
        if(kept.size()>1||kept.size()==1&&(!kept.path(0).path("id").asText().equals(id)||!kept.path(0).path("role").asText().equals(role)))
            throw new PipelineDiagnostics.PlanFieldException("constraints.preserved","CONFIRMED_GARMENT_HANDLE_MISMATCH","必须保留后台已确认的原衣物，不能更换句柄或部位");
        var copy=(com.fasterxml.jackson.databind.node.ObjectNode)proposal.deepCopy();var item=copy.withObject("constraints").putArray("preserved").addObject();
        item.put("role",role);item.put("origin",origin);item.put("id",id);item.put("evidence",kept.size()==1?kept.path(0).path("evidence").asText(""):"");return copy;
    }
    @Override public void close(){if(previous==null)TASK.remove();else TASK.set(previous);if(previousAvailable==null)AVAILABLE.remove();else AVAILABLE.set(previousAvailable);if(previousLease==null)LEASE.remove();else LEASE.set(previousLease);if(previousZero==null)ZERO_TARGET.remove();else ZERO_TARGET.set(previousZero);}
}
