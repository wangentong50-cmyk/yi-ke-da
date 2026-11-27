package com.example.ykdsummer.ai.memory;

/** Exact preference write approved by semantic verification for one interactive turn. */
public final class PreferenceWriteAuthorization implements AutoCloseable {
    private static final ThreadLocal<Grant> CURRENT=new ThreadLocal<>();
    private final Grant previous;
    private PreferenceWriteAuthorization(Grant value){previous=CURRENT.get();CURRENT.set(value);}
    public static PreferenceWriteAuthorization open(String user,String input,String dimension,String value,String polarity){
        return open(user,input,dimension,value,polarity,"");
    }
    public static PreferenceWriteAuthorization open(String user,String input,String dimension,String value,String polarity,String category){
        return new PreferenceWriteAuthorization(new Grant(user,input,dimension,value,polarity,category));
    }
    public static boolean allows(String user,String input,String dimension,String value,String polarity){
        return allows(user,input,dimension,value,polarity,"");
    }
    public static boolean allows(String user,String input,String dimension,String value,String polarity,String category){
        return new Grant(user,input,dimension,value,polarity,category).equals(CURRENT.get());
    }
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
    private record Grant(String user,String input,String dimension,String value,String polarity,String category) { }
}
