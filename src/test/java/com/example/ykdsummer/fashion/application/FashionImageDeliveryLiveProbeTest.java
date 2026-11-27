package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.ai.config.OssImageProperties;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.fashion.persistence.JdbcFashionReferenceRepository;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

/** Read-only actual public catalog + OSS probe. No private photo, LLM, cutout, writes or migrations. */
@EnabledIfEnvironmentVariable(named="FASHION_IMAGE_DELIVERY_LIVE",matches="true")
class FashionImageDeliveryLiveProbeTest {
 @Test void realPublicPoolIsRankedBeforeBoundedImageReads()throws Exception{
  var env=System.getenv();var ds=new DriverManagerDataSource(env.get("PERSISTENCE_JDBC_URL"),env.get("PERSISTENCE_USERNAME"),env.get("PERSISTENCE_PASSWORD"));var jdbc=new JdbcTemplate(ds);var json=new ObjectMapper();var props=new OssImageProperties();props.setEndpoint(env.get("OSS_IMAGE_ENDPOINT"));props.setBucketName(env.get("OSS_IMAGE_BUCKET_NAME"));props.setAccessKeyId(env.get("OSS_IMAGE_ACCESS_KEY_ID"));props.setAccessKeySecret(env.get("OSS_IMAGE_ACCESS_KEY_SECRET"));props.setPrefix(env.getOrDefault("OSS_IMAGE_PREFIX","ilink-bot/images"));
  var images=new OssImageAssetStore(props);try{var refs=new FashionReferenceService(new JdbcFashionReferenceRepository(jdbc,new TransactionTemplate(new DataSourceTransactionManager(ds)),json),images);var candidates=new FashionDatasetCandidateService(refs,new org.springframework.beans.factory.support.StaticListableBeanFactory().getBeanProvider(FashionReferenceSemanticSearchService.class));
   long started=System.nanoTime();com.example.ykdsummer.fashion.application.FashionDatasetSearchResult result;
   try(var scope=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->g.cutoutAssetId()!=null&&!g.cutoutAssetId().isBlank()&&g.cutoutAssetVersion()>0))){result=candidates.searchForStyling(new FashionProductSearch("","BOTTOM",null,null,null,null,null,null,20),"黑白横条纹上衣搭配裤子",List.of(),Set.of());}
   long metadataMs=(System.nanoTime()-started)/1_000_000;var first=new java.util.concurrent.atomic.AtomicLong(-1);long deliveryStart=System.nanoTime();var delivered=BoundedCandidateImageReads.read(result.candidates(),candidates::image,20,12_000,(batch,bytes)->{first.set((System.nanoTime()-started)/1_000_000);try{json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/pipeline-public-preview.json").toFile(),batch.stream().map(c->FashionCandidatePreview.image(c,bytes.get(c.candidateCode()))).flatMap(Optional::stream).toList());}catch(java.io.IOException e){throw new IllegalStateException(e);}});long deliveryMs=(System.nanoTime()-deliveryStart)/1_000_000;
   var report=Map.of("inputScope","public catalog only, no model call", "metadataMs",metadataMs,"poolMatches",result.hardMatched(),"attempted",delivered.attempted(),"delivered",delivered.candidates().size(),"imageMs",deliveryMs,"firstPreviewMs",first.get(),"budgetLimited",delivered.budgetLimited());json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/pipeline-real-image-benchmark.json").toFile(),report);assertThat(delivered.candidates()).hasSizeGreaterThanOrEqualTo(6);assertThat(delivered.attempted()).isLessThanOrEqualTo(20);
   var again=BoundedCandidateImageReads.read(result.candidates(),candidates::image,20,12_000,(batch,bytes)->{});assertThat(again.candidates()).hasSizeGreaterThanOrEqualTo(6);
  }finally{org.springframework.test.util.ReflectionTestUtils.invokeMethod(images,"close");}
 }
}
