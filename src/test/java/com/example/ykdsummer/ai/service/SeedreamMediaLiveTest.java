package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.ImageFallbackProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicitly enabled paid protocol checks with synthetic references and durable task receipts. */
@EnabledIfEnvironmentVariable(named="SEEDREAM_MEDIA_LIVE",matches="true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SeedreamMediaLiveTest {
    private static final Path OUTPUT=Path.of("target/seedream-live");
    private final ObjectMapper json=new ObjectMapper();

    @Test @Order(1) @Timeout(420)
    void textGenerationCreatesAndDownloadsARealImage()throws Exception{
        execute("text", "一件纯红色短袖POLO衫，纽扣门襟，正面完整商品图，纯白背景，没有人物、文字或水印。",List.of(),"1024x1024");
    }

    @Test @Order(2) @Timeout(420)
    void twoReferenceTryOnPreservesThePersonAndOriginalPants()throws Exception{
        Path person=Path.of("evaluation/storefront/fixtures/synthetic-20261101/olive-cargo-white-tee.png");
        Path garment=OUTPUT.resolve("text.jpg");
        assertThat(garment).exists();
        execute("tryon", "图1是合成人物原照片，图2是要试穿的红色POLO衫商品。仅把图1的白色上衣换为图2的红色POLO衫，准确保留门襟、领口和版型。保留图1原人物、脸、发型、姿势、背景及橄榄绿色工装裤的原有颜色、款式和细节，不能给裤子改色。全身完整展示，不裁切，不加文字。",
                List.of(inline(person),inline(garment)),"1024x1536");
    }

    private void execute(String name,String prompt,List<String> references,String frame)throws Exception{
        Files.createDirectories(OUTPUT);
        var privateConfig=new Properties();
        try(var in=Files.newInputStream(Path.of(System.getenv("SEEDREAM_MEDIA_CONFIG")))){privateConfig.load(in);}
        var settings=new ImageFallbackProperties();settings.setEnabled(true);settings.setNativeAsync(true);settings.setPreferred(true);
        settings.setSecondaryEnabled(false);settings.setApiKey(privateConfig.getProperty("apiKey"));settings.setModel("doubao-seedream-5-5-261028");
        var client=new TtMediaImageClient(settings,json);
        Path receiptPath=OUTPUT.resolve(name+"-receipt.json");String task;
        if(Files.exists(receiptPath))task=json.readTree(Files.readString(receiptPath)).path("taskId").asText();
        else{
            var job=new ImageChannelJournal.Job();job.tt.model=settings.getModel();job.prompt=prompt;job.size=frame;job.kind=references.isEmpty()?"GENERATE":"EDIT";
            var receipt=client.submit(job,references,Duration.ofSeconds(120));
            json.writerWithDefaultPrettyPrinter().writeValue(receiptPath.toFile(),receipt);
            assertThat(receipt.state()).as("submission code=%s, http=%s",receipt.code(),receipt.httpStatus()).isEqualTo("RUNNING");task=receipt.taskId();
        }
        assertThat(task).isNotBlank();long start=System.nanoTime(),end=start+Duration.ofMinutes(5).toNanos();
        while(System.nanoTime()<end){
            var state=client.poll(task,Duration.ofSeconds(12));
            if(state.state().equals("FAILED"))throw new AssertionError("Provider failed task "+task+", code="+state.code());
            if(state.state().equals("SUCCEEDED")){
                byte[] bytes=client.download(state.url(),Duration.ofSeconds(45));Files.write(OUTPUT.resolve(name+".jpg"),bytes);
                var quality=PhotoImageQuality.inspect(bytes);assertThat(quality.get("usable")).isEqualTo(true);
                json.writerWithDefaultPrettyPrinter().writeValue(OUTPUT.resolve(name+"-result.json").toFile(),java.util.Map.of("model",settings.getModel(),"taskId",task,"references",references.size(),"bytes",bytes.length,"image",quality,"elapsedMs",(System.nanoTime()-start)/1_000_000));
                System.out.println("Seedream live "+name+" complete, task="+task+", bytes="+bytes.length);return;
            }
            Thread.sleep(3000);
        }
        throw new AssertionError("Known supplier task still pending: "+task+"; receipt saved, do not resubmit");
    }
    private static String inline(Path file)throws Exception{return "data:image/"+(file.toString().endsWith(".jpg")?"jpeg":"png")+";base64,"+Base64.getEncoder().encodeToString(Files.readAllBytes(file));}
}
