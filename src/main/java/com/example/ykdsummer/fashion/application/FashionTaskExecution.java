package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionTaskSnapshot;

/** Request transport adapter. Committed state is durable; temporary scopes cannot roll it back. */
public final class FashionTaskExecution implements AutoCloseable {
    private static final ThreadLocal<Frame> CURRENT=new ThreadLocal<>();
    private static final class Frame {
        final String user,journey,request;long generation;
        FashionTaskSnapshot snapshot;VisualRecommendationContext.State visual;Runnable verify;
        Frame(String u,String j,String r){user=u;journey=j;request=r;}
    }
    private final Frame frame;private final boolean owner;
    private FashionTaskExecution(String u,String j,String r){
        var old=CURRENT.get();if(old!=null&&(!old.user.equals(u)||!old.journey.equals(j)||!old.request.equals(r)))throw new IllegalArgumentException("Foreign task execution");
        owner=old==null;frame=owner?new Frame(u,j,r):old;if(owner)CURRENT.set(frame);
    }
    public static FashionTaskExecution open(String user,String journey,String request){return new FashionTaskExecution(user,journey,request);}
    public static long generation(){var f=CURRENT.get();return f==null?0:f.generation;}
    public static FashionTaskSnapshot snapshot(){var f=CURRENT.get();return f==null?null:f.snapshot;}
    public static boolean active(){return CURRENT.get()!=null;}
    public static void bind(FashionTaskSnapshot snapshot,VisualRecommendationContext.State visual,Runnable verify){
        var f=CURRENT.get();if(f==null)return;
        if(!f.user.equals(snapshot.user())||!f.journey.equals(snapshot.journey())||!f.request.equals(snapshot.request()))throw new IllegalArgumentException("Foreign task snapshot");
        f.snapshot=snapshot;f.visual=visual;f.verify=verify;f.generation++;
    }
    static VisualRecommendationContext.State committedVisual(long generation,VisualRecommendationContext.State previous){
        var f=CURRENT.get();return f!=null&&f.snapshot!=null&&f.generation!=generation?f.visual:previous;
    }
    static boolean changed(long generation){var f=CURRENT.get();return f!=null&&f.snapshot!=null&&f.generation!=generation;}
    static Runnable verifier(){var f=CURRENT.get();return f==null||f.verify==null?()->{}:f.verify;}
    @Override public void close(){if(owner)CURRENT.remove();}
}
