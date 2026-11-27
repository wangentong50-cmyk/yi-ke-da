package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.core.ClientOptions;
import com.openai.core.RequestOptions;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpResponse;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/** Keeps outer task/status evidence which the SDK normally discards when unwrapping an error object. */
final class ImageSubmissionFailure extends RuntimeException {
    private final int status;
    private final JsonNode body;
    private ImageSubmissionFailure(int status,JsonNode body) {
        super("Image provider returned HTTP "+status);
        this.status=status;this.body=body;
    }
    int status(){return status;}
    JsonNode responseBody(){return body;}

    static void preserveOutcome(ClientOptions.Builder options) {
        HttpClient borrowed=options.build().httpClient();
        options.httpClient(new HttpClient() {
            @Override public HttpResponse execute(HttpRequest request,RequestOptions requestOptions) {
                return inspect(borrowed.execute(request,requestOptions));
            }
            @Override public CompletableFuture<HttpResponse> executeAsync(HttpRequest request,RequestOptions requestOptions) {
                return borrowed.executeAsync(request,requestOptions).thenApply(this::inspect);
            }
            private HttpResponse inspect(HttpResponse response) {
                int status=response.statusCode();
                if(status>=200&&status<300)return response;
                JsonNode body=null;
                try(response) {
                    byte[] bytes=response.body().readNBytes(1_048_577);
                    if(bytes.length<=1_048_576) {
                        String text=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
                        try {body=new ObjectMapper().readTree(text);}
                        catch(IOException malformed){body=new ObjectMapper().getNodeFactory().textNode(text);}
                        if(body==null)body=new ObjectMapper().createObjectNode();
                    }
                }catch(IOException unreadable){/* No reliable body evidence: do not authorize another submission. */}
                throw new ImageSubmissionFailure(status,body);
            }
            // This per-call wrapper borrows the application client's transport and must never close it.
            @Override public void close(){ }
        });
    }
}
