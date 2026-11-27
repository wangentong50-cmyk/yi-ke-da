package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ImageFallbackServiceTest {
    private final AiProperties ai=new AiProperties();
    private ImageOpenAiClientProperties kitty(){var p=new ImageOpenAiClientProperties();p.setBaseUrl("https://kittyapi.xyz/v1");return p;}
    private ImageFallbackProperties settings(){var p=new ImageFallbackProperties();p.setEnabled(true);p.setApiKey("fixture-only");return p;}
    @Test void definiteEditRejectionSwitchesOnceAndPreservesAllReferencesAndFrame(){
        var primary=mock(AsyncImageEditGateway.class);var backup=mock(AsyncImageEditGateway.class);
        var refs=List.of("data:person","data:top","data:bottom");when(primary.editPreservingFrame(eq("fit"),eq(refs),any())).thenReturn(AsyncImageEditGateway.EditResult.rejected("balance"));when(backup.editPreservingFrame(eq("fit"),eq(refs),any())).thenReturn(AsyncImageEditGateway.EditResult.success(new byte[]{9},null));
        var service=new AiImageGenerationService(mock(OpenAIClient.class),ai,primary);service.setFallback(new ImageFallbackService(settings(),ai,new ObjectMapper(),null,backup,null),kitty());
        assertThat(service.revise("u","fit",refs,Duration.ofSeconds(20),true).imageBytes()).containsExactly((byte)9);
        verify(primary,times(1)).editPreservingFrame(eq("fit"),eq(refs),eq(Duration.ofSeconds(20)));verify(backup,times(1)).editPreservingFrame(eq("fit"),eq(refs),argThat(d->d.isPositive()&&d.compareTo(Duration.ofSeconds(20))<0));
    }
    @Test void unknownTimeoutSourceFailureSuccessAndNonKittyNeverSwitch(){
        var primary=mock(AsyncImageEditGateway.class);var backup=mock(AsyncImageEditGateway.class);var fallback=new ImageFallbackService(settings(),ai,new ObjectMapper(),null,backup,null);
        var service=new AiImageGenerationService(mock(OpenAIClient.class),ai,primary);service.setFallback(fallback,kitty());
        var refs=List.of("one");when(primary.edit("p",refs,null)).thenReturn(AsyncImageEditGateway.EditResult.error("timeout"),AsyncImageEditGateway.EditResult.error("source unavailable"),AsyncImageEditGateway.EditResult.success(new byte[]{7},null));
        assertThat(service.revise("u","p",refs).hasImage()).isFalse();assertThat(service.revise("u","p",refs).hasImage()).isFalse();assertThat(service.revise("u","p",refs).hasImage()).isTrue();
        var other=kitty();other.setBaseUrl("https://another.test/v1");service.setFallback(fallback,other);when(primary.edit("p",refs,null)).thenReturn(AsyncImageEditGateway.EditResult.rejected("balance"));assertThat(service.revise("u","p",refs).hasImage()).isFalse();verifyNoInteractions(backup);
    }
    @Test void exhaustedDeadlineDoesNotSubmitAndBackupFailureDoesNotCycle(){
        var primary=mock(AsyncImageEditGateway.class);var backup=mock(AsyncImageEditGateway.class);var fallback=new ImageFallbackService(settings(),ai,new ObjectMapper(),null,backup,null);
        assertThat(fallback.edit("p",List.of("one"),Duration.ZERO,false).hasImage()).isFalse();verifyNoInteractions(backup);
        when(primary.edit(eq("p"),anyList(),any())).thenReturn(AsyncImageEditGateway.EditResult.rejected("balance"));when(backup.edit(eq("p"),anyList(),any())).thenReturn(AsyncImageEditGateway.EditResult.rejected("backup unavailable"));
        var service=new AiImageGenerationService(mock(OpenAIClient.class),ai,primary);service.setFallback(fallback,kitty());assertThat(service.revise("u","p",List.of("one"),Duration.ofSeconds(10)).hasImage()).isFalse();verify(primary,times(1)).edit(eq("p"),anyList(),any());verify(backup,times(1)).edit(eq("p"),anyList(),any());
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={402,503}) void synchronousGenerationRejectionSwitchesModelOnceAndNeverSendsThePrimaryCredentialToBackup(int status)throws Exception{
        var calls=new AtomicInteger();var body=new AtomicReference<String>();var auth=new AtomicReference<String>();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/primary/images/generations",x->{byte[] error=("{\"error\":{\"message\":\""+(status==503?"No available compatible accounts":"balance")+"\"}}").getBytes();x.sendResponseHeaders(status,error.length);x.getResponseBody().write(error);x.close();});
        var image=new java.awt.image.BufferedImage(64,64,java.awt.image.BufferedImage.TYPE_INT_RGB);var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",out);var data=Base64.getEncoder().encodeToString(out.toByteArray());
        server.createContext("/backup/images/generations",x->{calls.incrementAndGet();auth.set(x.getRequestHeaders().getFirst("Authorization"));body.set(new String(x.getRequestBody().readAllBytes()));byte[] bytes=("{\"created\":1,\"data\":[{\"b64_json\":\""+data+"\"}]}").getBytes();x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});server.start();
        var primary=OpenAIOkHttpClient.builder().baseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/primary").apiKey("primary-only").maxRetries(0).build();var backup=OpenAIOkHttpClient.builder().baseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/backup").apiKey("backup-only").maxRetries(0).build();try{
            var service=new AiImageGenerationService(primary,ai);service.setFallback(new ImageFallbackService(settings(),ai,new ObjectMapper(),backup,null,SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient())),kitty());assertThat(service.generate("u","public fixture").hasImage()).isTrue();assertThat(calls).hasValue(1);assertThat(body.get()).contains("tt-image-2").doesNotContain("gpt-image-2");assertThat(auth.get()).isEqualTo("Bearer backup-only");
        }finally{primary.close();backup.close();server.stop(0);}
    }
    @Test void onlyDefiniteRejectionsQualify(){for(int status:new int[]{400,401,402,403,404,422,429})assertThat(ImageFallbackService.explicitRejection(status)).isTrue();for(int status:new int[]{200,408,500,502,503,504})assertThat(ImageFallbackService.explicitRejection(status)).isFalse();}
    @Test void unavailableAccount503QualifiesButGeneric503OrAnExistingTaskDoesNot(){String noAccount="{\"error\":{\"message\":\"No available compatible accounts\"}}";assertThat(ImageFallbackService.explicitRejection(503,noAccount)).isTrue();assertThat(ImageFallbackService.explicitRejection(503,"{\"error\":{\"code\":\"no_available_accounts\"}}")).isTrue();for(var body:List.of("unstructured error","{\"error\":{\"message\":\"upstream timeout\"}}",noAccount.replace("{\"error\"","{\"task_id\":\"accepted\",\"error\""),noAccount.replace("{\"error\"","{\"state\":\"running\",\"error\"")))assertThat(ImageFallbackService.explicitRejection(503,body)).isFalse();}
}
