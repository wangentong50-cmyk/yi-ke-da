package com.example.ykdsummer.common.security;

import java.io.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Bounds both bytes and the complete response-body wait, including peers that stall after headers. */
public final class BoundedHttpBody {
    private BoundedHttpBody() { }
    public static HttpResponse<byte[]> send(HttpClient client,HttpRequest request,int maxBytes)throws IOException,InterruptedException {
        if(maxBytes<1)throw new IllegalArgumentException("Positive response limit required");
        Duration timeout=request.timeout().orElse(Duration.ofSeconds(60));
        CompletableFuture<HttpResponse<byte[]>> future=client.sendAsync(request,info->new Subscriber(maxBytes));
        try{return future.get(timeout.toNanos(),TimeUnit.NANOSECONDS);}
        catch(TimeoutException timedOut){future.cancel(true);throw new HttpTimeoutException("response body deadline exhausted");}
        catch(InterruptedException interrupted){future.cancel(true);throw interrupted;}
        catch(ExecutionException failed){if(failed.getCause() instanceof IOException io)throw io;throw new IOException("HTTP response body failed",failed.getCause());}
    }
    private static final class Subscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;
        Subscriber(int limit){this.limit=limit;}
        @Override public CompletionStage<byte[]> getBody(){return result;}
        @Override public void onSubscribe(Flow.Subscription subscription){if(this.subscription!=null){subscription.cancel();return;}this.subscription=subscription;subscription.request(1);}
        @Override public void onNext(List<ByteBuffer> buffers){
            if(result.isDone())return;
            for(ByteBuffer buffer:buffers){if((long)bytes.size()+buffer.remaining()>limit){subscription.cancel();result.completeExceptionally(new IOException("image exceeds maximum size"));return;}
                byte[] data=new byte[buffer.remaining()];buffer.get(data);bytes.writeBytes(data);}
            subscription.request(1);
        }
        @Override public void onError(Throwable error){result.completeExceptionally(error);}
        @Override public void onComplete(){result.complete(bytes.toByteArray());}
    }
}
