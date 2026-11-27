package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecoverableImageChannelServiceTest {
    @Test void uncertainTtWithoutReceiptAndRejectedKittyReturnHonestPendingWithoutWaitingWholeBudget()throws Exception {
        server.removeContext("/v1/media/generate");
        server.createContext("/v1/media/generate",x->{posts.incrementAndGet();x.getRequestBody().readAllBytes();TtMediaImageClientTest.reply(x,200,"{\"code\":200,\"data\":{}}");});
        doReturn(new ImageCandidateReviewService.Review(false,false,"FAIL\nWrong accessories")).when(review).review(eq(user),any(),any(),any());
        long started=System.nanoTime();var result=request(Duration.ofSeconds(5));
        assertThat(Duration.ofNanos(System.nanoTime()-started)).isLessThan(Duration.ofSeconds(2));
        assertThat(result.result().pendingOutcome()).isTrue();assertThat(result.result().errorMessage()).contains("未通过效果检查","结果待核实");
        assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);assertThat(polls).hasValue(0);
    }
    @Test void nativeSubmissionGetsTheSame120SecondAllowanceAsPrimaryFailoverByDefault() {
        assertThat(new ImageFallbackProperties().getSubmitTimeout()).isEqualTo(Duration.ofSeconds(120));
    }
    @TempDir Path directory;
    HttpServer server;ImageFallbackProperties settings;AiProperties options;ImageOpenAiClientProperties primary;
    ImageChannelJournal journal;LocalImageAssetStore assets;ImageCandidateReviewService review;
    TtMediaImageClient tt;RecoverableImageChannelService service;AsyncImageEditGateway kitty;
    AtomicInteger posts=new AtomicInteger(),polls=new AtomicInteger(),downloads=new AtomicInteger(),kittyCalls=new AtomicInteger();
    AtomicBoolean ttDone=new AtomicBoolean(true),ttFailed=new AtomicBoolean(false);byte[] image;
    LocalImageAssetStore.StoredImage person,garment;
    String user="fixture-user",task="fixture-task";
    @BeforeEach void setup()throws Exception{
        var raster=new java.awt.image.BufferedImage(64,96,java.awt.image.BufferedImage.TYPE_INT_RGB);var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(raster,"png",out);image=out.toByteArray();
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/media/generate",x->{posts.incrementAndGet();x.getRequestBody().readAllBytes();TtMediaImageClientTest.reply(x,200,"{\"code\":200,\"data\":{\"task_id\":3456}}");});
        server.createContext("/v1/media/status",x->{polls.incrementAndGet();String state=ttFailed.get()?"failed":ttDone.get()?"success":"running";TtMediaImageClientTest.reply(x,200,"{\"state\":\""+state+"\",\"is_final\":"+(!state.equals("running"))+",\"result_type\":\"image\",\"result_url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/result.png\"}");});
        server.createContext("/result.png",x->{downloads.incrementAndGet();x.getResponseHeaders().set("Content-Type","image/png");x.sendResponseHeaders(200,image.length);x.getResponseBody().write(image);x.close();});server.start();
        settings=new ImageFallbackProperties();settings.setEnabled(true);settings.setPreferred(true);settings.setNativeAsync(true);settings.setFailoverOnUncertain(true);settings.setApiKey("tt-fixture");settings.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1");settings.setTimeout(Duration.ofMillis(100));settings.setPollInterval(Duration.ofMillis(20));settings.setSecondaryTimeout(Duration.ofSeconds(2));
        options=new AiProperties();primary=new ImageOpenAiClientProperties();primary.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1");primary.setApiKey("kitty-fixture");
        journal=new ImageChannelJournal(new ObjectMapper(),(org.springframework.jdbc.core.JdbcTemplate)null);assets=new LocalImageAssetStore(directory);
        person=assets.saveIncoming(user,"fixture person",image,"image/png");garment=assets.saveIncoming(user,"fixture garment",image,"image/png");
        var inspection=mock(ImageInspectionService.class);when(inspection.inspectAuditReferences(anyList(),anyString(),any())).thenReturn("PASS");when(inspection.inspectAuditRegion(anyList(),anyDouble(),anyDouble(),anyString(),any())).thenReturn("PASS");
        review=spy(new ImageCandidateReviewService(assets,inspection));kitty=mock(AsyncImageEditGateway.class);
        when(kitty.editPreservingFrame(anyString(),anyList(),any())).thenAnswer(inv->{kittyCalls.incrementAndGet();return AsyncImageEditGateway.EditResult.success(image,null);});
        tt=new TtMediaImageClient(settings,new ObjectMapper(),HttpClient.newHttpClient(),SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));service=newService();
    }
    RecoverableImageChannelService newService(){return new RecoverableImageChannelService(settings,options,primary,tt,kitty,mock(OpenAIClient.class),journal,review,assets,SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));}
    @Test void soleNativeProviderDoesNotRequireALegacyProviderHost(){
        settings.setSecondaryEnabled(false);primary.setBaseUrl("");
        assertThat(service.enabled()).isTrue();
        assertThat(request(Duration.ofSeconds(2)).result().hasImage()).isTrue();
        assertThat(kittyCalls).hasValue(0);verifyNoInteractions(kitty);
    }
    @Test void soleNativeFailureNeverCallsOldPaidProvider(){
        settings.setSecondaryEnabled(false);ttFailed.set(true);
        var result=request(Duration.ofSeconds(2));
        assertThat(result.result().confirmedFailure()).isTrue();assertThat(posts).hasValue(1);verifyNoInteractions(kitty);
        assertThat(result.result().errorMessage()).doesNotContain("Kitty");
    }
    @Test void soleNativeReviewRejectionNeverCallsOldPaidProvider(){
        settings.setSecondaryEnabled(false);
        doReturn(new ImageCandidateReviewService.Review(false,false,"FAIL\nWrong garment")).when(review).review(eq(user),any(),any(),any());
        assertThat(request(Duration.ofSeconds(2)).result().confirmedFailure()).isTrue();
        assertThat(posts).hasValue(1);verifyNoInteractions(kitty);
    }
    @Test void soleNativeUnknownReceiptIsPendingWithoutResubmission(){
        settings.setSecondaryEnabled(false);
        server.removeContext("/v1/media/generate");
        server.createContext("/v1/media/generate",x->{posts.incrementAndGet();x.getRequestBody().readAllBytes();TtMediaImageClientTest.reply(x,200,"{\"code\":200,\"data\":{}}");});
        assertThat(request(Duration.ofSeconds(2)).result().pendingOutcome()).isTrue();
        assertThat(service.resume(entry(),Duration.ofSeconds(2)).result().pendingOutcome()).isTrue();
        assertThat(posts).hasValue(1);verifyNoInteractions(kitty);
    }
    @Test void soleSeedreamTaskCanResumeWithoutAnotherPaidSubmission(){
        settings.setSecondaryEnabled(false);settings.setModel("doubao-seedream-5-5-261028");ttDone.set(false);
        assertThat(request(Duration.ofMillis(180)).result().pendingOutcome()).isTrue();var saved=entry();
        service.stop();service=newService();ttDone.set(true);
        assertThat(service.resume(saved,Duration.ofSeconds(2)).model()).isEqualTo("doubao-seedream-5-5-261028");
        assertThat(posts).hasValue(1);verifyNoInteractions(kitty);
    }
    @Test void newActivePhotoOrPlanDoesNotInvalidateAnAlreadyAuthorizedFrozenSubmission() {
        user="storefront:guest:historical";
        person=assets.saveIncoming(user,"original person",image,"image/png");garment=assets.saveIncoming(user,"original garment",image,"image/png");
        var newCurrent=assets.saveIncoming(user,"later photo",image,"image/png");
        var guard=mock(com.example.ykdsummer.storefront.StorefrontAsyncResultGuard.class);
        when(guard.allowInFlight(user,task)).thenReturn(true);
        var provider=mock(org.springframework.beans.factory.ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(guard);
        var templatesProvider=mock(org.springframework.beans.factory.ObjectProvider.class);
        service.setGuards(provider,templatesProvider);
        assertThat(request(Duration.ofSeconds(2)).result().hasImage()).isTrue();
        assertThat(assets.current(user)).contains(newCurrent);
        verify(guard,atLeastOnce()).allowInFlight(user,task);verify(guard,never()).allow(user,task);
    }
    @AfterEach void close(){service.stop();server.stop(0);}
    RecoverableImageChannelService.Outcome request(Duration budget){return request(budget,com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty());}
    RecoverableImageChannelService.Outcome request(Duration budget,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract){try(var w=ImageWorkContext.open(user,task);var scope=RecommendationPreferenceContext.open(user,"fixture-journey","fixture-request");var r=ImageRenderScope.open(user,person,garment,"OUTFIT_TOP_AND_BOTTOM",contract)){
        return service.edit(user,"Exact same person and referenced outfit"+contract.guidance(),List.of(assets.imageEditReference(person),assets.imageEditReference(garment)),budget,true);}}
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void frozenAttributesReachBothChannelsAndTheirReview(boolean failTt){
        var contract=TryOnAttributeReviewTest.contract();ttFailed.set(failTt);
        doAnswer(inv->{assertThat(inv.<ImageRenderScope.References>getArgument(1).tryOnContract()).isEqualTo(contract);return new ImageCandidateReviewService.Review(true,false,"PASS\nAttributes checked");})
            .when(review).review(eq(user),any(),any(),any());
        assertThat(request(Duration.ofSeconds(2),contract).result().hasImage()).isTrue();
        var saved=entry().data();assertThat(saved.references.tryOnContract()).isEqualTo(contract);assertThat(saved.prompt).contains("TOP_LENGTH=LONG","TOP_FIT=LOOSE");
        if(failTt)verify(kitty).editPreservingFrame(contains("TOP_LENGTH=LONG"),anyList(),any());else assertThat(kittyCalls).hasValue(0);
    }
    @Test void restartedChannelCoordinatorRetainsFrozenAttributeContractWithoutResubmission(){
        var contract=TryOnAttributeReviewTest.contract();ttDone.set(false);settings.setTimeout(Duration.ofSeconds(1));
        assertThat(request(Duration.ofMillis(180),contract).result().pendingOutcome()).isTrue();var saved=entry();
        service.stop();service=newService();ttDone.set(true);
        doAnswer(inv->{assertThat(inv.<ImageRenderScope.References>getArgument(1).tryOnContract()).isEqualTo(contract);return new ImageCandidateReviewService.Review(true,false,"PASS\nAttributes checked");})
            .when(review).review(eq(user),any(),any(),any());
        assertThat(service.resume(saved,Duration.ofSeconds(2)).result().hasImage()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);
    }
    ImageChannelJournal.Entry entry(){return journal.recoverable(System.currentTimeMillis(),20).getFirst();}
    @Test void ttSuccessIsReviewedAndKittyIsNotSubmitted(){var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(result.result().reviewEvidence()).startsWith("PASS");assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void ttFailureSwitchesImmediatelyAndDoesNotCreateAnotherTtTask(){ttFailed.set(true);var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);assertThat(result.model()).isEqualTo(options.getImageModel());}
    @Test void ttLateResultSurvivesKitty409(){ttDone.set(false);doAnswer(inv->{kittyCalls.incrementAndGet();ttDone.set(true);return AsyncImageEditGateway.EditResult.error("409待核实");}).when(kitty).editPreservingFrame(anyString(),anyList(),any());var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(result.model()).isEqualTo("tt-image-2");assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);}
    @Test void kittyCanWinWhileTtRemainsRunning(){ttDone.set(false);var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(result.model()).isEqualTo(options.getImageModel());assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);}
    @Test void originalTtReceiptCanFinishAfterKittyWithoutDownloadingOrReplacingItsImage()throws Exception{
        ttDone.set(false);var result=request(Duration.ofSeconds(2));assertThat(result.model()).isEqualTo(options.getImageModel());var chosen=entry();int downloaded=downloads.get();ttDone.set(true);service.reconcileLosingReceipts();
        long end=System.nanoTime()+Duration.ofSeconds(1).toNanos();while(!journal.find(user,chosen.id()).orElseThrow().data().tt.state.equals("SUCCEEDED")&&System.nanoTime()<end)Thread.sleep(5);
        var job=journal.find(user,chosen.id()).orElseThrow().data();assertThat(job.tt.state).isEqualTo("SUCCEEDED");assertThat(job.winner).isEqualTo("KITTY");assertThat(job.resultAsset).isEqualTo(chosen.data().resultAsset);assertThat(downloads).hasValue(downloaded);assertThat(posts).hasValue(1);
    }
    @Test void firstImageFailingReviewDoesNotPreventOtherChannelFromWinning(){doReturn(new ImageCandidateReviewService.Review(false,false,"FAIL\nWrong clothes"),new ImageCandidateReviewService.Review(true,false,"PASS\nCorrect clothes")).when(review).review(eq(user),any(),any(),any());var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(result.model()).isEqualTo(options.getImageModel());assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);}
    @Test void bothRejectedImagesDoNotTriggerAnotherGenerationRound(){doReturn(new ImageCandidateReviewService.Review(false,false,"FAIL\nWrong person")).when(review).review(eq(user),any(),any(),any());var result=request(Duration.ofSeconds(2));assertThat(result.result().confirmedFailure()).isTrue();assertThat(result.result().hasImage()).isFalse();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);}
    @Test void rejectedTtCandidateAndUnknownKittyDoNotPretendNoImageWasGenerated(){
        doReturn(new ImageCandidateReviewService.Review(false,false,"FAIL\nWrong accessories")).when(review).review(eq(user),any(),any(),any());
        doReturn(AsyncImageEditGateway.EditResult.error("409待核实")).when(kitty).editPreservingFrame(anyString(),anyList(),any());
        var result=request(Duration.ofSeconds(2));assertThat(result.result().pendingOutcome()).isTrue();
        assertThat(result.result().errorMessage()).contains("已生成的图片未通过效果检查","无需重新上传");
        assertThat(posts).hasValue(1);
    }
    @Test void knownTtTaskResumesAfterNewCoordinatorInstanceWithoutResubmission(){ttDone.set(false);settings.setTimeout(Duration.ofSeconds(1));var first=request(Duration.ofMillis(180));assertThat(first.result().pendingOutcome()).isTrue();var entry=entry();assertThat(entry.data().tt.taskId).isEqualTo("3456");service.stop();service=newService();ttDone.set(true);var recovered=service.resume(entry,Duration.ofSeconds(2));assertThat(recovered.result().hasImage()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void restartedSubmitUnknownDoesNotResubmitEitherExistingChannel(){ttDone.set(false);settings.setTimeout(Duration.ofSeconds(1));request(Duration.ofMillis(150));var entry=entry();journal.update(user,entry.id(),j->{j.tt.state="SUBMITTING";j.tt.taskId="";j.kitty.state="SUBMITTING";});var result=service.resume(journal.find(user,entry.id()).orElseThrow(),Duration.ofSeconds(1));assertThat(result.result().pendingOutcome()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void exhaustedBudgetNeverStartsSecondChannel(){ttDone.set(false);settings.setTimeout(Duration.ofSeconds(1));var result=request(Duration.ofMillis(120));assertThat(result.result().pendingOutcome()).isTrue();assertThat(kittyCalls).hasValue(0);}
    @Test void conservativeSwitchPolicyKeepsPollingTtInsteadOfStartingKitty(){ttDone.set(false);settings.setFailoverOnUncertain(false);var result=request(Duration.ofMillis(220));assertThat(result.result().pendingOutcome()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void temporaryAuditFailureIsRetriedFromSavedPixelsWithoutGeneratingAgain(){doReturn(new ImageCandidateReviewService.Review(false,true,"审核暂不可用"),new ImageCandidateReviewService.Review(true,false,"PASS")).when(review).review(eq(user),any(),any(),any());settings.setTimeout(Duration.ofSeconds(1));var result=request(Duration.ofMillis(200));assertThat(result.result().pendingOutcome()).isTrue();var e=entry();journal.update(user,e.id(),j->j.tt.nextReviewAt=0);var recovered=service.resume(journal.find(user,e.id()).orElseThrow(),Duration.ofSeconds(2));assertThat(recovered.result().hasImage()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void changedCredentialProfileCannotResumeOrSubmitUsingNewCredentials(){ttDone.set(false);settings.setTimeout(Duration.ofSeconds(1));request(Duration.ofMillis(120));var e=entry();settings.setApiKey("different-account");assertThat(service.resume(e,Duration.ofSeconds(1)).result().pendingOutcome()).isTrue();assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);}
    @Test void interruptedCallerDoesNotSubmitAnyChannel(){Thread.currentThread().interrupt();try{assertThat(request(Duration.ofSeconds(1)).result().pendingOutcome()).isTrue();}finally{Thread.interrupted();}assertThat(posts).hasValue(0);assertThat(kittyCalls).hasValue(0);}
    @Test void realKittyMultipartRetainsBothReferencesAndUsesItsOwnCredential()throws Exception{
        ttFailed.set(true);var body=new AtomicReference<String>();var auth=new AtomicReference<String>();
        server.createContext("/v1/images/edits",x->{body.set(new String(x.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.ISO_8859_1));auth.set(x.getRequestHeaders().getFirst("Authorization"));TtMediaImageClientTest.reply(x,200,"{\"data\":[{\"b64_json\":\""+Base64.getEncoder().encodeToString(image)+"\"}]}");});
        service.stop();kitty=new OpenAiImageEditGateway(primary,options,new ObjectMapper(),HttpClient.newHttpClient());service=newService();
        var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(auth.get()).isEqualTo("Bearer kitty-fixture");
        assertThat(body.get().split("name=\\\"image\\[\\]\\\"",-1)).hasSize(3);assertThat(body.get()).contains("reference-1.png","reference-2.png","1024x1536").doesNotContain("tt-fixture");
    }
    @Test void realKitty409ReceiptIsRetainedAndTtCanStillWin(){
        ttDone.set(false);server.createContext("/v1/images/edits",x->{x.getRequestBody().readAllBytes();x.getResponseHeaders().set("X-Task-Id","kitty-receipt-987");ttDone.set(true);TtMediaImageClientTest.reply(x,409,"{\"task_id\":\"kitty-job-123\",\"error\":{\"message\":\"submission outcome uncertain\",\"code\":\"submission_unknown\"}}");});
        service.stop();kitty=new OpenAiImageEditGateway(primary,options,new ObjectMapper(),HttpClient.newHttpClient());service=newService();var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();
        var receipt=entry().data().kitty;assertThat(receipt.httpStatus).isEqualTo(409);assertThat(receipt.taskId).isEqualTo("kitty-job-123");assertThat(receipt.receipt).isEqualTo("kitty-receipt-987");assertThat(receipt.code).isEqualTo("submission_unknown");assertThat(posts).hasValue(1);
    }
    @Test void realSdkGenerationUsesKittyOnlyAfterTtNativeFailure(){
        ttFailed.set(true);var body=new AtomicReference<String>();var auth=new AtomicReference<String>();
        server.createContext("/v1/images/generations",x->{body.set(new String(x.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));auth.set(x.getRequestHeaders().getFirst("Authorization"));TtMediaImageClientTest.reply(x,200,"{\"created\":1,\"data\":[{\"b64_json\":\""+Base64.getEncoder().encodeToString(image)+"\"}]}");});
        var sdk=com.openai.client.okhttp.OpenAIOkHttpClient.builder().baseUrl(primary.getBaseUrl()).apiKey(primary.getApiKey()).maxRetries(0).build();try{
            service.stop();service=new RecoverableImageChannelService(settings,options,primary,tt,kitty,sdk,journal,review,assets,SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));
            try(var binding=ImageWorkContext.open(user,task)){
                var result=service.generate(user,"public synthetic image",Duration.ofSeconds(3));assertThat(result.result().hasImage()).isTrue();assertThat(auth.get()).isEqualTo("Bearer kitty-fixture");assertThat(body.get()).contains(options.getImageModel()).doesNotContain("tt-fixture");assertThat(posts).hasValue(1);
            }
        }finally{sdk.close();}
    }
    @Test void resultDownloadFailureIsRetriedByTaskStatusWithoutRegenerating(){
        server.removeContext("/result.png");server.createContext("/result.png",x->{if(downloads.incrementAndGet()==1){TtMediaImageClientTest.reply(x,503,"temporary");return;}x.getResponseHeaders().set("Content-Type","image/png");x.sendResponseHeaders(200,image.length);x.getResponseBody().write(image);x.close();});
        settings.setTimeout(Duration.ofSeconds(1));var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(downloads).hasValue(2);assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(0);
    }
    @Test void invalidCompletedTtImageSwitchesImmediatelyInsteadOfRedownloadingForever(){server.removeContext("/result.png");server.createContext("/result.png",x->{downloads.incrementAndGet();x.getResponseHeaders().set("Content-Type","image/png");x.sendResponseHeaders(200,3);x.getResponseBody().write(new byte[]{1,2,3});x.close();});settings.setTimeout(Duration.ofSeconds(10));var result=request(Duration.ofSeconds(2));assertThat(result.result().hasImage()).isTrue();assertThat(result.model()).isEqualTo(options.getImageModel());assertThat(posts).hasValue(1);assertThat(downloads).hasValue(1);assertThat(kittyCalls).hasValue(1);}
    @Test void kittyThatFinishesAfterTtCannotReplaceTheSavedWinner()throws Exception{
        ttDone.set(false);var release=new CountDownLatch(1);var submitted=new CountDownLatch(1);
        doAnswer(inv->{kittyCalls.incrementAndGet();submitted.countDown();ttDone.set(true);release.await(2,TimeUnit.SECONDS);return AsyncImageEditGateway.EditResult.success(image,null);}).when(kitty).editPreservingFrame(anyString(),anyList(),any());
        var result=request(Duration.ofSeconds(2));assertThat(submitted.await(1,TimeUnit.SECONDS)).isTrue();assertThat(result.model()).isEqualTo("tt-image-2");var chosen=entry();release.countDown();
        long until=System.nanoTime()+Duration.ofSeconds(1).toNanos();while(!journal.find(user,chosen.id()).orElseThrow().data().kitty.state.equals("SUCCEEDED")&&System.nanoTime()<until)Thread.sleep(5);
        var finalJob=journal.find(user,chosen.id()).orElseThrow().data();assertThat(finalJob.winner).isEqualTo("TT");assertThat(finalJob.resultAsset).isEqualTo(chosen.data().resultAsset);assertThat(posts).hasValue(1);assertThat(kittyCalls).hasValue(1);
    }
}
