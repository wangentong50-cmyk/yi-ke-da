package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;

/** Nested, explicitly propagated execution scope. Persistence is provided separately. */
public final class EffectiveColorContext implements AutoCloseable {
    private static final ThreadLocal<EffectiveColorPolicy> CURRENT=new ThreadLocal<>();
    private static final ThreadLocal<Runnable> CHECK=new ThreadLocal<>();
    private final Runnable previousCheck;
    private final String paletteVersion=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.version();
    private final EffectiveColorPolicy previous;
    private final long taskGeneration=FashionTaskExecution.generation();
    private EffectiveColorContext(EffectiveColorPolicy policy,Runnable check){previous=CURRENT.get();previousCheck=CHECK.get();CURRENT.set(policy);CHECK.set(()->{if(!paletteVersion.equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.version()))throw new IllegalStateException("颜色词库已更新，请重试");check.run();});}
    public static EffectiveColorContext open(EffectiveColorPolicy policy){return new EffectiveColorContext(policy,()->{});}
    public static EffectiveColorContext open(EffectiveColorPolicy policy,Runnable check){return new EffectiveColorContext(policy,check);}
    public static EffectiveColorContext narrow(EffectiveColorPolicy policy){var check=CHECK.get();return new EffectiveColorContext(policy,check==null?()->{}:check);}
    public static void verifyCurrent(){var check=CHECK.get();if(check!=null)check.run();}
    public void replace(EffectiveColorPolicy policy){CURRENT.set(policy);CHECK.set(()->{if(!paletteVersion.equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.version()))throw new IllegalStateException("颜色词库已更新，请重试");});}
    /** Planning phase only: retain the enclosing palette/ownership lifetime while adopting a validated plan. */
    public static void replacePlanned(EffectiveColorPolicy policy){verifyCurrent();CURRENT.set(java.util.Objects.requireNonNull(policy));}
    /** A backend-authorized historical task has committed a new policy revision. */
    public static void adoptVerified(EffectiveColorPolicy policy,Runnable check){
        CURRENT.set(java.util.Objects.requireNonNull(policy));String version=FashionColorTaxonomy.version();
        CHECK.set(()->{if(!version.equals(FashionColorTaxonomy.version()))throw new IllegalStateException("颜色词库已更新，请重试");check.run();});
    }
    public static EffectiveColorPolicy current(){var p=CURRENT.get();return p==null?EffectiveColorPolicy.empty():p;}
    public static EffectiveColorPolicy effective(){return current().merge(EffectiveColorPolicy.fromQuery(VisualRecommendationContext.facts().query()));}
    public static boolean accepts(WardrobeItem g){return effective().accepts(g);}
    public static boolean accepts(FashionReferenceGarment g){return effective().accepts(g);}
    @Override public void close(){
        if(previous!=null&&FashionTaskExecution.changed(taskGeneration)){
            CURRENT.set(FashionTaskExecution.snapshot().policy());CHECK.set(FashionTaskExecution.verifier());return;
        }
        if(previousCheck==null)CHECK.remove();else CHECK.set(previousCheck);if(previous==null)CURRENT.remove();else CURRENT.set(previous);
    }
}
