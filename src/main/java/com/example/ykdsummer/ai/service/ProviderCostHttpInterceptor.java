package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.*;

/** Installed on Spring AI's HTTP transport; recursive tool turns and retries each reserve once. */
public final class ProviderCostHttpInterceptor implements ClientHttpRequestInterceptor {
    private final ProviderCostAccounting accounting;
    private final ObjectMapper json;
    public ProviderCostHttpInterceptor(ProviderCostAccounting accounting,ObjectMapper json){this.accounting=accounting;this.json=json;}
    @Override public ClientHttpResponse intercept(HttpRequest request,byte[] body,ClientHttpRequestExecution execution)throws IOException {
        var capability=capability(request.getURI().getPath());
        if(!request.getMethod().name().equals("POST")||capability==null)return execution.execute(request,body);
        var payload=json.readTree(body);
        if(payload==null||!payload.path("model").isTextual())throw new IllegalStateException("Paid request model required");
        if(payload.path("stream").asBoolean(false))throw new IllegalStateException("Paid streaming requires separate receipt integration");
        if(capability==ProviderCostAccounting.Capability.CHAT && payload.findValues("type").stream().anyMatch(n->"image_url".equals(n.asText())))capability=ProviderCostAccounting.Capability.VISION;
        try(var attempt=accounting.begin(capability,payload.path("model").asText(),request.getURI(),ProviderCostAccounting.fingerprint(body))){
            attempt.submitted();
            ClientHttpResponse response=execution.execute(request,body);
            byte[] bytes;
            try {bytes=response.getBody().readNBytes(32*1024*1024+1);
                if(bytes.length>32*1024*1024)throw new IOException("Provider receipt exceeds bounded buffer");
                attempt.jsonReceipt(response.getStatusCode().value(),new String(bytes,StandardCharsets.UTF_8));
            }catch(Exception failure){response.close();throw failure;}
            return new ClientHttpResponse(){
                public HttpStatusCode getStatusCode()throws IOException{return response.getStatusCode();}
                public String getStatusText()throws IOException{return response.getStatusText();}
                public HttpHeaders getHeaders(){return response.getHeaders();}
                private final InputStream input=new ByteArrayInputStream(bytes);
                public InputStream getBody(){return input;}
                public void close(){response.close();}
            };
        }
    }
    private static ProviderCostAccounting.Capability capability(String path){
        if(path.endsWith("/chat/completions"))return ProviderCostAccounting.Capability.CHAT;
        if(path.endsWith("/embeddings"))return ProviderCostAccounting.Capability.EMBEDDING;
        return null;
    }
}
