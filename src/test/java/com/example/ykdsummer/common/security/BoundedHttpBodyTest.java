package com.example.ykdsummer.common.security;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

class BoundedHttpBodyTest {
    @Test void fullBodyDeadlineIncludesAPeerThatStallsAfterHeaders()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/slow",x->{x.sendResponseHeaders(200,0);x.getResponseBody().write(1);x.getResponseBody().flush();try{Thread.sleep(2000);}catch(InterruptedException ignored){}finally{x.close();}});server.start();
        try{long start=System.nanoTime();var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/slow")).timeout(Duration.ofMillis(150)).GET().build();
            assertThatThrownBy(()->BoundedHttpBody.send(HttpClient.newHttpClient(),request,1024)).isInstanceOf(HttpTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(1));
        }finally{server.stop(0);}
    }
    @Test void chunkedResponsesCannotExceedLimit()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/large",x->{x.sendResponseHeaders(200,0);x.getResponseBody().write(new byte[2048]);x.close();});server.start();
        try{var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/large")).timeout(Duration.ofSeconds(2)).GET().build();assertThatThrownBy(()->BoundedHttpBody.send(HttpClient.newHttpClient(),request,1024)).isInstanceOf(java.io.IOException.class).hasMessageContaining("maximum size");}finally{server.stop(0);}
    }
}
