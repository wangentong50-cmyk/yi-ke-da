package com.example.ykdsummer.fashion.application;

import java.util.*;
import java.util.function.Consumer;

/** Operation-owned progress. Preview images are read-only and never grant a selection. */
public final class FashionPipelineProgress implements AutoCloseable {
    public record Preview(String name,String mediaType,String dataUrl){}
    public record Update(String stage,List<Preview> previews,long elapsedMs,String timedStage){public Update{previews=List.copyOf(previews);}}
    private static final ThreadLocal<Frame> CURRENT=new ThreadLocal<>();
    private record Frame(Consumer<Update> sink,List<Preview> previews){}
    private final Frame previous;
    private FashionPipelineProgress(Frame frame){previous=CURRENT.get();if(frame==null)CURRENT.remove();else CURRENT.set(frame);}
    public static FashionPipelineProgress open(Consumer<Update> sink){return new FashionPipelineProgress(new Frame(sink,List.of()));}
    public static void stage(String stage){var f=CURRENT.get();if(f!=null)publish(f,new Update(stage,f.previews(),0,""));}
    public static void preview(List<Preview> images){var f=CURRENT.get();if(f!=null){f=new Frame(f.sink(),List.copyOf(images));CURRENT.set(f);publish(f,new Update("CANDIDATES_READY",f.previews(),0,""));}}
    private static void publish(Frame f,Update update){try{f.sink().accept(update);}catch(RuntimeException failure){org.slf4j.LoggerFactory.getLogger(FashionPipelineProgress.class).warn("Progress publication unavailable, cause={}",failure.getClass().getSimpleName());}}
    public interface Span extends AutoCloseable{@Override void close();}
    public static Span time(String name){long started=System.nanoTime();stage(name);return ()->{long ms=(System.nanoTime()-started)/1_000_000;org.slf4j.LoggerFactory.getLogger(FashionPipelineProgress.class).info("Fashion stage completed, stage={}, durationMs={}",name,ms);var f=CURRENT.get();if(f!=null)publish(f,new Update(name,f.previews(),ms,name));};}
    public static Runnable wrap(Runnable task){var frame=CURRENT.get();return ()->{try(var scope=new FashionPipelineProgress(frame)){task.run();}};}
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
}
