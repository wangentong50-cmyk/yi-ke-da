package com.example.ykdsummer.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.nio.file.Path;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository;
import com.example.ykdsummer.fashion.persistence.JdbcFashionHistoryRepository;
import com.example.ykdsummer.fashion.persistence.JdbcFashionCoreRepository;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentSessionPersistence;
import com.example.ykdsummer.bot.file.LocalDocumentAssetStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutAssetPersistence;
import com.example.ykdsummer.localchat.JdbcLocalChatSessionStore;
import com.example.ykdsummer.localchat.JdbcLocalChatEventRepository;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import com.example.ykdsummer.storefront.JdbcStorefrontIdentityRepository;
import com.example.ykdsummer.storefront.StorefrontIdentityService;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository;
import com.example.ykdsummer.storefront.StorefrontPhotoConsentStore;
import com.example.ykdsummer.storefront.StorefrontProperties;
import com.example.ykdsummer.storefront.StorefrontTurnStore;
import com.example.ykdsummer.storefront.StorefrontPhotoDraftService;
import com.example.ykdsummer.storefront.StorefrontMessageProcessor;
import com.example.ykdsummer.storefront.StorefrontAsyncResultGuard;
import com.example.ykdsummer.ai.model.AiImage;
import java.util.Arrays;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.morningwn.protocol.WeixinMessage;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.TextItem;
import io.github.morningwn.protocol.ImageItem;
import java.time.Duration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

/** Proves that a clean MySQL 8.4 database can be migrated through the current schema. */
@Testcontainers(disabledWithoutDocker = true)
class MySqlMigrationContainerTest {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("ykd_summer")
            .withUsername("ykd_test")
            .withPassword("ykd_test_password");

    private static HikariDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static Flyway flyway;

