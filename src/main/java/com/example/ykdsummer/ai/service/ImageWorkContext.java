package com.example.ykdsummer.ai.service;

/** Server-owned local image-task binding, propagated to background workers with the journey scope. */
public final class ImageWorkContext implements AutoCloseable {
    private static final ThreadLocal<Binding> CURRENT = new ThreadLocal<>();
    private final Binding previous;
    private ImageWorkContext(Binding binding) { previous=CURRENT.get(); if(binding==null)CURRENT.remove();else CURRENT.set(binding); }
    public static ImageWorkContext open(String user,String task){return new ImageWorkContext(new Binding(user,task));}
    public static ImageWorkContext restore(Binding binding){return new ImageWorkContext(binding);}
    public static Binding current(){return CURRENT.get();}
    public static Runnable wrap(String user,String task,Runnable work){return ()->{try(var binding=open(user,task)){work.run();}};}
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
    public record Binding(String user,String task) { }
}
