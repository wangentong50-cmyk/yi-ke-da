package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.function.Consumer;

/** Per-request observer; supplier responses remain out of application logs and public task summaries. */
final class ImageReceiptObserver implements AutoCloseable {
    private static final ThreadLocal<Consumer<Receipt>> CURRENT=new ThreadLocal<>();
    private final Consumer<Receipt> previous;
    private ImageReceiptObserver(Consumer<Receipt> consumer){previous=CURRENT.get();CURRENT.set(consumer);}
    static ImageReceiptObserver open(Consumer<Receipt> consumer){return new ImageReceiptObserver(consumer);}
    static void observe(int status,String header,String body){
        var consumer=CURRENT.get();if(consumer==null)return;
        JsonNode root;try{root=new ObjectMapper().readTree(body);}catch(Exception invalid){root=null;}
        String task=root==null?"":TtMediaImageClient.taskId(root);String receipt=TtMediaImageClient.validId(header);
        if(receipt.isBlank()&&root!=null)receipt=TtMediaImageClient.validId(root.path("request_id").asText(root.path("id").asText("")));
        consumer.accept(new Receipt(status,task,receipt,status>=200&&status<300?"":root==null?"INVALID_RESPONSE":TtMediaImageClient.code(root)));
    }
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
    record Receipt(int status,String task,String receipt,String code) { }
}
