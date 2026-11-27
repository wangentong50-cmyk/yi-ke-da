package com.example.ykdsummer.bot.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.model.AiImage;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class QuotedImagesIngressTest {
    static class ModelReached extends RuntimeException{}
    @Test void modelActuallyReceivesAllFourOrderedImageBytesAndTheOriginalUserInstruction(){
        var assets=mock(LocalImageAssetStore.class);var chat=mock(AiChatService.class);var service=mock(ILinkReplyService.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service,"imageAssets",assets);ReflectionTestUtils.setField(service,"aiChatService",chat);
        var stored=new ArrayList<LocalImageAssetStore.StoredImage>();var sources=new ArrayList<QuotedImageContext.Image>();
        for(int n=0;n<4;n++){
            var image=mock(LocalImageAssetStore.StoredImage.class);byte[] bytes={(byte)n,2,3};when(image.assetId()).thenReturn("image-"+n);when(image.version()).thenReturn(n+1);when(image.mediaType()).thenReturn("image/png");when(assets.readBytes(image)).thenReturn(bytes);stored.add(image);
            sources.add(new QuotedImageContext.Image("CATALOG_ITEM",image.assetId(),image.version(),LocalImageAssetStore.sha256(bytes),"","turn-"+n,"","owner","journey","第一张上衣配第四张裤子",List.of(),List.of()));
        }
        var received=new AtomicReference<List<AiImage>>();
        when(chat.answerWithInternalPromptRich(eq("owner"),eq("第一张上衣配第四张裤子"),anyString(),anyList(),anyList())).thenAnswer(i->{received.set(i.getArgument(3));assertThat((String)i.getArgument(2)).contains("图1至图4","image-0","image-3");throw new ModelReached();});
        try(var context=QuotedImageContext.openAll(sources)){
            assertThatThrownBy(()->service.createLocalQuotedReply("owner","第一张上衣配第四张裤子",stored,"request")).isInstanceOf(ModelReached.class);
        }
        assertThat(received.get()).hasSize(4);for(int n=0;n<4;n++)assertThat(received.get().get(n).bytes()[0]).isEqualTo((byte)n);
    }
    @Test void invalidLaterImageStopsBeforeModelOrAnyAutomaticAnalysis(){
        var assets=mock(LocalImageAssetStore.class);var chat=mock(AiChatService.class);var service=mock(ILinkReplyService.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service,"imageAssets",assets);ReflectionTestUtils.setField(service,"aiChatService",chat);
        var first=mock(LocalImageAssetStore.StoredImage.class);var second=mock(LocalImageAssetStore.StoredImage.class);
        when(first.assetId()).thenReturn("a");when(second.assetId()).thenReturn("b");when(first.version()).thenReturn(1);when(second.version()).thenReturn(1);
        when(first.mediaType()).thenReturn("image/png");when(second.mediaType()).thenReturn("image/png");
        when(assets.readBytes(first)).thenReturn(new byte[]{1});when(assets.readBytes(second)).thenReturn(new byte[]{9});
        var a=new QuotedImageContext.Image("OWN_PHOTO","a",1,LocalImageAssetStore.sha256(new byte[]{1}),"","turn-a","");
        var b=new QuotedImageContext.Image("CATALOG_ITEM","b",1,LocalImageAssetStore.sha256(new byte[]{2}),"","turn-b","");
        try(var context=QuotedImageContext.openAll(List.of(a,b))){assertThatThrownBy(()->service.createLocalQuotedReply("owner","组合",List.of(first,second),"request")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("图片已变化");}
        verifyNoInteractions(chat);
    }
    @Test void aVerifiedPhotoGarmentIsNotBlockedByAnUnrelatedPendingGarment(){
        var assets=mock(LocalImageAssetStore.class);var chat=mock(AiChatService.class);var service=mock(ILinkReplyService.class,CALLS_REAL_METHODS);
        var references=mock(TemporaryGarmentReferenceStore.class);var analyzer=mock(TemporaryGarmentImageAnalyzer.class);var workflow=mock(PhotoRecognitionWorkflow.class);
        ReflectionTestUtils.setField(service,"imageAssets",assets);ReflectionTestUtils.setField(service,"aiChatService",chat);
        ReflectionTestUtils.setField(service,"temporaryGarmentReferences",references);ReflectionTestUtils.setField(service,"temporaryGarmentImageAnalyzer",analyzer);ReflectionTestUtils.setField(service,"photoRecognition",workflow);
        var image=mock(LocalImageAssetStore.StoredImage.class);when(image.assetId()).thenReturn("person");when(image.version()).thenReturn(1);when(image.mediaType()).thenReturn("image/png");when(assets.readBytes(image)).thenReturn(new byte[]{1});
        var top=mock(TemporaryGarmentReferenceStore.Reference.class);when(top.id()).thenReturn("tg_top");when(top.assetId()).thenReturn("person");when(top.version()).thenReturn(1);when(top.category()).thenReturn("TOP");when(top.description()).thenReturn("verified blue shirt");
        when(references.active("owner",assets)).thenReturn(List.of(top));when(analyzer.analyze(anyString(),anyString(),anyString(),anyString(),anyInt())).thenReturn(mock(TemporaryGarmentImageAnalyzer.Result.class));
        when(workflow.pending(anyString(),eq("owner"))).thenReturn(true);
        when(chat.answerWithInternalPromptRich(anyString(),anyString(),anyString(),anyList(),anyList())).thenThrow(new ModelReached());
        var source=new QuotedImageContext.Image("OWN_PHOTO","person",1,LocalImageAssetStore.sha256(new byte[]{1}),"","source","");
        try(var context=QuotedImageContext.open(source)){assertThatThrownBy(()->service.createLocalQuotedReply("owner","保留本人上衣搭裤子",List.of(image),"request")).isInstanceOf(ModelReached.class);}
        verify(workflow,never()).current(anyString(),anyString());
        verifyNoInteractions(analyzer);
    }
    @Test void coldMixedQuoteInventoriesOnlyThePhotoRatherThanGuessingDirectionFromTheWholeInstruction(){
        var assets=mock(LocalImageAssetStore.class);var chat=mock(AiChatService.class);var service=mock(ILinkReplyService.class,CALLS_REAL_METHODS);
        var references=mock(TemporaryGarmentReferenceStore.class);var analyzer=mock(TemporaryGarmentImageAnalyzer.class);
        ReflectionTestUtils.setField(service,"imageAssets",assets);ReflectionTestUtils.setField(service,"aiChatService",chat);ReflectionTestUtils.setField(service,"temporaryGarmentReferences",references);ReflectionTestUtils.setField(service,"temporaryGarmentImageAnalyzer",analyzer);
        var photos=new ArrayList<LocalImageAssetStore.StoredImage>();var quotes=new ArrayList<QuotedImageContext.Image>();
        for(String id:List.of("own","catalog")){
            var image=mock(LocalImageAssetStore.StoredImage.class);when(image.assetId()).thenReturn(id);when(image.version()).thenReturn(1);when(image.mediaType()).thenReturn("image/png");when(assets.readBytes(image)).thenReturn(new byte[]{1});photos.add(image);
            quotes.add(new QuotedImageContext.Image(id.equals("own")?"OWN_PHOTO":"CATALOG_ITEM",id,1,LocalImageAssetStore.sha256(new byte[]{1}),"","source-"+id,""));
        }
        var result=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"scope","turn","own",1,"hash","",List.of());
        when(analyzer.observe("owner","request","own",1)).thenReturn(result);when(chat.answerWithInternalPromptRich(anyString(),anyString(),anyString(),anyList(),anyList())).thenThrow(new ModelReached());
        try(var context=QuotedImageContext.openAll(quotes)){assertThatThrownBy(()->service.createLocalQuotedReply("owner","图1本人上衣配图2商品裤子",photos,"request")).isInstanceOf(ModelReached.class);}
        verify(analyzer).observe("owner","request","own",1);verify(analyzer,never()).analyze(anyString(),anyString(),anyString(),anyString(),anyInt());
    }
}