    static java.util.stream.Stream<String> photoColors(){return com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().keySet().stream();}
    @Test void fieldConfirmationKeepsUnchangedColorPatternAndFitConfidence(@TempDir Path directory)throws Exception {
        var images=new LocalImageAssetStore(directory);var refs=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();var service=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,new ObjectMapper().findAndRegisterModules(),images,refs);var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var bitmap=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);for(int y=0;y<100;y++)for(int x=0;x<100;x++)bitmap.setRGB(x,y,0x386CC7);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);var photo=images.saveIncoming("field-user","original",bytes.toByteArray(),"image/png");
        var polygon=List.of(List.of(.1,.1),List.of(.8,.1),List.of(.8,.7),List.of(.1,.7));var pixels=new ObjectMapper().createObjectNode().put("arbitrationVersion",com.example.ykdsummer.ai.service.PhotoPixelColorObserver.VERSION);
        var e=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("BLUE","TOP","LOOSE","",java.math.BigDecimal.ONE,new java.math.BigDecimal(".4"),polygon,"MODEL_PROPOSED_REGION",pixels,"NEEDS_CONFIRMATION","品类待确认","UNRESOLVED","BLUE",List.of("WHITE"),List.of("CATEGORY"));var g=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLUE","STRIPED","蓝白条纹","",new java.math.BigDecimal(".4"),"LOOSE",new java.math.BigDecimal(".7"),e);
        var raw=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from("field-user"),"turn",photo.assetId(),1,photo.contentHash(),"条纹衣物",List.of(g));
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("field-user","field-journey")){tx.execute(status->{service.record("field-user","保留上衣找黑色裤子",raw);return null;});}
        var v=service.current("field-journey","field-user").getFirst();var d=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(v.id(),v.revision(),UUID.randomUUID().toString(),"g","CONFIRM_FIELDS",null,"TOP",null,List.of(),null);var accepted=tx.execute(status->service.decide("field-journey","field-user",d));var a=accepted.result().garments().getFirst();assertEquals("READY",accepted.status());assertEquals("BLUE",a.color());assertEquals("STRIPED",a.pattern());assertEquals(new java.math.BigDecimal(".7"),a.fitConfidence());assertEquals(List.of("WHITE"),a.evidence().visionSecondaryColors());assertEquals("保留上衣找黑色裤子",accepted.resumePrompt());
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("photoColors")
    void everyPhotoColorSurvivesPixelsUserConfirmationPersistenceAndTargetGates(String color,@TempDir Path directory)throws Exception {
        var taxonomy=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().get(color);var bitmap=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);int rgb=Integer.parseInt(taxonomy.hex().substring(1),16);for(int y=0;y<100;y++)for(int x=0;x<100;x++)bitmap.setRGB(x,y,rgb);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);
        var images=new LocalImageAssetStore(directory);String user="color-user-"+color,journey="color-journey-"+color;var photo=images.saveIncoming(user,"original",bytes.toByteArray(),"image/png");var refs=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();var service=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,new ObjectMapper().findAndRegisterModules(),images,refs);var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var polygon=List.of(List.of(.1,.1),List.of(.8,.1),List.of(.8,.7),List.of(.1,.7));var e=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence(color,"TOP","UNKNOWN","SHIRT",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,polygon,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","","UNRESOLVED");var g=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP",color,"SOLID","衣物","",java.math.BigDecimal.ONE,"UNKNOWN",java.math.BigDecimal.ZERO,e);g=com.example.ykdsummer.ai.service.PhotoPixelColorObserver.observe(bytes.toByteArray(),photo.contentHash(),g,false);assertEquals("READY",g.evidence().state());
        var raw=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from(user),"turn",photo.assetId(),1,photo.contentHash(),"衣物",List.of(g));
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(user,journey)){tx.execute(status->{service.record(user,"保留上传上衣，目标是蓝色裤子",raw);return null;});}
        var v=service.current(journey,user).getFirst();var d=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(v.id(),v.revision(),UUID.randomUUID().toString(),"g","CONFIRM",taxonomy.label(),"TOP","UNKNOWN",List.of(),"SOLID");var accepted=tx.execute(status->service.decide(journey,user,d));assertEquals(color,accepted.result().garments().getFirst().color());assertEquals(color,refs.active(user,images).getFirst().color());assertEquals("保留上传上衣，目标是蓝色裤子",accepted.resumePrompt());assertEquals(color,service.latestResult(journey,user,photo.assetId(),1).garments().getFirst().color());
        var candidate=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("c","c","TOP","SHIRT","",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");assertTrue(com.example.ykdsummer.fashion.domain.FashionColorPolicy.accepts(color,candidate));
        var target=new com.example.ykdsummer.fashion.domain.VisualTargetConditions(java.util.Map.of("category","TOP","color",color));assertTrue(target.accepts(candidate));
    }

    @Test void dualPhotoConfirmationPersistsFencesVersionsAndRestoresUserFacts(@TempDir Path directory)throws Exception {
        var images=new LocalImageAssetStore(directory);var refs=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();var mapper=new ObjectMapper().findAndRegisterModules();
        var service=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,mapper,images,refs);var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var bitmap=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);for(int y=0;y<100;y++)for(int x=0;x<100;x++)bitmap.setRGB(x,y,0x4C96AA);
        var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);var photo=images.saveIncoming("photo-user","original",bytes.toByteArray(),"image/png");
        var points=List.of(List.of(.1,.1),List.of(.8,.1),List.of(.8,.7),List.of(.1,.7));
        var evidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("BLUE","TOP","LOOSE","SHIRT",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,points,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","蓝青冲突","UNRESOLVED");
        var g=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLUE","SOLID","蓝色上衣","",java.math.BigDecimal.ONE,"LOOSE",java.math.BigDecimal.ONE,evidence);
        var result=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from("photo-user"),"turn",photo.assetId(),photo.version(),photo.contentHash(),"上衣",List.of(g));
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("photo-user","photo-journey")){tx.execute(status->{service.record("photo-user","保留上衣，找蓝色裤子",result);return null;});}
        var view=service.current("photo-journey","photo-user").getFirst();assertTrue(service.pending("photo-journey","photo-user"));assertTrue(refs.active("photo-user",images).isEmpty());
        var d=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),view.revision(),UUID.randomUUID().toString(),"g","CONFIRM","青色","TOP","LOOSE",List.of(),"SOLID");
        tx.execute(status->{service.decide("photo-journey","photo-user",d);status.setRollbackOnly();return null;});assertTrue(refs.active("photo-user",images).isEmpty());assertTrue(service.pending("photo-journey","photo-user"));
        var decided=tx.execute(status->service.decide("photo-journey","photo-user",d));assertEquals("READY",decided.status());assertEquals("CYAN",decided.result().garments().getFirst().color());assertEquals("BLUE",decided.result().garments().getFirst().evidence().visionColor());assertEquals("保留上衣，找蓝色裤子",decided.resumePrompt());
        assertEquals("CYAN",refs.active("photo-user",images).getFirst().color());assertEquals(decided,tx.execute(status->service.decide("photo-journey","photo-user",d)));
        assertThrows(IllegalArgumentException.class,()->service.get("photo-journey","other-user",view.id()));
        var stale=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),1,UUID.randomUUID().toString(),"g","CONFIRM","RED","TOP","UNKNOWN",List.of(),"SOLID");assertThrows(IllegalArgumentException.class,()->tx.execute(status->service.decide("photo-journey","photo-user",stale)));
        var reset=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),decided.revision(),UUID.randomUUID().toString(),"g","RESET",null,null,null,List.of(),null);var reverted=tx.execute(status->service.decide("photo-journey","photo-user",reset));assertEquals("NEEDS_CONFIRMATION",reverted.status());assertTrue(refs.active("photo-user",images).isEmpty());
        var restored=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,mapper,images,new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore());assertEquals(reverted.revision(),restored.get("photo-journey","photo-user",view.id()).revision());assertTrue(restored.pending("photo-journey","photo-user"));
        var region=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),reverted.revision(),UUID.randomUUID().toString(),"g","REGION",null,null,null,points,null);var checked=tx.execute(status->service.decide("photo-journey","photo-user",region));assertEquals("CYAN",checked.result().garments().getFirst().evidence().pixels().path("observedNearestCode").asText());assertEquals("NEEDS_CONFIRMATION",checked.status());
        var unknown=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),checked.revision(),UUID.randomUUID().toString(),"g","UNSPECIFIED",null,"TOP","UNKNOWN",List.of(),"UNKNOWN");var loose=tx.execute(status->service.decide("photo-journey","photo-user",unknown));assertEquals("UNKNOWN",loose.result().garments().getFirst().color());assertEquals("READY",loose.status());
        var ignored=tx.execute(status->service.decide("photo-journey","photo-user",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),loose.revision(),UUID.randomUUID().toString(),"g","IGNORE_GARMENT",null,null,null,List.of(),null)));assertEquals("TEXT_ONLY",ignored.status());assertTrue(refs.active("photo-user",images).isEmpty());
        var restoredLoose=tx.execute(status->service.decide("photo-journey","photo-user",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),ignored.revision(),UUID.randomUUID().toString(),"g","UNSPECIFIED",null,"TOP","UNKNOWN",List.of(),"UNKNOWN")));

        var cached=service.latestResult("photo-journey","photo-user",photo.assetId(),photo.version());assertEquals("UNKNOWN",cached.garments().getFirst().color());
        var channelImage=images.saveIncoming("channel-user","original",bytes.toByteArray(),"image/png");var channelResult=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,result.schemaVersion(),com.example.ykdsummer.common.security.OpaqueUserKey.from("channel-user"),"channel-turn",channelImage.assetId(),channelImage.version(),channelImage.contentHash(),"上衣",List.of(g));
        tx.execute(status->{service.record("channel-user","保留上衣找蓝色裤子",channelResult);return null;});
        assertTrue(tx.execute(status->service.confirmFromText("channel-user","我要找蓝色裤子")).pending());
        var text=tx.execute(status->service.confirmFromText("channel-user","这件实际是青色上衣"));assertTrue(text.accepted());assertEquals("保留上衣找蓝色裤子",text.resumePrompt());assertEquals("CYAN",refs.active("channel-user",images).getFirst().color());
        var dismissed=tx.execute(status->service.decide("photo-journey","photo-user",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),restoredLoose.revision(),UUID.randomUUID().toString(),null,"TEXT_ONLY",null,null,null,List.of(),null)));assertEquals("TEXT_ONLY",dismissed.status());assertTrue(refs.active("photo-user",images).isEmpty());
        var manual=tx.execute(status->service.decide("photo-journey","photo-user",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),dismissed.revision(),UUID.randomUUID().toString(),null,"MANUAL_GARMENT",null,null,null,List.of(),null)));assertEquals("NEEDS_CONFIRMATION",manual.status());assertEquals("UNKNOWN",manual.result().garments().getFirst().category());
        var replay=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(view.id(),manual.revision(),UUID.randomUUID().toString(),manual.result().garments().getFirst().anchorId(),"CONFIRM","BLUE","TOP","UNKNOWN",List.of(),"UNKNOWN");var finalized=tx.execute(status->service.decide("photo-journey","photo-user",replay));
        tx.execute(status->{service.prepareRetry("photo-journey","photo-user",view.id(),finalized.revision());return null;});assertEquals("REANALYZING",service.get("photo-journey","photo-user",view.id()).status());assertEquals(null,service.latestResult("photo-journey","photo-user",photo.assetId(),photo.version()));service.finishRetry("photo-journey","photo-user",view.id());assertEquals("NEEDS_RETAKE",service.get("photo-journey","photo-user",view.id()).status());

    }

    @Test void ignoringUnneededShoesUnblocksConfirmedPantsOnly(@TempDir Path directory)throws Exception {
        var images=new LocalImageAssetStore(directory);var refs=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();var service=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,new ObjectMapper().findAndRegisterModules(),images,refs);var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var pixels=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);for(int y=0;y<100;y++)for(int x=0;x<100;x++)pixels.setRGB(x,y,0x4C96AA);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(pixels,"png",bytes);var photo=images.saveIncoming("ignore-user","original",bytes.toByteArray(),"image/png");
        var region=List.of(List.of(.1,.1),List.of(.8,.1),List.of(.8,.7),List.of(.1,.7));
        var pantsEvidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("CYAN","BOTTOM","UNKNOWN","TROUSERS",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,region,"MODEL_PROPOSED_REGION",null,"READY","","VISION_AND_ORIGINAL_PIXELS");var shoeEvidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("MULTICOLOR","SHOES","UNKNOWN","",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,region,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","鞋子颜色不清楚","UNRESOLVED");
        var pants=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("pants","BOTTOM","CYAN","SOLID","裤子","",java.math.BigDecimal.ONE,"UNKNOWN",java.math.BigDecimal.ZERO,pantsEvidence);var shoes=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("shoes","SHOES","MULTICOLOR","UNKNOWN","鞋子","",java.math.BigDecimal.ONE,"UNKNOWN",java.math.BigDecimal.ZERO,shoeEvidence);
        var raw=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from("ignore-user"),"turn",photo.assetId(),1,photo.contentHash(),"裤子和鞋子",List.of(pants,shoes));
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("ignore-user","ignore-journey")){tx.execute(status->{service.record("ignore-user","保留裤子找蓝色上衣",raw);return null;});}
        var v=service.current("ignore-journey","ignore-user").getFirst();var d=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(v.id(),v.revision(),UUID.randomUUID().toString(),"shoes","IGNORE_GARMENT",null,null,null,List.of(),null);var accepted=tx.execute(status->service.decide("ignore-journey","ignore-user",d));assertEquals("READY",accepted.status());assertFalse(service.pending("ignore-journey","ignore-user"));assertEquals(1,refs.active("ignore-user",images).size());assertEquals("BOTTOM",refs.active("ignore-user",images).getFirst().category());assertEquals("保留裤子找蓝色上衣",accepted.resumePrompt());
    }

    @Test void lateOldPhotoCannotBlockNewPhotoAndMissingSourceCanBeDismissed(@TempDir Path directory)throws Exception {
        var images=new LocalImageAssetStore(directory);var refs=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();var service=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow(jdbc,new ObjectMapper().findAndRegisterModules(),images,refs);var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));var bitmap=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);String user="ordering-user",journey="ordering-journey";
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(user,journey)){
            var old=images.saveIncoming(user,"old",bytes.toByteArray(),"image/png");tx.execute(status->{service.beginAnalyzing(user,"old-turn","旧照片",old);return null;});
            var fresh=images.saveIncoming(user,"fresh",bytes.toByteArray(),"image/png");tx.execute(status->{service.beginAnalyzing(user,"new-turn","新照片",fresh);return null;});assertFalse(service.active(user,old.assetId(),old.version()));assertTrue(service.active(user,fresh.assetId(),fresh.version()));
            var stale=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from(user),"old-binding",old.assetId(),1,old.contentHash(),"旧图未决",List.of());tx.execute(status->{service.record(user,"旧图",stale);return null;});assertFalse(service.active(user,old.assetId(),old.version()));assertEquals(1,service.current(journey,user).size());
            var v=service.current(journey,user).getFirst();images.deleteVersion(user,fresh.assetId(),fresh.version());assertEquals("NEEDS_RETAKE",service.current(journey,user).getFirst().status());
            // An unfinished model is not silently approved; simulate its checked failure before opting out.
            var failed=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.UNAVAILABLE,stale.schemaVersion(),stale.userScope(),"new-binding",fresh.assetId(),1,fresh.contentHash(),"识别失败",List.of());jdbc.update("UPDATE fashion_photo_recognitions SET status='NEEDS_RETAKE',result_json=? WHERE id=?",new ObjectMapper().writeValueAsString(failed),v.id());
            var d=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.Decision(v.id(),v.revision(),UUID.randomUUID().toString(),null,"TEXT_ONLY",null,null,null,List.of(),null);var skipped=tx.execute(status->service.decide(journey,user,d));assertEquals("TEXT_ONLY",skipped.status());assertFalse(service.pending(journey,user));assertEquals("TEXT_ONLY",service.get(journey,user,v.id()).status());
        }
    }

    @Test void humanColorPublicationIsAtomicAndRequeuesVersionedIndex()throws Exception {
        var pixels=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<100;y++)for(int x=0;x<100;x++)pixels.setRGB(x,y,0x4C96AA);
        var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(pixels,"png",out);var bytes=out.toByteArray();var sha=LocalImageAssetStore.sha256(bytes);
        jdbc.update("INSERT INTO fashion_reference_looks(reference_code,source_file_name,sha256,annotation_json,reference_status,image_asset_id,image_asset_version) VALUES('review-fixture','original.png',?,'{}','ACTIVE','original',1)",sha);
        long look=jdbc.queryForObject("SELECT id FROM fashion_reference_looks WHERE reference_code='review-fixture'",Long.class);
        jdbc.update("INSERT INTO fashion_reference_garments(reference_look_id,item_index,display_name,category_code,sub_category_code,color_primary,attributes_json) VALUES(?,1,'cyan','TOP','SHIRT','CYAN','{}')",look);
        long garment=jdbc.queryForObject("SELECT id FROM fashion_reference_garments WHERE reference_look_id=?",Long.class,look);
        var images=mock(LocalImageAssetStore.class);var image=mock(LocalImageAssetStore.StoredImage.class);
        when(images.find(com.example.ykdsummer.fashion.application.FashionReferenceImportService.PUBLIC_ASSET_OWNER,"original",1)).thenReturn(java.util.Optional.of(image));when(images.readBytes(image)).thenReturn(bytes);
        var service=new com.example.ykdsummer.fashion.application.FashionColorReviewService(jdbc,new ObjectMapper(),images);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var polygon=List.of(List.of(0d,0d),List.of(1d,0d),List.of(1d,1d),List.of(0d,1d));
        String version=(String)service.detail(garment).get("version");
        var review=new com.example.ykdsummer.fashion.application.FashionColorReviewService.Review(version,"CYAN",List.of(),polygon,true,true);
        tx.execute(status->{service.publish(garment,review,"admin-fixture");status.setRollbackOnly();return null;});
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_annotation_revisions WHERE reference_code='review-fixture'",Integer.class));
        tx.execute(status->service.publish(garment,review,"admin-fixture"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_annotation_revisions WHERE reference_code='review-fixture'",Integer.class));
        assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM fashion_reference_semantic_index_jobs WHERE reference_look_id=?",String.class,look));
        assertEquals("ACCEPTED",jdbc.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(attributes_json,'$.colorProfile.status')) FROM fashion_reference_garments WHERE id=?",String.class,garment));
        assertThrows(IllegalArgumentException.class,()->tx.execute(status->service.publish(garment,review,"stale-admin")));
    }

    @BeforeAll
    static void migrateSchema() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(MYSQL.getJdbcUrl());
        config.setUsername(MYSQL.getUsername());
        config.setPassword(MYSQL.getPassword());
        config.setMaximumPoolSize(2);
        dataSource = new HikariDataSource(config);
        flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void closeDataSource() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void guideContextJoinsUiSelectionsAndAsyncReceiptsWithinTheActiveJourneyOnly() {
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var identity = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        var turns = new StorefrontTurnStore(jdbc, transactions, new ObjectMapper());
        var events = new JdbcLocalChatEventRepository(jdbc);
        String suffix = UUID.randomUUID().toString();
        Instant now = Instant.now();
        var device = identity.provisionDevice("guide-" + suffix, "向导测试门店", UUID.randomUUID().toString(),
                "kiosk", "测试屏幕", StorefrontTurnStore.fingerprint(suffix), now);
        var guest = identity.startGuest(device, StorefrontTurnStore.fingerprint("session" + suffix),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "storefront:guest:" + suffix, now, now.plusSeconds(3600), now.plusSeconds(3600));
        String user = guest.session().scopedUserId();
        String journey = guest.journey().id();
        String request = UUID.randomUUID().toString();
        turns.claim(journey, request, "SELECT", StorefrontTurnStore.fingerprint("choice"));
        turns.complete(journey, request, 200, java.util.Map.of("text", "已选灰色裤子"),
                java.util.Map.of("role", "user", "text", "选这件"),
                java.util.Map.of("role", "assistant", "text", "已选灰色裤子",
                        "actions", List.of(java.util.Map.of("id", "MAKE_BOARD", "label", "看搭配效果"))));
        events.append(user, StorefrontTurnStore.fingerprint("prior" + suffix), "IMAGE", "old-task",
                "旧会话成品", "old-asset", 1, now.minusSeconds(10));
        events.append(user, StorefrontTurnStore.fingerprint("current" + suffix), "IMAGE", "current-task",
                "试穿图已完成", "current-asset", 2, now.plusMillis(1));
        events.append("storefront:guest:another", StorefrontTurnStore.fingerprint("other" + suffix),
                "IMAGE", "other-task", "其他人的成品", "other-asset", 3, now);
        var provider = new com.example.ykdsummer.storefront.StorefrontConversationContextProvider(
                jdbc, new ObjectMapper(), turns);
        String context = provider.contextFor(user);
        assertTrue(context.contains("已选灰色裤子"));
        assertTrue(context.contains("MAKE_BOARD"));
        assertTrue(context.contains("current-asset"));
        assertTrue(context.contains("\"version\":2"));
        assertFalse(context.contains("old-asset"));
        assertFalse(context.contains("other-asset"));
        assertEquals("", provider.contextFor("ordinary-wechat-user"));
        jdbc.update("UPDATE storefront_journeys SET ended_at=? WHERE id=?", Timestamp.from(now), journey);
        assertEquals("", provider.contextFor(user));
    }

    @Test
    void migratesTheEmptyDatabaseToV81() {
        assertEquals("81", flyway.info().current().getVersion().getVersion());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM ai_cost_budgets",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM ai_cost_calls",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM image_channel_jobs",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_snapshots",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_checkpoints",Integer.class));
    }

    @Test
    void visualMemoryTransitionsAreDurableScopedIdempotentAndReversible() {
        var store=new com.example.ykdsummer.fashion.application.VisualMemoryPolicyStore(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());
        String user="visual-policy-"+UUID.randomUUID(),journey=UUID.randomUUID().toString(),request=UUID.randomUUID().toString();
        String key="CATEGORY:POLO:COLOR:WHITE";
        var transaction=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.executeWithoutResult(s->store.transition(user,journey,request,key,"SOFT","","日常也愿考虑"));
        transaction.executeWithoutResult(s->store.transition(user,journey,request,key,"SOFT","","日常也愿考虑"));
        assertEquals("SOFT",store.policy(user,key).status());assertEquals(1,store.events(user).size());
        var preference=new com.example.ykdsummer.fashion.domain.FashionUserPreference(1,"COLOR","WHITE","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","POLO",1);
        assertEquals("SOFT_NEGATIVE",store.effective(user,List.of(preference),"").getFirst().source());
        long event=((Number)store.events(user).getFirst().get("id")).longValue();String undo=UUID.randomUUID().toString();
        transaction.executeWithoutResult(s->store.revert(user,event,journey,undo));
        transaction.executeWithoutResult(s->store.revert(user,event,journey,undo));
        assertEquals("EXCLUDE",store.policy(user,key).status());assertEquals(2,store.events(user).size());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->transaction.executeWithoutResult(s->store.revert("another-user",event,journey,UUID.randomUUID().toString())));
    }

    @Test
    void scenarioExceptionDoesNotDisableOrdinaryPreferenceOrOtherUsers() {
        var store=new com.example.ykdsummer.fashion.application.VisualMemoryPolicyStore(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());
        String user="visual-context-"+UUID.randomUUID();String key="CATEGORY:POLO:COLOR:WHITE";
        var transaction=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.executeWithoutResult(s->store.transition(user,UUID.randomUUID().toString(),UUID.randomUUID().toString(),key,"SCENARIO","EVENT","公司活动"));
        var preference=new com.example.ykdsummer.fashion.domain.FashionUserPreference(1,"COLOR","WHITE","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","POLO",1);
        assertEquals(1,store.effective(user,List.of(preference),"DAILY").size());
        assertEquals(0,store.effective(user,List.of(preference),"EVENT").size());
        assertEquals(1,store.effective("other",List.of(preference),"EVENT").size());
        assertEquals("EXCLUDE",store.policy(user,key).status());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="FASHION_REFERENCE_SCALE",matches="true")
    void filteredRecallFindsOlderSparseMatchesAtOneThousandTenThousandAndOneHundredThousandRows() throws Exception {
        String prefix="scale-"+UUID.randomUUID();
        String digits="(SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)";
        String sequence="SELECT a.n+10*b.n+100*c.n+1000*d.n+10000*e.n n FROM "+digits+" a CROSS JOIN "+digits+" b CROSS JOIN "+digits+" c CROSS JOIN "+digits+" d CROSS JOIN "+digits+" e";
        var repository=new com.example.ykdsummer.fashion.persistence.JdbcFashionReferenceRepository(jdbc,
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)),new ObjectMapper());
        var criteria=com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.from("TOP","SCALE_TEST_RED",List.of(),null,null,List.of(),List.of(),null);
        int previous=0;var timings=new java.util.ArrayList<java.util.Map<String,Object>>();
        try {
            for(int size:List.of(1000,10000,100000)){
                jdbc.update("INSERT INTO fashion_reference_looks(reference_code,source_file_name,sha256,annotation_json,reference_status) SELECT CONCAT(?,'-',n),'synthetic-scale.jpg',SHA2(CONCAT(?,'-',n),256),'{}','ACTIVE' FROM ("+sequence+") numbers WHERE n>=? AND n<?",prefix,prefix,previous,size);
                jdbc.update("""
                    INSERT INTO fashion_reference_garments(reference_look_id,item_index,display_name,category_code,sub_category_code,color_primary,attributes_json)
                    SELECT l.id,1,'synthetic-only','TOP','T_SHIRT',IF(l.reference_code=?,'SCALE_TEST_RED','BLACK'),'{}'
                    FROM fashion_reference_looks l WHERE l.reference_code LIKE ?
                    AND NOT EXISTS (SELECT 1 FROM fashion_reference_garments g WHERE g.reference_look_id=l.id)
                    """,prefix+"-0",prefix+"-%");
                var runs=new java.util.ArrayList<Long>();
                for(int run=0;run<3;run++){
                    long started=System.nanoTime();var found=repository.activeHardMatches(criteria,6);
                    runs.add((System.nanoTime()-started)/1_000_000);
                    assertEquals(1,found.size());assertEquals(prefix+"-0",found.getFirst().referenceCode());
                }
                timings.add(java.util.Map.of("syntheticCatalogSize",size,"queryMilliseconds",runs));previous=size;
            }
            java.nio.file.Files.writeString(Path.of("target/reference-filter-scale-report.json"),new ObjectMapper().writeValueAsString(java.util.Map.of(
                "source","isolated-MySQL-synthetic-catalog","queriesPerSize",3,"results",timings,
                "note","Sparse older match recall and query latency only; not vector relevance, human quality, concurrency or p95.")));
        }finally{jdbc.update("DELETE FROM fashion_reference_looks WHERE reference_code LIKE ?",prefix+"-%");}
    }

    @Test void categoryPreferencesAndOwnedDecisionEvidenceSurviveNewStoreInstances() {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var scopes=new FashionUserScopeResolver(jdbc,tx);
        var core=new JdbcFashionCoreRepository(jdbc,tx,scopes,new ObjectMapper());
        String user="scope-test-"+UUID.randomUUID();
        var jacket=new FashionPreferenceUpdate("FIT","LOOSE","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"MEMBER_CONFIRMED","explicit","CATEGORY","JACKET");
        var shirt=new FashionPreferenceUpdate("FIT","LOOSE","POSITIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"MEMBER_CONFIRMED","explicit","CATEGORY","T_SHIRT");
        var first=core.upsertPreference(user,jacket);var second=core.upsertPreference(user,shirt);
        assertEquals(2,core.preferences(user).size());
        assertFalse(core.deletePreferenceById("other-"+user,first.preferenceId()));
        assertTrue(core.deletePreferenceById(user,first.preferenceId()));
        assertEquals(second.preferenceId(),core.preferences(user).getFirst().preferenceId());
        var mapper=new ObjectMapper().findAndRegisterModules();
        var audit=new com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore(jdbc,mapper);
        try(var context=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(user,"journey","request")){
            audit.record("RETRIEVAL",java.util.Map.of("selected",List.of("one")),42,1);
        }
        var restarted=new com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore(jdbc,mapper);
        assertEquals(1,restarted.forRequest("journey",user,"request").size());
        assertTrue(restarted.forRequest("journey","other-"+user,"request").isEmpty());
        assertTrue(restarted.forRequest("another",user,"request").isEmpty());
    }

    @Test
    void candidateFeedbackSurvivesRestartIsJourneyScopedAndUndoRemovesRankingEffect() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var identity = new JdbcStorefrontIdentityRepository(jdbc, tx);
        String suffix=UUID.randomUUID().toString(); Instant now=Instant.now();
        var device=identity.provisionDevice("feedback-"+suffix,"反馈测试",UUID.randomUUID().toString(),"kiosk","屏幕",StorefrontTurnStore.fingerprint(suffix),now);
        var guest=identity.startGuest(device,StorefrontTurnStore.fingerprint("session"+suffix),UUID.randomUUID().toString(),UUID.randomUUID().toString(),UUID.randomUUID().toString(),
            "storefront:guest:"+suffix,now,now.plusSeconds(3600),now.plusSeconds(3600));
        String journey=guest.journey().id(),user=guest.session().scopedUserId();
        var objectMapper=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var store=new com.example.ykdsummer.storefront.StorefrontCandidateFeedbackStore(jdbc,objectMapper);
        var preference=new com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate("COLOR","BLACK","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"CURRENT_JOURNEY","明确颜色反馈");
        store.record(journey,"feedback",user,"candidate",java.util.Map.of(),java.util.List.of("COLOR"),java.util.List.of(preference),java.util.List.of());
        var restarted=new com.example.ykdsummer.storefront.StorefrontCandidateFeedbackStore(jdbc,objectMapper);
        assertEquals("BLACK",restarted.preferences(journey,user).getFirst().valueCode());
        assertTrue(restarted.preferences(journey,"other-user").isEmpty());
        assertTrue(restarted.preferences(UUID.randomUUID().toString(),user).isEmpty());
        assertTrue(restarted.excludedCandidates(journey,user).contains("candidate"));
        restarted.undo(journey,"feedback",user);
        assertTrue(restarted.preferences(journey,user).isEmpty());
        assertTrue(restarted.excludedCandidates(journey,user).isEmpty());
        assertEquals("UNDONE",restarted.find(journey,"feedback",user).status());
    }

    @Test
    void currentPersonPhotoSurvivesRestartAndCannotCrossJourneyOrOwnerOrExpiry() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var identity = new JdbcStorefrontIdentityRepository(jdbc, tx);
        String suffix = UUID.randomUUID().toString();
        Instant now = Instant.now();
        var device = identity.provisionDevice("photo-" + suffix, "照片复用测试", UUID.randomUUID().toString(),
                "kiosk", "屏幕", StorefrontTurnStore.fingerprint(suffix), now);
        var guest = identity.startGuest(device, StorefrontTurnStore.fingerprint("session" + suffix),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "storefront:guest:" + suffix, now, now.plusSeconds(3600), now.plusSeconds(3600));
        String journey = guest.journey().id(), user = guest.session().scopedUserId();
        var photo = new com.example.ykdsummer.storefront.StorefrontPersonPhotoStore.Photo(journey, user,
                UUID.randomUUID().toString(), "original-person", 1, "hash", "template", "READY", "", now.plusSeconds(3600));
        new com.example.ykdsummer.storefront.StorefrontPersonPhotoStore(jdbc).save(photo);
        var restarted = new com.example.ykdsummer.storefront.StorefrontPersonPhotoStore(jdbc);
        assertEquals(photo.assetId(), restarted.current(journey, user).orElseThrow().assetId());
        assertTrue(restarted.current(journey, "other").isEmpty());
        assertTrue(restarted.current(UUID.randomUUID().toString(), user).isEmpty());
        jdbc.update("UPDATE storefront_current_person_photo SET expires_at=? WHERE journey_id=?", Timestamp.from(now.minusSeconds(1)), journey);
        assertTrue(restarted.current(journey, user).isEmpty());
        restarted.save(photo);
        jdbc.update("UPDATE storefront_journeys SET ended_at=? WHERE id=?", Timestamp.from(now), journey);
        assertTrue(restarted.current(journey, user).isEmpty());
    }

    @Test
    void createsTheCoreConversationAndFashionTables() {
        List<String> requiredTables = List.of(
                "app_users",
                "chat_conversations",
                "outbox_events",
                "bot_instances",
                "fashion_wardrobe_items",
                "fashion_clothing_candidates",
                "fashion_garment_cutout_tasks",
                "fashion_wardrobe_confirmation_operations",
                "fashion_sent_artifact_bindings",
                "fashion_garment_anchors",
                "temporary_image_buffer_assets",
                "ilink_inbox",
                "agent_operations",
                "ilink_outbox_parts",
                "ilink_send_attempts",
                "image_asset_work_leases",
                "temporary_garment_selection_sessions",
                "temporary_garment_cutout_assets",
                "storefront_pending_workflows",
                "local_chat_sessions",
                "local_chat_events",
                "reminder_deliveries",
                "storefront_stores",
                "storefront_devices",
                "storefront_member_accounts",
                "storefront_member_identities",
                "storefront_journeys",
                "storefront_sessions",
                "storefront_member_consents",
                "storefront_web_request",
                "storefront_web_timeline",
                "storefront_photo_drafts",
                "storefront_journey_consents",
                "storefront_current_person_photo",
                "agent_plans","agent_plan_steps","agent_plan_revisions","agent_plan_operations",
                "agent_plan_receipts","agent_experience_cases","agent_experience_policies");

        for (String table : requiredTables) {
            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name = ?
                    """, Integer.class, table);
            assertEquals(1, count, () -> "missing table after Flyway migration: " + table);
        }
        Integer queueColumns = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'storefront_web_request'
                   AND column_name IN ('payload_json', 'lease_owner', 'lease_until', 'attempt_count')
                """, Integer.class);
        assertEquals(4, queueColumns);
        Integer retentionColumn = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'storefront_journeys'
                   AND column_name = 'media_purged_at'
        """, Integer.class);
        assertEquals(1, retentionColumn);
        Integer consentColumns = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'storefront_journey_consents'
                   AND column_name IN ('consent_version', 'granted_at', 'revoked_at', 'notice_snapshot', 'source')
                """, Integer.class);
        assertEquals(5, consentColumns);
    }

    @Test
    void storefrontRequestReplaysOnceAndTimelineIsolatedByJourney() throws InterruptedException {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository identity = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        StorefrontTurnStore turns = new StorefrontTurnStore(jdbc, transactions, new ObjectMapper());
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        var device = identity.provisionDevice("turn-" + suffix, "测试门店", UUID.randomUUID().toString(),
                "kiosk-1", "测试屏幕", "d".repeat(56) + suffix, now);
        var guest = identity.startGuest(device, "e".repeat(56) + suffix, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "storefront:guest:" + UUID.randomUUID(), now, now.plusSeconds(3600), now.plusSeconds(3600));
        String journey = guest.journey().id();
        StorefrontPhotoConsentStore photoConsents = new StorefrontPhotoConsentStore(jdbc);
        photoConsents.grant(journey, "notice-v1", "已核阅的测试照片说明", now);
        assertTrue(photoConsents.isGranted(journey, "notice-v1"));
        assertFalse(photoConsents.isGranted(journey, "notice-v2"));
        photoConsents.revoke(journey, "notice-v1", now.plusSeconds(1));
        assertFalse(photoConsents.isGranted(journey, "notice-v1"));
        String request = UUID.randomUUID().toString();
        assertEquals(StorefrontTurnStore.State.NEW, turns.claim(journey, request, "MESSAGE", "a".repeat(64)).state());
        assertEquals(StorefrontTurnStore.State.RUNNING,
                turns.claim(journey, request, "MESSAGE", "a".repeat(64)).state());
        assertEquals(StorefrontTurnStore.State.CONFLICT,
                turns.claim(journey, request, "MESSAGE", "b".repeat(64)).state());
        turns.complete(journey, request, 200, java.util.Map.of("text", "已推荐"),
                java.util.Map.of("role", "user", "text", "找上衣"),
                java.util.Map.of("role", "assistant", "text", "已推荐"));
        assertEquals(StorefrontTurnStore.State.REPLAY,
                turns.claim(journey, request, "MESSAGE", "a".repeat(64)).state());
        assertEquals("已推荐", ((com.fasterxml.jackson.databind.JsonNode) turns.claim(
                journey, request, "MESSAGE", "a".repeat(64)).replay().getBody()).path("text").asText());
        assertEquals(2, turns.timeline(journey).size());
        String workflow = UUID.randomUUID().toString();
        assertEquals(StorefrontTurnStore.State.NEW, turns.claim(journey, workflow, "WORKFLOW",
                StorefrontTurnStore.fingerprint("FIND_COMPANION")).state());
        turns.complete(journey, workflow, 200, java.util.Map.of("accepted", true),
                java.util.Map.of("role", "user", "text", "FIND_COMPANION"),
                java.util.Map.of("role", "assistant", "text", "已找到互补单品"));
        assertEquals("找互补单品", turns.timeline(journey).get(2).path("text").asText());
        String interrupted = UUID.randomUUID().toString();
        assertEquals(StorefrontTurnStore.State.NEW,
                turns.claim(journey, interrupted, "MESSAGE", "c".repeat(64)).state());
        turns.recordUser(journey, interrupted, java.util.Map.of("role", "user", "text", "继续试穿"));
        assertEquals(1, turns.markStaleUnknown(now.plus(Duration.ofMinutes(16))));
        var unknown = turns.claim(journey, interrupted, "MESSAGE", "c".repeat(64));
        assertEquals(StorefrontTurnStore.State.REPLAY, unknown.state());
        assertEquals(503, unknown.replay().getStatusCode().value());
        assertEquals(6, turns.timeline(journey).size());
        assertTrue(turns.timeline(UUID.randomUUID().toString()).isEmpty());

        String queuedFirst = UUID.randomUUID().toString();
        String queuedSecond = UUID.randomUUID().toString();
        String queuedFingerprint = StorefrontTurnStore.fingerprint("queued");
        assertEquals("QUEUED", turns.enqueue(journey, queuedFirst, "MESSAGE", queuedFingerprint,
                java.util.Map.of("prompt", "先找一件上衣"),
                java.util.Map.of("role", "user", "text", "先找一件上衣")).state());
        assertEquals("QUEUED", turns.enqueue(journey, queuedFirst, "MESSAGE", queuedFingerprint,
                java.util.Map.of("prompt", "先找一件上衣"),
                java.util.Map.of("role", "user", "text", "先找一件上衣")).state());
        assertEquals("CONFLICT", turns.enqueue(journey, queuedFirst, "MESSAGE",
                StorefrontTurnStore.fingerprint("different"), java.util.Map.of("prompt", "other"),
                java.util.Map.of("role", "user", "text", "other")).state());
        Thread.sleep(5);
        assertEquals("QUEUED", turns.enqueue(journey, queuedSecond, "WORKFLOW",
                StorefrontTurnStore.fingerprint("MAKE_BOARD"), java.util.Map.of("actionId", "MAKE_BOARD"),
                java.util.Map.of("role", "user", "text", "生成搭配图")).state());
        String workerOne = UUID.randomUUID().toString();
        String workerTwo = UUID.randomUUID().toString();
        var firstOperation = turns.claimNext(workerOne, Duration.ofMinutes(2));
        assertEquals(queuedFirst, firstOperation.requestId());
        assertNull(turns.claimNext(workerTwo, Duration.ofMinutes(2)),
                "a second operation in one journey must wait behind the active lease");
        turns.completeOperation(firstOperation, workerOne, 200, java.util.Map.of("text", "已找到上衣"),
                java.util.Map.of("role", "assistant", "text", "已找到上衣"));
        assertEquals("COMPLETE", turns.operation(journey, queuedFirst).state());
        var secondOperation = turns.claimNext(workerTwo, Duration.ofMinutes(2));
        assertEquals(queuedSecond, secondOperation.requestId());
        turns.completeOperation(secondOperation, workerTwo, 200, java.util.Map.of("message", "已生成搭配图"),
                java.util.Map.of("role", "assistant", "text", "已生成搭配图"));
        assertEquals("已找到上衣", turns.timeline(journey).get(8).path("text").asText());
        assertEquals("已生成搭配图", turns.timeline(journey).get(9).path("text").asText());
        String interruptedQueued = UUID.randomUUID().toString();
        turns.enqueue(journey, interruptedQueued, "MESSAGE", StorefrontTurnStore.fingerprint("interrupted"),
                java.util.Map.of("prompt", "继续"), java.util.Map.of("role", "user", "text", "继续"));
        var leased = turns.claimNext(workerOne, Duration.ofMinutes(2));
        jdbc.update("""
                UPDATE storefront_web_request SET lease_until = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(6))
                 WHERE journey_id = ? AND request_id = ?
                """, journey, interruptedQueued);
        assertEquals(1, turns.markStaleUnknown(Instant.now()));
        assertEquals("UNKNOWN", turns.operation(journey, interruptedQueued).state());
        assertThrows(IllegalStateException.class, () -> turns.completeOperation(leased, workerOne, 200,
                java.util.Map.of("text", "late result"), java.util.Map.of("role", "assistant", "text", "late result")));
    }

    @Test
    void storefrontSessionFeedbackOnlyIncludesAcceptedDislikeActions() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository identity = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        StorefrontTurnStore turns = new StorefrontTurnStore(jdbc, transactions, new ObjectMapper());
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        var device = identity.provisionDevice("feedback-" + suffix, "测试门店", UUID.randomUUID().toString(),
                "kiosk-1", "测试屏幕", "b".repeat(56) + suffix, now);
        var guest = identity.startGuest(device, "c".repeat(56) + suffix, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "storefront:guest:" + UUID.randomUUID(), now, now.plusSeconds(3600), now.plusSeconds(3600));
        String journey = guest.journey().id();
        String rejected = UUID.randomUUID().toString();
        assertEquals(StorefrontTurnStore.State.NEW, turns.claim(journey, rejected, "WORKFLOW",
                StorefrontTurnStore.fingerprint("DISLIKE")).state());
        turns.complete(journey, rejected, 409, java.util.Map.of("accepted", false),
                java.util.Map.of("role", "user", "text", "不喜欢这套", "meta", "WORKFLOW:DISLIKE"),
                java.util.Map.of("role", "assistant", "text", "当前没有可反馈的搭配"));
        assertEquals("", turns.sessionFeedbackContext(journey));

        String accepted = UUID.randomUUID().toString();
        assertEquals(StorefrontTurnStore.State.NEW, turns.claim(journey, accepted, "WORKFLOW",
                StorefrontTurnStore.fingerprint("DISLIKE")).state());
        turns.complete(journey, accepted, 200, java.util.Map.of("accepted", true),
                java.util.Map.of("role", "user", "text", "不喜欢这套", "meta", "WORKFLOW:DISLIKE"),
                java.util.Map.of("role", "assistant", "text", "只在本轮记录这条反馈"));
        String context = turns.sessionFeedbackContext(journey);
        assertTrue(context.contains("累计 1 次"));
        assertTrue(context.contains("不写入长期会员偏好"));
    }

    @Test
    void photoDraftSurvivesServiceRecreationAndMergesOneTextTurn(@TempDir Path tempDir) throws Exception {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository identity = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        var device = identity.provisionDevice("draft-" + suffix, "测试门店", UUID.randomUUID().toString(),
                "kiosk-1", "测试屏幕", "f".repeat(56) + suffix, now);
        var guest = identity.startGuest(device, "a".repeat(56) + suffix, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "storefront:guest:" + UUID.randomUUID(), now, now.plusSeconds(3600), now.plusSeconds(3600));
        var assets = new LocalImageAssetStore(tempDir);
        var processor = mock(StorefrontMessageProcessor.class);
        var turns = new StorefrontTurnStore(jdbc, transactions, new ObjectMapper());
        var drafts = new StorefrontPhotoDraftService(jdbc, new ObjectMapper(), assets, processor, transactions, turns);
        String id = UUID.randomUUID().toString();
        var image = new AiImage("image/png", new byte[]{1, 2, 3}, AiImage.Detail.AUTO);
        assertEquals("WAITING", drafts.create(guest.session(), id, List.of(image)).state());
        var restarted = new StorefrontPhotoDraftService(jdbc, new ObjectMapper(), assets, processor, transactions, turns);
        assertEquals(id, restarted.active(guest.journey().id()).id());
        assertEquals(id, restarted.latest(guest.journey().id()).id());
        assertEquals(1, turns.timeline(guest.journey().id()).size());
        assertEquals("WAITING", restarted.appendText(guest.session(), id, "帮我配裤子").state());
        assertEquals("WAITING", restarted.appendText(guest.session(), id, "帮我配裤子").state());
        assertThrows(StorefrontPhotoDraftService.DraftFailure.class,
                () -> restarted.appendText(guest.session(), id, "换成裙子"));
        assertEquals("帮我配裤子", turns.timeline(guest.journey().id()).get(0).path("text").asText());
        assertThrows(StorefrontPhotoDraftService.DraftFailure.class,
                () -> restarted.create(guest.session(), id,
                        List.of(new AiImage("image/png", new byte[]{9}, AiImage.Detail.AUTO))));
        when(processor.enqueue(eq(guest.journey().id()), eq(guest.session().scopedUserId()),
                eq(id), eq("帮我配裤子"), isNull(), anyList(), isNull(), isNull(), isNull(), eq(com.example.ykdsummer.storefront.StorefrontPhotoPurpose.AUTO))).thenAnswer(invocation ->
                turns.enqueue(guest.journey().id(), id, "MESSAGE", StorefrontTurnStore.fingerprint("draft"),
                        java.util.Map.of("prompt", "帮我配裤子"),
                        java.util.Map.of("role", "user", "text", "帮我配裤子")));
        Thread.sleep(20);
        restarted.dispatchDue();
        for (int attempt = 0; attempt < 100
                && turns.operation(guest.journey().id(), id) == null; attempt++) {
            Thread.sleep(20);
        }
        assertEquals("QUEUED", turns.operation(guest.journey().id(), id).state());
        String worker = UUID.randomUUID().toString();
        var queued = turns.claimNext(worker, Duration.ofMinutes(2));
        assertEquals(id, queued.requestId());
        turns.completeOperation(queued, worker, 200, java.util.Map.of("text", "processed"),
                java.util.Map.of("role", "assistant", "text", "processed"));
        restarted.reconcileCompletedOperations();
        assertEquals("COMPLETE", restarted.get(guest.journey().id(), id).state());
        restarted.dispatchDue();
        verify(processor, times(1)).enqueue(eq(guest.journey().id()), eq(guest.session().scopedUserId()),
                eq(id), eq("帮我配裤子"), isNull(), anyList(), isNull(), isNull(), isNull(), eq(com.example.ykdsummer.storefront.StorefrontPhotoPurpose.AUTO));
        String persistedReplyDraft = UUID.randomUUID().toString();
        restarted.create(guest.session(), persistedReplyDraft, List.of(image));
        jdbc.update("""
                UPDATE storefront_photo_drafts SET state = 'RUNNING', updated_at = ?
                 WHERE journey_id = ? AND draft_id = ?
                """, Timestamp.from(Instant.now().minus(Duration.ofMinutes(16))),
                guest.journey().id(), persistedReplyDraft);
        assertEquals(StorefrontTurnStore.State.NEW, turns.claim(guest.journey().id(),
                persistedReplyDraft, "MESSAGE", "a".repeat(64)).state());
        turns.complete(guest.journey().id(), persistedReplyDraft, 200,
                java.util.Map.of("text", "已处理"), java.util.Map.of("role", "user"),
                java.util.Map.of("role", "assistant", "text", "已处理"));
        restarted.reconcileStale();
        assertEquals("COMPLETE", restarted.get(guest.journey().id(), persistedReplyDraft).state());
        drafts.shutdown();
        restarted.shutdown();
    }

    @Test
    void storefrontReplacesThePreviousCustomerOnTheSameDeviceAndKeepsMemberJourneys() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository storefront = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var device = storefront.provisionDevice("test-" + suffix, "测试门店", UUID.randomUUID().toString(),
                "kiosk-1", "门店屏幕", "a".repeat(56) + suffix, now);
        String guestAKey = "b".repeat(56) + suffix;
        String guestBKey = "c".repeat(56) + suffix;
        var guestA = storefront.startGuest(device, guestAKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), "storefront:guest:" + UUID.randomUUID(),
                now, now.plusSeconds(3600), now.plusSeconds(3600));
        assertTrue(storefront.activeSession(guestAKey, now).isPresent());
        var guestB = storefront.startGuest(device, guestBKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), "storefront:guest:" + UUID.randomUUID(),
                now.plusSeconds(1), now.plusSeconds(3601), now.plusSeconds(3601));
        assertTrue(storefront.activeSession(guestAKey, now.plusSeconds(2)).isEmpty());
        assertEquals("NEXT_CUSTOMER", jdbc.queryForObject(
                "SELECT end_reason FROM storefront_journeys WHERE id = ?", String.class, guestA.journey().id()));
        assertTrue(storefront.activeSession(guestBKey, now.plusSeconds(2)).isPresent());

        String memberId = UUID.randomUUID().toString();
        var member = storefront.createMember(device, memberId, "member-" + suffix,
                "member-" + suffix, "test-password-hash", "会员", now.plusSeconds(3));
        String memberKey = "d".repeat(56) + suffix;
        var memberSession = storefront.startMember(device, member, memberKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), now.plusSeconds(4), now.plusSeconds(3604), now.plusSeconds(3604));
        assertTrue(storefront.activeSession(guestBKey, now.plusSeconds(5)).isEmpty());
        var next = storefront.startNextMemberJourney(memberKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), now.plusSeconds(6), now.plusSeconds(3606)).orElseThrow();
        assertEquals(member.scopedUserId(), next.scopedUserId());
        assertEquals(next.id(), storefront.activeSession(memberKey, now.plusSeconds(7)).orElseThrow().journeyId());
        assertEquals("NEW_JOURNEY", jdbc.queryForObject(
                "SELECT end_reason FROM storefront_journeys WHERE id = ?", String.class,
                memberSession.journey().id()));
    }

    @Test
    void storefrontSuppressesAsyncEventsFromPreviousMemberJourney() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository storefront = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var device = storefront.provisionDevice("async-guard-" + suffix, "测试门店", UUID.randomUUID().toString(),
                "kiosk-1", "测试屏幕", "f".repeat(56) + suffix, now);
        var member = storefront.createMember(device, UUID.randomUUID().toString(), "guard-" + suffix,
                "guard-" + suffix, "test-password-hash", "会员", now);
        String sessionKey = "g".repeat(56) + suffix;
        storefront.startMember(device, member, sessionKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), now, now.plusSeconds(3600), now.plusSeconds(3600));
        Instant nextJourneyStart = now.plusSeconds(10);
        var next = storefront.startNextMemberJourney(sessionKey, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), nextJourneyStart, nextJourneyStart.plusSeconds(3600)).orElseThrow();

        String oldTask = "old-task-" + suffix;
        String currentTask = "current-task-" + suffix;
        insertAsyncTask(oldTask, member.scopedUserId(), now.plusSeconds(5));
        insertAsyncTask(currentTask, member.scopedUserId(), nextJourneyStart.plusSeconds(1));

        StorefrontAsyncResultGuard guard = new StorefrontAsyncResultGuard(jdbc);
        assertFalse(guard.allow(member.scopedUserId(), oldTask));
        assertTrue(guard.allow(member.scopedUserId(), currentTask));
        assertFalse(guard.allow(member.scopedUserId(), "missing-task-" + suffix));
        assertTrue(guard.allow("non-storefront-user", oldTask));
        assertEquals(next.id(), jdbc.queryForObject("""
                SELECT id FROM storefront_journeys
                 WHERE scoped_user_id = ? AND ended_at IS NULL ORDER BY started_at DESC LIMIT 1
                """, String.class, member.scopedUserId()));
    }

    private void insertAsyncTask(String taskId, String userId, Instant startedAt) {
        jdbc.update("""
                INSERT INTO async_tasks(task_id, external_user_id, task_type, status, started_at, retry_prompt)
                VALUES (?, ?, 'IMAGE', 'RUNNING', ?, '')
                """, taskId, userId, Timestamp.from(startedAt));
    }

    @Test
    void storefrontSessionRequiresItsActivatedDeviceAndSurvivesMemberConversationChanges() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository repository = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tokenA = "device-A-" + UUID.randomUUID();
        String tokenB = "device-B-" + UUID.randomUUID();
        String storeCode = "store-" + suffix;
        repository.provisionDevice(storeCode, "门店", UUID.randomUUID().toString(), "screen-A", "屏幕 A",
                StorefrontIdentityService.hash(tokenA), Instant.now());
        repository.provisionDevice(storeCode, "门店", UUID.randomUUID().toString(), "screen-B", "屏幕 B",
                StorefrontIdentityService.hash(tokenB), Instant.now());
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("storefrontIdentityRepository", repository);
        StorefrontIdentityService identities = new StorefrontIdentityService(
                beans.getBeanProvider(StorefrontIdentityRepository.class), new StorefrontProperties(),
                new BCryptPasswordEncoder());
        var registered = identities.register(tokenA, "member-" + suffix,
                "a-test-password-123", "会员 A");
        assertTrue(identities.current(registered.rawSessionToken(), tokenA).isPresent());
        assertTrue(identities.current(registered.rawSessionToken(), tokenB).isEmpty());
        String firstJourney = registered.session().journeyId();
        var next = identities.startNewJourney(registered.rawSessionToken(), tokenA);
        assertTrue(!firstJourney.equals(next.id()));
        assertEquals(registered.session().scopedUserId(), next.scopedUserId());
        assertEquals(next.id(), identities.current(registered.rawSessionToken(), tokenA)
                .orElseThrow().journeyId());
        var relogged = identities.login(tokenB, "member-" + suffix, "a-test-password-123");
        assertTrue(identities.current(registered.rawSessionToken(), tokenA).isEmpty());
        assertTrue(identities.current(relogged.rawSessionToken(), tokenB).isPresent());
        identities.logout(relogged.rawSessionToken(), tokenB);
        assertTrue(identities.current(relogged.rawSessionToken(), tokenB).isEmpty());
    }

    @Test
    void storefrontActivitySlidesBothDeadlinesAndNeverRevivesExpiredOrForeignJourneys() {
        var repository = new JdbcStorefrontIdentityRepository(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String deviceId=UUID.randomUUID().toString(), hash=UUID.randomUUID().toString(), journey=UUID.randomUUID().toString();
        var device=repository.provisionDevice("activity-"+UUID.randomUUID(),"活动测试",deviceId,"screen","屏幕",UUID.randomUUID().toString(),now);
        repository.startGuest(device,hash,UUID.randomUUID().toString(),UUID.randomUUID().toString(),journey,
                "activity-"+UUID.randomUUID(),now,now.plusSeconds(1800),now.plusSeconds(2700));
        assertFalse(repository.touchActivity(hash,"another",now,now.plusSeconds(4200),now.plusSeconds(4800)));
        assertTrue(repository.touchActivity(hash,journey,now.plusSeconds(1200),now.plusSeconds(4200),now.plusSeconds(4800)));
        assertTrue(repository.activeSession(hash,now.plusSeconds(3000)).orElseThrow().journey().active(now.plusSeconds(3000)));
        assertTrue(repository.touchActivity(hash,journey,now.plusSeconds(1201),now.plusSeconds(2000),now.plusSeconds(2200)));
        assertEquals(now.plusSeconds(4200),repository.activeSession(hash,now.plusSeconds(3000)).orElseThrow().expiresAt());
        assertFalse(repository.expireIdle(hash,deviceId,journey,now.plusSeconds(1300)));
        assertFalse(repository.expireIdle(hash,"another-device",journey,now.plusSeconds(5000)));
        assertTrue(repository.expireIdle(hash,deviceId,journey,now.plusSeconds(5000)));
        assertTrue(repository.activeSession(hash,now.plusSeconds(5000)).isEmpty());
        assertFalse(repository.touchActivity(hash,journey,now.plusSeconds(5001),now.plusSeconds(9000),now.plusSeconds(9000)));
        assertEquals("IDLE_TIMEOUT",jdbc.queryForObject("SELECT end_reason FROM storefront_journeys WHERE id=?",String.class,journey));
    }

    @Test
    void storefrontPreferenceDeletionIsScopedToTheMember() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcStorefrontIdentityRepository storefront = new JdbcStorefrontIdentityRepository(jdbc, transactions);
        var device = storefront.provisionDevice("prefs-" + UUID.randomUUID().toString().substring(0, 8),
                "偏好测试门店", UUID.randomUUID().toString(), "prefs-screen", "屏幕",
                StorefrontIdentityService.hash(UUID.randomUUID().toString()), Instant.now());
        var first = storefront.createMember(device, UUID.randomUUID().toString(),
                "first-" + UUID.randomUUID(), "first-" + UUID.randomUUID(), "hash", "第一位", Instant.now());
        var second = storefront.createMember(device, UUID.randomUUID().toString(),
                "second-" + UUID.randomUUID(), "second-" + UUID.randomUUID(), "hash", "第二位", Instant.now());
        FashionUserScopeResolver scopes = new FashionUserScopeResolver(jdbc, transactions);
        JdbcFashionCoreRepository fashion = new JdbcFashionCoreRepository(jdbc, transactions, scopes,
                new ObjectMapper());
        var preference = new FashionPreferenceUpdate("COLOR", "BLUE", "POSITIVE",
                new java.math.BigDecimal("50"), new java.math.BigDecimal("1"), "USER_DECLARED", "测试偏好");
        fashion.upsertPreference(first.scopedUserId(), preference);
        fashion.upsertPreference(second.scopedUserId(), preference);
        assertTrue(fashion.deletePreference(first.scopedUserId(), "COLOR", "BLUE", "POSITIVE"));
        assertTrue(fashion.preferences(first.scopedUserId()).isEmpty());
        assertEquals(1, fashion.preferences(second.scopedUserId()).size());
    }

    @Test
    void persistsAndRefreshesOpaqueLocalChatGuestSessions() {
        JdbcLocalChatSessionStore sessions = new JdbcLocalChatSessionStore(jdbc);
        String suffix = UUID.randomUUID().toString();
        String keyHash;
        try {
            keyHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(suffix.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException impossible) {
            throw new AssertionError(impossible);
        }
        String userId = "local-web-session-test:" + suffix;
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant originalExpiry = now.plus(Duration.ofHours(6));
        sessions.create(keyHash, userId, now, originalExpiry);
        try {
            assertEquals(userId, sessions.active(keyHash, now).orElseThrow().scopedUserId());
            Instant touchedAt = now.plus(Duration.ofHours(1));
            Instant extendedExpiry = touchedAt.plus(Duration.ofHours(6));
            assertTrue(sessions.touch(keyHash, touchedAt, extendedExpiry));
            assertTrue(sessions.active(keyHash, touchedAt).orElseThrow().expiresAt().isAfter(originalExpiry));
            assertTrue(sessions.active(keyHash, extendedExpiry.plusSeconds(1)).isEmpty());
        } finally {
            jdbc.update("DELETE FROM local_chat_sessions WHERE session_key_hash = ?", keyHash);
        }
    }

    @Test
    void persistsReplayableLocalChatEventsAndSuppressesDuplicateCompletion() {
        JdbcLocalChatEventRepository repository = new JdbcLocalChatEventRepository(jdbc);
        LocalChatEventStore events = new LocalChatEventStore(repository);
        String userId = "local-web:events:" + UUID.randomUUID();
        Instant createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);

        LocalChatEventStore.LocalChatEvent first = repository.append(userId, "task-1:IMAGE:img_1:v1",
                "IMAGE", "task-1", "试穿图已完成", "img_1", 1, createdAt);
        LocalChatEventStore.LocalChatEvent duplicate = repository.append(userId, "task-1:IMAGE:img_1:v1",
                "IMAGE", "task-1", "试穿图已完成", "img_1", 1, createdAt.plusSeconds(1));

        assertEquals(first.id(), duplicate.id());
        assertEquals(1, repository.after(userId, 0).size());
        assertEquals("img_1", repository.after(userId, first.id() - 1).getFirst().assetId());
        assertTrue(repository.after(userId + "-other", 0).isEmpty());
        events.clear(userId);
        assertTrue(repository.after(userId, 0).isEmpty());
    }

    @Test
    void persistsTemporaryGarmentSessionSnapshotsInMySql() throws Exception {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        FashionUserScopeResolver scopes = new FashionUserScopeResolver(jdbc, transactions);
        JdbcTemporaryGarmentSessionPersistence sessions =
                new JdbcTemporaryGarmentSessionPersistence(jdbc, transactions, scopes);
        String userId = "temporary-session-test-" + UUID.randomUUID();
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(30))
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        TemporaryGarmentSessionPersistence.Snapshot snapshot = new TemporaryGarmentSessionPersistence.Snapshot(
                "{\"references\":[],\"analyses\":[],\"pendingChoice\":null,"
                        + "\"selectedReference\":null,\"externalCandidateSession\":null,"
                        + "\"selectedExternalCandidate\":null}",
                UUID.randomUUID().toString(), "SELECTED", "temporary-anchor", "uploaded-image-v3", 3,
                "[\"DATASET-2\",\"DATASET-1\"]", "{\"candidateCode\":\"DATASET-2\"}", expiresAt);

        sessions.save(userId, snapshot);

        TemporaryGarmentSessionPersistence.Snapshot restored = sessions.load(userId, Instant.now()).orElseThrow();
        ObjectMapper json = new ObjectMapper();
        assertEquals(snapshot.sessionId(), restored.sessionId());
        assertEquals(snapshot.state(), restored.state());
        assertEquals(snapshot.anchorReferenceId(), restored.anchorReferenceId());
        assertEquals(snapshot.anchorAssetId(), restored.anchorAssetId());
        assertEquals(snapshot.anchorVersion(), restored.anchorVersion());
        assertEquals(json.readTree(snapshot.payloadJson()), json.readTree(restored.payloadJson()));
        assertEquals(json.readTree(snapshot.candidateOrderJson()), json.readTree(restored.candidateOrderJson()));
        assertEquals(json.readTree(snapshot.selectedCandidateJson()), json.readTree(restored.selectedCandidateJson()));
        assertEquals(snapshot.expiresAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS), restored.expiresAt());
        assertTrue(sessions.load(userId + "-other", Instant.now()).isEmpty());
        sessions.delete(userId);
        assertTrue(sessions.load(userId, Instant.now()).isEmpty());
    }

    @Test
    void persistsTemporaryCutoutForLocalWebVisitorWithoutManagedBotInstance() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        FashionUserScopeResolver scopes = new FashionUserScopeResolver(jdbc, transactions);
        JdbcTemporaryGarmentCutoutAssetPersistence assets =
                new JdbcTemporaryGarmentCutoutAssetPersistence(jdbc, scopes);
        String suffix = UUID.randomUUID().toString();
        String userId = "local-web:" + suffix;
        String referenceId = "ref-" + suffix;
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(30))
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        TemporaryGarmentCutoutAssetPersistence.Asset asset =
                new TemporaryGarmentCutoutAssetPersistence.Asset(0, referenceId, "uploaded-image", 1,
                        "a".repeat(64), "temporary-cutout:owner", "prepared-image", 1, expiresAt);

        try {
            assets.save(userId, asset);
            Long appUserId = jdbc.queryForObject(
                    "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, userId);
            assertNull(jdbc.queryForObject(
                    "SELECT instance_id FROM temporary_garment_cutout_assets WHERE app_user_id = ? AND reference_id = ?",
                    String.class, appUserId, referenceId));
            assertEquals("prepared-image", assets.find(userId, referenceId, "uploaded-image", 1,
                    "a".repeat(64), Instant.now()).orElseThrow().resultAssetId());
        } finally {
            Long appUserId = jdbc.queryForObject(
                    "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, userId);
            if (appUserId != null) {
                jdbc.update("DELETE FROM temporary_garment_cutout_assets WHERE app_user_id = ? AND reference_id = ?",
                        appUserId, referenceId);
            }
            jdbc.update("DELETE FROM app_users WHERE external_user_id = ?", userId);
        }
    }

    @Test
    void durableInboxDeduplicatesAndClaimsOneUserInOrder() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "test-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        WeixinMessage first = inbound(101L, "wechat-user");
        WeixinMessage second = inbound(102L, "wechat-user");

        JdbcILinkInboxStore.Accepted stored = inbox.accept(instance, user, first);
        assertTrue(stored.inserted());
        assertEquals(stored.id(), inbox.accept(instance, user, first).id());
        assertTrue(!inbox.accept(instance, user, first).inserted());
        inbox.accept(instance, user, second);

        List<JdbcILinkInboxStore.Claimed> firstClaim = inbox.claimDue(
                instance, "worker-1", Instant.now(), Duration.ofMinutes(1), 10);
        assertEquals(1, firstClaim.size());
        assertEquals(101L, firstClaim.getFirst().message().messageId());
        assertTrue(inbox.complete(firstClaim.getFirst().id(), "worker-1", "ACCEPTED"));
        List<JdbcILinkInboxStore.Claimed> secondClaim = inbox.claimDue(
                instance, "worker-2", Instant.now(), Duration.ofMinutes(1), 10);
        assertEquals(1, secondClaim.size());
        assertEquals(102L, secondClaim.getFirst().message().messageId());
    }

    @Test
    void recentExactTextRetryIsRecognizedOnlyAfterDelivery(@TempDir Path tempDir) {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new LocalImageAssetStore(tempDir.resolve("images")),
                new LocalDocumentAssetStore(tempDir.resolve("documents")));
        String instance = "repeat-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        inbox.accept(instance, user, inboundText(111L, "wechat-user", "帮我找裤子"));
        var first = inbox.claimDue(instance, "repeat-worker-1", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        outbox.persistReply(first.id(), user, new ILinkReply.Text("候选已发送"));
        var part = outbox.claimNext(first.id(), "repeat-worker-1", Instant.now()).orElseThrow();
        assertTrue(outbox.finish(part, "repeat-worker-1", "PLATFORM_ACCEPTED", null));
        assertTrue(inbox.complete(first.id(), "repeat-worker-1", "ACCEPTED"));

        inbox.accept(instance, user, inboundText(112L, "wechat-user", "帮我找裤子"));
        var retry = inbox.claimDue(instance, "repeat-worker-2", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        assertEquals("PLATFORM_ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_outbox_parts WHERE inbox_id = ? AND part_type = 'TEXT'",
                String.class, first.id()));
        assertEquals("ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, first.id()));
        assertEquals("帮我找裤子", retry.message().itemList().getFirst().textItem().text());
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM ilink_inbox prior JOIN ilink_inbox current
                    ON current.instance_id = prior.instance_id AND current.scoped_user_id = prior.scoped_user_id
                WHERE current.id = ? AND prior.id < current.id AND prior.status = 'ACCEPTED'
                    AND prior.batch_parent_id IS NULL
                    AND prior.completed_at >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL ? SECOND)
                    AND EXISTS (SELECT 1 FROM ilink_outbox_parts part
                        WHERE part.inbox_id = prior.id AND part.status = 'PLATFORM_ACCEPTED')
                """, Integer.class, retry.id(), 90));
        assertTrue(inbox.recentlyDeliveredExactText(retry, Duration.ofSeconds(90)));

        inbox.accept(instance, user, inboundText(113L, "wechat-user", "帮我找白裤子"));
        assertTrue(inbox.complete(retry.id(), "repeat-worker-2", "ACCEPTED"));
        var changed = inbox.claimDue(instance, "repeat-worker-3", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        assertTrue(!inbox.recentlyDeliveredExactText(changed, Duration.ofSeconds(90)));
    }

    @Test
    void expiredRunningInboxIsQuarantinedAsUnknownInsteadOfReplayingBusinessWork() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "expired-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        var accepted = inbox.accept(instance, user, inbound(201L, "wechat-user"));
        inbox.accept(instance, user, inbound(202L, "wechat-user"));
        var claimed = inbox.claimDue(instance, "worker-old", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        assertEquals(accepted.id(), claimed.id());
        jdbc.update("UPDATE ilink_inbox SET lease_until = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), claimed.id());

        var next = inbox.claimDue(instance, "worker-new", Instant.now(), Duration.ofMinutes(1), 10);
        assertEquals(1, next.size());
        assertEquals(202L, next.getFirst().message().messageId());
        assertEquals("UNKNOWN", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, claimed.id()));
    }

    @Test
    void durableOutboxPersistsAndCompletesEachReplyPartIndependently(@TempDir Path tempDir) {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "outbox-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        var accepted = inbox.accept(instance, user, inbound(301L, "wechat-user"));
        var claimed = inbox.claimDue(instance, "outbox-worker", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new LocalImageAssetStore(tempDir.resolve("images")),
                new LocalDocumentAssetStore(tempDir.resolve("documents")));

        byte[] firstImage = new byte[]{1, 2, 3};
        byte[] secondImage = new byte[]{4, 5, 6};
        outbox.persistReply(accepted.id(), user, new ILinkReply.ImageBatch(
                List.of(firstImage, secondImage), "准备发送图片"));

        var text = outbox.claimNext(accepted.id(), "outbox-worker", Instant.now()).orElseThrow();
        assertEquals("TEXT", text.type());
        assertTrue(outbox.finish(text, "outbox-worker", "PLATFORM_ACCEPTED", null));
        var first = outbox.claimNext(accepted.id(), "outbox-worker", Instant.now()).orElseThrow();
        assertEquals("IMAGE", first.type());
        assertTrue(Arrays.equals(firstImage, outbox.readAttachment(first, user)));
        assertTrue(outbox.finish(first, "outbox-worker", "PLATFORM_ACCEPTED", null));
        var second = outbox.claimNext(accepted.id(), "outbox-worker", Instant.now()).orElseThrow();
        assertEquals("IMAGE", second.type());
        assertTrue(outbox.finish(second, "outbox-worker", "UNKNOWN", "transport-timeout"));

        assertEquals("READY_TO_SEND", outbox.finalStatus(accepted.id()));
        var failureNotice = outbox.claimNext(accepted.id(), "outbox-worker", Instant.now()).orElseThrow();
        assertEquals("IMAGE_FAILURE_NOTICE", failureNotice.type());
        assertTrue(outbox.finish(failureNotice, "outbox-worker", "SKIPPED", null));
        assertEquals("UNKNOWN", outbox.finalStatus(accepted.id()));
        assertEquals("PLATFORM_ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_outbox_parts WHERE part_id = ?", String.class, text.partId()));
        assertEquals("PLATFORM_ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_outbox_parts WHERE part_id = ?", String.class, first.partId()));
        assertEquals("PLATFORM_ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_send_attempts WHERE part_id = ?", String.class, first.partId()));
        assertEquals("UNKNOWN", jdbc.queryForObject(
                "SELECT status FROM ilink_outbox_parts WHERE part_id = ?", String.class, second.partId()));
    }

    @Test
    void expiredInboxWithPersistedOutboxResumesSendingInsteadOfRebuildingTheAgentTurn(@TempDir Path tempDir) {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "outbox-resume-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        var accepted = inbox.accept(instance, user, inbound(401L, "wechat-user"));
        var processing = inbox.claimDue(instance, "worker-before-restart", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new LocalImageAssetStore(tempDir.resolve("images")),
                new LocalDocumentAssetStore(tempDir.resolve("documents")));
        outbox.persistReply(accepted.id(), user, new ILinkReply.Text("已保存的回复"));
        jdbc.update("UPDATE ilink_inbox SET lease_until = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), processing.id());

        var resumed = inbox.claimDue(instance, "worker-after-restart", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        assertEquals(accepted.id(), resumed.id());
        var pendingPart = outbox.claimNext(resumed.id(), resumed.leaseOwner(), Instant.now()).orElseThrow();
        assertEquals("已保存的回复", pendingPart.content());
        assertEquals("SENDING", pendingPart.status());
    }

    @Test
    void refusesToSendAReplyWithAnExpiredContextToken(@TempDir Path tempDir) {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "outbox-expired-context-" + UUID.randomUUID();
        String user = "managed:" + instance + ":wechat-user";
        var accepted = inbox.accept(instance, user, inbound(501L, "wechat-user"));
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new LocalImageAssetStore(tempDir.resolve("images")),
                new LocalDocumentAssetStore(tempDir.resolve("documents")));
        outbox.persistReply(accepted.id(), user, new ILinkReply.Text("不能使用过期上下文发送"),
                Instant.now().minus(Duration.ofHours(2)));

        assertTrue(outbox.claimNext(accepted.id(), "sender", Instant.now()).isEmpty());
        assertEquals("FAILED", outbox.finalStatus(accepted.id()));
        assertEquals("CONTEXT_EXPIRED", jdbc.queryForObject(
                "SELECT failure_code FROM ilink_outbox_parts WHERE inbox_id = ?", String.class, accepted.id()));
    }

    @Test
    void durableInboxReclaimsWaitingImageAfterItsRetryDelay() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "waiting-image-" + UUID.randomUUID();
        var accepted = inbox.accept(instance, "managed:" + instance + ":image-user",
                inbound(550L, "image-user"));
        Instant firstClaimedAt = Instant.now();
        var firstClaim = inbox.claimDue(instance, "image-worker-1", firstClaimedAt,
                Duration.ofMinutes(1), 10).getFirst();

        assertTrue(inbox.complete(accepted.id(), firstClaim.leaseOwner(), "WAITING_IMAGE"));
        assertEquals("WAITING_IMAGE", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, accepted.id()));

        var resumed = inbox.claimDue(instance, "image-worker-2", Instant.now().plusSeconds(31),
                Duration.ofMinutes(1), 10);
        assertEquals(1, resumed.size());
        assertEquals(accepted.id(), resumed.getFirst().id());
        assertEquals(2, resumed.getFirst().attempt());
    }

    @Test
    void durableInboxBatchesAdjacentTextAndCompletesEverySourceMessage() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "text-batch-" + UUID.randomUUID();
        String user = "managed:" + instance + ":batch-user";
        var first = inbox.accept(instance, user, inboundText(580L, "batch-user", "蓝色"));
        var second = inbox.accept(instance, user, inboundText(581L, "batch-user", "上衣"));
        var claimed = inbox.claimDue(instance, "batch-worker", Instant.now(), Duration.ofMinutes(1), 10).getFirst();

        var batch = inbox.collectTextBatch(claimed, Duration.ofMillis(10), Duration.ofSeconds(3));
        assertEquals(first.id(), batch.id());
        assertEquals("BATCHED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, second.id()));
        assertEquals(List.of("蓝色", "上衣"), batch.message().itemList().stream()
                .map(item -> item.textItem().text()).toList());

        assertTrue(inbox.complete(first.id(), batch.leaseOwner(), "ACCEPTED"));
        assertEquals("ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, second.id()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ilink_inbox WHERE batch_parent_id = ?", Integer.class, first.id()));
    }

    @Test
    void imageReplyWaitsForAdjacentTextAndSendsOneCombinedTurn() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "image-follow-up-" + UUID.randomUUID();
        String user = "managed:" + instance + ":image-user";
        var image = inbox.accept(instance, user, inboundImage(582L, "image-user"));
        var claimed = inbox.claimDue(instance, "image-worker", Instant.now(), Duration.ofMinutes(1), 10).getFirst();
        var text = inbox.accept(instance, user, inboundText(583L, "image-user", "帮我找配套裤子"));
        // Vision may take longer than the coalescing window; the text still arrived before reply.
        jdbc.update("UPDATE ilink_inbox SET received_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(30)), image.id());

        var combined = inbox.collectImageFollowUp(claimed, Duration.ofMillis(10), Duration.ofSeconds(2));

        assertEquals(image.id(), combined.id());
        assertEquals(2, combined.message().itemList().size());
        assertEquals(ProtocolValues.ITEM_TYPE_IMAGE, combined.message().itemList().get(0).type());
        assertEquals("帮我找配套裤子", combined.message().itemList().get(1).textItem().text());
        assertEquals("context-token-583", combined.message().contextToken());
        assertEquals("BATCHED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, text.id()));
        assertTrue(inbox.complete(image.id(), claimed.leaseOwner(), "ACCEPTED"));
        assertEquals("ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, text.id()));
        assertTrue(inbox.claimDue(instance, "image-worker-2", Instant.now(), Duration.ofMinutes(1), 10).isEmpty());
    }

    @Test
    void textDeliveredBeforeItsImageIsProcessedAsOneDurableTurn() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        String instance = "text-first-image-" + UUID.randomUUID();
        String user = "managed:" + instance + ":reverse-user";
        var text = inbox.accept(instance, user, inboundText(584L, "reverse-user", "用这条裤子找上衣"));
        var image = inbox.accept(instance, user, inboundImage(585L, "reverse-user"));
        var claimed = inbox.claimDue(instance, "reverse-worker", Instant.now(), Duration.ofMinutes(1), 10)
                .getFirst();

        var combined = inbox.collectTextBatch(claimed, Duration.ofMillis(10), Duration.ofSeconds(3));

        assertEquals(text.id(), combined.id());
        assertEquals(2, combined.message().itemList().size());
        assertEquals("用这条裤子找上衣", combined.message().itemList().get(0).textItem().text());
        assertEquals(ProtocolValues.ITEM_TYPE_IMAGE, combined.message().itemList().get(1).type());
        assertEquals("context-token-585", combined.message().contextToken());
        assertEquals("BATCHED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, image.id()));
        assertTrue(inbox.complete(text.id(), claimed.leaseOwner(), "ACCEPTED"));
        assertEquals("ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM ilink_inbox WHERE id = ?", String.class, image.id()));
    }

    @Test
    void operationCheckpointReconcilesExpiredRunFromItsDurableOutbox() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new com.example.ykdsummer.ai.service.LocalImageAssetStore(
                        Path.of("target", "operation-checkpoint-images", UUID.randomUUID().toString())),
                new com.example.ykdsummer.bot.file.LocalDocumentAssetStore(
                        Path.of("target", "operation-checkpoint-documents", UUID.randomUUID().toString())));
        JdbcILinkOperationStore operations = new JdbcILinkOperationStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        String instance = "operation-checkpoint-" + UUID.randomUUID();
        String user = "managed:" + instance + ":operation-user";
        var accepted = inbox.accept(instance, user, inbound(560L, "operation-user"));
        var claim = inbox.claimDue(instance, "operation-worker", Instant.now(), Duration.ofMinutes(1), 10)
                .getFirst();
        operations.start(accepted.id(), claim.leaseOwner(), Instant.now());
        outbox.persistReply(accepted.id(), user, new ILinkReply.Text("回复已持久化"));
        String operationId = "ilink-inbox-" + accepted.id();
        jdbc.update("UPDATE agent_operations SET lease_until = ? WHERE operation_id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), operationId);

        assertEquals(1, operations.reconcileExpired(Instant.now()));
        assertEquals("READY_TO_SEND", jdbc.queryForObject(
                "SELECT status FROM agent_operations WHERE operation_id = ?", String.class, operationId));
        assertEquals("", jdbc.queryForObject(
                "SELECT COALESCE(failure_code, '') FROM agent_operations WHERE operation_id = ?",
                String.class, operationId));
    }

    @Test
    void outboxRetentionDeletesOldAcceptedBinaryButKeepsDeliveryAudit(@TempDir Path tempDir) {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir.resolve("images"));
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), images,
                new LocalDocumentAssetStore(tempDir.resolve("documents")));
        String instance = "outbox-retention-" + UUID.randomUUID();
        String user = "managed:" + instance + ":retention-user";
        var accepted = inbox.accept(instance, user, inbound(570L, "retention-user"));
        var inboxClaim = inbox.claimDue(instance, "retention-worker", Instant.now(), Duration.ofMinutes(1), 10)
                .getFirst();
        outbox.persistReply(accepted.id(), user, new ILinkReply.Image(new byte[]{1, 3, 5, 7}));
        var part = outbox.claimNext(accepted.id(), "retention-worker", Instant.now(), "context-token").orElseThrow();
        assertTrue(outbox.finish(part, "retention-worker", "PLATFORM_ACCEPTED", null));
        assertTrue(inbox.complete(accepted.id(), inboxClaim.leaseOwner(), "ACCEPTED"));
        jdbc.update("UPDATE ilink_outbox_parts SET created_at = ? WHERE part_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(31))), part.partId());

        JdbcILinkOutboxRetentionService retention = new JdbcILinkOutboxRetentionService(
                jdbc, images, new LocalDocumentAssetStore(tempDir.resolve("documents")), Duration.ofDays(30));
        assertEquals(1, retention.cleanupExpired(Instant.now(), 100));

        assertTrue(images.find("ilink-outbox:" + accepted.id(), part.assetId(), part.assetVersion()).isEmpty());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ilink_outbox_parts WHERE part_id = ? AND binary_deleted_at IS NOT NULL",
                Integer.class, part.partId()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ilink_send_attempts WHERE part_id = ? AND status = 'PLATFORM_ACCEPTED'",
                Integer.class, part.partId()));
    }

    @Test
    void operationalMonitorPublishesDurableBacklogAndUnknownCounts() {
        JdbcILinkInboxStore inbox = new JdbcILinkInboxStore(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new ObjectMapper());
        double unknownBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ilink_inbox WHERE status = 'UNKNOWN'", Integer.class);
        double backlogBefore = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ilink_inbox
                WHERE status IN ('RECEIVED', 'RUNNING', 'READY_TO_SEND', 'WAITING_IMAGE')
                """, Integer.class);
        double pendingOutboxBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ilink_outbox_parts WHERE status IN ('PENDING', 'SENDING')", Integer.class);
        String instance = "outbox-monitor-" + UUID.randomUUID();
        var unknownMessage = inbox.accept(instance, "managed:" + instance + ":unknown-user",
                inbound(601L, "unknown-user"));
        var unknownClaim = inbox.claimDue(instance, "monitor-worker", Instant.now(), Duration.ofMinutes(1), 10)
                .getFirst();
        assertTrue(inbox.complete(unknownMessage.id(), unknownClaim.leaseOwner(), "UNKNOWN"));

        String pendingUser = "managed:" + instance + ":pending-user";
        var pendingMessage = inbox.accept(instance, pendingUser, inbound(602L, "pending-user"));
        JdbcILinkOutboxService outbox = new JdbcILinkOutboxService(jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new LocalImageAssetStore(Path.of("target", "monitor-images", UUID.randomUUID().toString())),
                new LocalDocumentAssetStore(Path.of("target", "monitor-documents", UUID.randomUUID().toString())));
        outbox.persistReply(pendingMessage.id(), pendingUser, new ILinkReply.Text("pending"));

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        JdbcILinkOperationalMonitor monitor = new JdbcILinkOperationalMonitor(jdbc, meters, 1, Duration.ofSeconds(1));
        monitor.observe();

        assertEquals(unknownBefore + 1.0, meters.get("ilink.inbox.unknown").gauge().value());
        assertEquals(pendingOutboxBefore + 1.0, meters.get("ilink.outbox.pending").gauge().value());
        assertEquals(backlogBefore + 1.0, meters.get("ilink.inbox.backlog").gauge().value());
    }

    private static WeixinMessage inbound(long messageId, String userId) {
        return new WeixinMessage(null, messageId, userId, "bot", null, System.currentTimeMillis(),
                null, null, null, null, 1, null, List.of(), "context-token");
    }

    private static WeixinMessage inboundText(long messageId, String userId, String text) {
        MessageItem item = new MessageItem(ProtocolValues.ITEM_TYPE_TEXT, null, null, true, null, null,
                new TextItem(text), null, null, null, null);
        return new WeixinMessage(null, messageId, userId, "bot", null, System.currentTimeMillis(),
                null, null, null, null, 1, null, List.of(item), "context-token-" + messageId);
    }

    private static WeixinMessage inboundImage(long messageId, String userId) {
        MessageItem item = new MessageItem(ProtocolValues.ITEM_TYPE_IMAGE, null, null, true, null, null,
                null, new ImageItem(null, null, null, null, null, null, null, null, null), null, null, null);
        return new WeixinMessage(null, messageId, userId, "bot", null, System.currentTimeMillis(),
                null, null, null, null, 1, null, List.of(item), "context-token-" + messageId);
    }

    @Test
    void persistsAndExpiresOnlyTheRegisteredTemporaryImageVersion() {
        String userId = "temporary-buffer-test-" + UUID.randomUUID();
        String assetId = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        var image = new com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage(
                assetId, 1, Path.of("temporary-buffer-test.png"), "temporary test", "",
                Instant.now(), "image/png", "uploaded", "");
        JdbcImageAssetMetadataStore metadata = new JdbcImageAssetMetadataStore(jdbc);

        metadata.record(userId, image, "local");
        metadata.markTemporary(userId, image, Instant.now().minusSeconds(5));

        List<ImageAssetMetadataStore.TemporaryImage> expired =
                metadata.expiredTemporary(Instant.now(), 10);
        assertTrue(expired.stream().anyMatch(value -> value.userId().equals(userId)
                && value.assetId().equals(assetId) && value.version() == 1));
        assertTrue(metadata.deleteUnreferencedVersion(userId, assetId, 1));
        metadata.forgetTemporary(userId, assetId, 1);

        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM asset_versions
                WHERE external_user_id = ? AND asset_id = ? AND version = 1
                """, Integer.class, userId, assetId));
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM temporary_image_buffer_assets
                WHERE external_user_id = ? AND asset_id = ? AND version = 1
                """, Integer.class, userId, assetId));
    }

    @Test
    void preservesTemporaryImageVersionsReferencedByFormalPersonTemplates() {
        String userId = "temporary-buffer-reference-test-" + UUID.randomUUID();
        String assetId = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String templateId = UUID.randomUUID().toString();
        var image = new com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage(
                assetId, 1, Path.of("wardrobe-person-template.png"), "formal template", "",
                Instant.now(), "image/png", "uploaded", "");
        JdbcImageAssetMetadataStore metadata = new JdbcImageAssetMetadataStore(jdbc);
        Long appUserId = null;
        try {
            jdbc.update("INSERT INTO app_users(external_user_id) VALUES (?)", userId);
            appUserId = jdbc.queryForObject(
                    "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, userId);
            metadata.record(userId, image, "local");
            Long assetVersionId = jdbc.queryForObject("""
                    SELECT id FROM asset_versions
                    WHERE external_user_id = ? AND asset_id = ? AND version = 1
                    """, Long.class, userId, assetId);
            jdbc.update("""
                    INSERT INTO fashion_person_templates
                        (id, app_user_id, source_asset_version_id, template_status)
                    VALUES (?, ?, ?, 'READY')
                    """, templateId, appUserId, assetVersionId);

            assertTrue(!metadata.deleteUnreferencedVersion(userId, assetId, 1));
            assertEquals(1, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM asset_versions
                    WHERE external_user_id = ? AND asset_id = ? AND version = 1
                    """, Integer.class, userId, assetId));
        } finally {
            jdbc.update("DELETE FROM fashion_person_templates WHERE id = ?", templateId);
            jdbc.update("DELETE FROM asset_versions WHERE external_user_id = ? AND asset_id = ?", userId, assetId);
            jdbc.update("DELETE FROM app_users WHERE external_user_id = ?", userId);
        }
    }

    @Test
    void keepsTemporaryCutoutTasksOwnedByTheirCandidateLifecycle() {
        String deleteRule = jdbc.queryForObject("""
                SELECT delete_rule
                FROM information_schema.referential_constraints
                WHERE constraint_schema = DATABASE()
                  AND constraint_name = 'fk_fashion_cutout_candidate'
                """, String.class);

        assertTrue("CASCADE".equalsIgnoreCase(deleteRule),
                () -> "candidate deletion must cascade temporary cutout tasks, but was " + deleteRule);
    }

    @Test
    void retrievesOnlySuccessfulImageBackedTryOnsWithinOwnerAndDateRange() {
        FashionHistoryRepository history = new JdbcFashionHistoryRepository(jdbc);
        String owner = "history-test-" + UUID.randomUUID();
        String otherOwner = "history-other-" + UUID.randomUUID();
        String failedTaskId = UUID.randomUUID().toString();
        String oldTaskId = UUID.randomUUID().toString();
        String wardrobeTaskId = UUID.randomUUID().toString();
        String personTemplateId = UUID.randomUUID().toString();
        String wardrobeAsset = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String resultAsset = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String otherResultAsset = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String failedResultAsset = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String oldResultAsset = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Instant from = Instant.parse("2026-09-20T00:00:00Z");
        Instant to = Instant.parse("2026-09-22T00:00:00Z");

        try {
            jdbc.update("INSERT INTO app_users(external_user_id) VALUES (?), (?)", owner, otherOwner);
            Long ownerId = jdbc.queryForObject(
                    "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, owner);
            Long otherOwnerId = jdbc.queryForObject(
                    "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, otherOwner);
            long wardrobeAssetVersion = insertHistoryImage(owner, wardrobeAsset, "黑色长裤", from.plusSeconds(60));
            long resultAssetVersion = insertHistoryImage(owner, resultAsset, "换装成品", from.plusSeconds(60));
            insertHistoryImage(otherOwner, otherResultAsset, "别的用户黑色裤子", from.plusSeconds(120));
            insertHistoryImage(owner, failedResultAsset, "失败任务的图", from.plusSeconds(180));
            insertHistoryImage(owner, oldResultAsset, "范围之前的图", from.minusSeconds(1));

            jdbc.update("""
                    INSERT INTO async_tasks(task_id, external_user_id, task_type, status, started_at,
                        finished_at, retry_prompt, result_asset_id, result_version)
                    VALUES (?, ?, 'MULTI_REVISION', 'SUCCEEDED', ?, ?, ?, ?, 1),
                           (?, ?, 'MULTI_REVISION', 'FAILED', ?, ?, ?, ?, 1),
                           (?, ?, 'MULTI_REVISION', 'SUCCEEDED', ?, ?, ?, ?, 1),
                           (?, ?, 'MULTI_REVISION', 'SUCCEEDED', ?, ?, ?, ?, 1)
                    """,
                    UUID.randomUUID().toString(), owner, Timestamp.from(from.plusSeconds(30)),
                    Timestamp.from(from.plusSeconds(60)), "__ykd_multi_refs__:img_internal#1\n黑色长裤换到人物身上",
                    resultAsset,
                    failedTaskId, owner, Timestamp.from(from.plusSeconds(150)),
                    Timestamp.from(from.plusSeconds(180)), "失败的黑色裤子换装", failedResultAsset,
                    oldTaskId, owner, Timestamp.from(from.minusSeconds(30)),
                    Timestamp.from(from.minusSeconds(1)), "更早的黑色裤子换装", oldResultAsset,
                    UUID.randomUUID().toString(), otherOwner, Timestamp.from(from.plusSeconds(90)),
                    Timestamp.from(from.plusSeconds(120)), "其他用户的黑色裤子换装", otherResultAsset);

            jdbc.update("""
                    INSERT INTO fashion_wardrobe_items(app_user_id, category_code, color_primary, fit_code, notes)
                    VALUES (?, 'STRAIGHT_PANTS', 'BLACK', 'RELAXED', '宽松黑色长裤')
                    """, ownerId);
            Long wardrobeItemId = jdbc.queryForObject(
                    "SELECT id FROM fashion_wardrobe_items WHERE app_user_id = ? ORDER BY id DESC LIMIT 1",
                    Long.class, ownerId);
            jdbc.update("""
                    INSERT INTO fashion_person_templates(id, app_user_id, source_asset_version_id, display_name)
                    VALUES (?, ?, ?, '历史检索测试人物')
                    """, personTemplateId, ownerId, wardrobeAssetVersion);
            jdbc.update("""
                    INSERT INTO fashion_virtual_tryon_tasks(
                        id, app_user_id, person_template_id, wardrobe_item_id, person_asset_version_id,
                        garment_asset_version_id, task_status, output_asset_version_id, completed_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'SUCCEEDED', ?, ?)
                    """, wardrobeTaskId, ownerId, personTemplateId, wardrobeItemId, wardrobeAssetVersion,
                    wardrobeAssetVersion, resultAssetVersion, Timestamp.from(from.plusSeconds(300)));

            List<FashionHistoryRepository.Entry> edits =
                    history.successfulMultiImageEdits(owner, from, to, 20);
            List<FashionHistoryRepository.Entry> tryOns =
                    history.successfulWardrobeTryOns(owner, from, to, 20);

            assertEquals(1, edits.size(), "failed, out-of-range, and other-user edits must be excluded");
            assertTrue(edits.getFirst().description().contains("黑色长裤换到人物身上"));
            assertEquals(resultAsset, edits.getFirst().resultAssetId());
            assertEquals(1, tryOns.size());
            assertTrue(tryOns.getFirst().description().contains("黑色"));
            assertEquals(resultAsset, tryOns.getFirst().resultAssetId());
            assertEquals(1, tryOns.getFirst().resultVersion());
        } finally {
            jdbc.update("DELETE FROM async_tasks WHERE external_user_id IN (?, ?)", owner, otherOwner);
            jdbc.update("""
                    DELETE FROM fashion_virtual_tryon_tasks
                    WHERE app_user_id IN (SELECT id FROM app_users WHERE external_user_id IN (?, ?))
                    """, owner, otherOwner);
            jdbc.update("""
                    DELETE FROM fashion_person_templates
                    WHERE app_user_id IN (SELECT id FROM app_users WHERE external_user_id IN (?, ?))
                    """, owner, otherOwner);
            jdbc.update("DELETE FROM app_users WHERE external_user_id IN (?, ?)", owner, otherOwner);
            jdbc.update("DELETE FROM asset_versions WHERE external_user_id IN (?, ?)", owner, otherOwner);
        }
    }

    private long insertHistoryImage(String owner, String assetId, String description, Instant createdAt) {
        jdbc.update("""
                INSERT INTO asset_versions(external_user_id, asset_id, version, asset_kind,
                    storage_provider, object_key, mime_type, source, prompt, tags, created_at)
                VALUES (?, ?, 1, 'IMAGE', 'local', ?, 'image/png', 'test', ?, ?, ?)
                """, owner, assetId, "history-test/" + assetId + ".png",
                description, description, Timestamp.from(createdAt));
        return jdbc.queryForObject("""
                SELECT id FROM asset_versions
                WHERE external_user_id = ? AND asset_id = ? AND version = 1
                """, Long.class, owner, assetId);
    }
}
