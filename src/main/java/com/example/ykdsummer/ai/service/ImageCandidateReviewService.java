package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Reviews each channel candidate before choosing a winner; original person and garment truths stay separate. */
@Service
public class ImageCandidateReviewService {
    private final LocalImageAssetStore assets;
    private final ImageInspectionService inspection;
    private ImageAssetMetadataStore metadata=ImageAssetMetadataStore.disabled();
    @Autowired(required=false) void setMetadata(ImageAssetMetadataStore value){metadata=value;}
    public ImageCandidateReviewService(LocalImageAssetStore assets,ImageInspectionService inspection){this.assets=assets;this.inspection=inspection;}
    public LocalImageAssetStore.StoredImage stage(String user,String job,String channel,byte[] bytes){
        if(!Boolean.TRUE.equals(PhotoImageQuality.inspect(bytes).get("usable")))throw new IllegalArgumentException("Provider returned unusable image");
        var image=assets.saveGeneratedDetached(user,"image-channel-candidate:"+job+":"+channel,bytes,null);
        metadata.record(user,image,assets instanceof OssImageAssetStore?"oss":"local");return image;
    }
    public Review review(String user,ImageRenderScope.References refs,LocalImageAssetStore.StoredImage output,Duration remaining){
        long started=System.nanoTime();
        if(remaining==null||!remaining.isPositive())return new Review(false,true,"审核等待预算已用完，等待恢复");
        if(refs==null)return new Review(true,false,"");
        if(!user.equals(refs.user()))return new Review(false,false,"FAIL\n参考图片所有者不一致");
        var person=assets.find(user,refs.personAsset(),refs.personVersion());var garment=assets.find(user,refs.garmentAsset(),refs.garmentVersion());
        if(person.isEmpty()||garment.isEmpty())return new Review(false,true,"参考图片暂时无法读取");
        long deadline=started+Math.min(remaining.toNanos(),Duration.ofSeconds(80).toNanos());
        if(System.nanoTime()>=deadline)return new Review(false,true,"审核等待预算已用完，等待恢复");
        String category=refs.category();boolean outfit=category.startsWith("OUTFIT_");
        boolean outer=category.equals("OUTERWEAR")||category.equals("OUTFIT_OUTERWEAR_AND_BOTTOM");
        var checks=new ArrayList<CompletableFuture<String>>();
        checks.add(CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->targetReview(List.of(output,garment.get()),
            "第1张是人物试穿结果，第2张是唯一目标衣物参考"+(outfit?"（上衣和下装搭配板）。":"。")+
            "只检查目标衣物的类别、主要颜色、版型轮廓、可见图案及结构是否相符；允许自然褶皱、遮挡、光照和透视差异，不补全不可见细节。关键图案缺失、类别或覆盖位置错误、明显换成另一款应判FAIL。"
            +"必须是单人穿衣效果而非拼贴，不得新增衣物上不存在的文字图案，原有文字标识可以保留。目标类别："+category+
            (outer?"目标上身只替换外套层，参考图白底空隙不是白色内搭。":""),outfit?ImageInspectionService.AuditScope.TARGET_OUTFIT:ImageInspectionService.AuditScope.TARGET_GARMENT,refs.tryOnContract()))));
        checks.add(CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->inspection.inspectAuditReferences(List.of(output,person.get(),garment.get()),
            "这里只审核人物和场景保持。第1张是试穿结果，第2张是原人物。应保持同一位人物的脸部可见特征、发型、姿势、身体比例、背景、相机角度、鞋和原有配饰；允许换装造成的自然遮挡。"
            +"本次明确替换"+(outfit?"上衣和下装":"目标"+category)+"，这些衣物的改变不得因此判FAIL，目标衣物是否相符由另一项审核。不能新增人物、配饰或背景文字，衣物原有印花标识不属于本项。"
            +(outer?"仅替换外套层，原人物可见内搭未被选择替换时须保留其颜色和形态。":"")+ImageInspectionService.personAccessoryBoundary()
            +ImageInspectionService.originalAccessoryComparison(),outer&&outfit?ImageInspectionService.AuditScope.PERSON_SCENE_KEEP_INNER:ImageInspectionService.AuditScope.PERSON_SCENE))));
        if(!outfit&&!category.equals("DRESS")){
            boolean bottom=Set.of("BOTTOM","JEANS","TROUSERS","PANTS","SHORTS","SKIRT").contains(category);
            if(outer)checks.add(CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->inspection.inspectAuditReferences(List.of(output,person.get()),
                "第1张是单件外套换装结果，第2张是原人物。仅外套层应改变，原可见内搭、下装及鞋必须保留；参考图白底不是新的白色内搭。允许遮挡、褶皱、透视及光照差异，只根据实际可见证据。",ImageInspectionService.AuditScope.PRESERVED_INNER_BOTTOM))));
            else checks.add(CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->inspection.inspectAuditRegion(List.of(output,person.get()),bottom?0:.58,bottom?.60:1,
                "第1张是试穿结果局部，第2张是原人物同一局部。上下截断是审核裁剪，不是生成缺陷。本次仅替换"+category+"，目标衣物应改变，不能因此判FAIL。这里只检查未替换的"+(bottom?"原上衣、外套和可见内搭":"原下装和鞋")+"的实际类别、主色、轮廓和图案仍保持，不猜测裁剪外细节，允许遮挡、自然褶皱和光照透视差异。",bottom?ImageInspectionService.AuditScope.PRESERVED_UPPER:ImageInspectionService.AuditScope.PRESERVED_BOTTOM))));
        }
        if (!refs.tryOnContract().originalAppearances().isEmpty()) {
            checks.add(CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(() ->
                new OriginalGarmentAppearanceReview(assets, inspection).review(user, output,
                    refs.tryOnContract().originalAppearances(), false))));
        }
        var evidence=new ArrayList<String>();
        try {
            for(var check:checks){long left=deadline-System.nanoTime();if(left<=0)throw new TimeoutException();evidence.add(check.get(left,TimeUnit.NANOSECONDS));}
            // One bounded comparison of the disputed item. Other failures never get voted away.
            String initialPerson=evidence.get(1);
            if(passes(evidence.getFirst())&&accessoryOnlyMismatch(initialPerson)) {
                long left=deadline-System.nanoTime();if(left<=0)throw new TimeoutException();
                var recheck=CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->inspection.inspectAuditReferences(
                    List.of(output,person.get(),garment.get()),
                    "独立复核人物与场景。图1为结果，图2为原人物，图3仅为目标衣服。先观察图2，再对照图1；不采纳先前的配饰判断。"
                    +ImageInspectionService.originalAccessoryComparison()+ImageInspectionService.personAccessoryBoundary()
                    +"本次只替换"+category+"；脸部、发型、姿势、背景及未指定衣层仍须保持，真实差异不能因为复核而放宽。",
                    outer&&outfit?ImageInspectionService.AuditScope.PERSON_SCENE_KEEP_INNER:ImageInspectionService.AuditScope.PERSON_SCENE)));
                checks.add(recheck);
                String verified=recheck.get(left,TimeUnit.NANOSECONDS);
                evidence.set(1,verified);
                evidence.add("PASS\n配饰争议已独立复核；首次依据："+initialPerson.replace('\n',' '));
            }
            boolean unavailable=evidence.stream().anyMatch(ImageInspectionService::isTemporaryUnavailableReply);
            boolean pass=!unavailable&&evidence.stream().allMatch(ImageCandidateReviewService::passes);
            String summary=(pass?"PASS":"FAIL")+"\n"+evidence.stream().map(s->s==null?"":s.substring(0,Math.min(350,s.length()))).collect(java.util.stream.Collectors.joining("；"));
            assets.annotate(user,output.assetId(),"渠道候选审核："+summary);return new Review(pass,unavailable,summary);
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return new Review(false,true,"审核已暂停");}
        catch(ExecutionException|TimeoutException unavailable){return new Review(false,true,"视觉审核暂未完成，等待恢复");}
        finally{checks.forEach(c->c.cancel(true));}
    }
    private String targetReview(List<LocalImageAssetStore.StoredImage> images,String question,ImageInspectionService.AuditScope scope,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract){
        return contract.present()?inspection.inspectAuditReferences(images,question,scope,contract):inspection.inspectAuditReferences(images,question,scope);
    }
    private static boolean passes(String s){return s!=null&&s.strip().split("\\R",2)[0].equalsIgnoreCase("PASS");}
    static boolean accessoryOnlyMismatch(String evidence) {
        if(evidence==null||!evidence.startsWith("FAIL\n")||!evidence.contains("SHOES_ACCESSORIES=DIFFERENT"))return false;
        for(String key:List.of("FACE_HAIR","POSE_PROPORTIONS","BACKGROUND_LIGHTING"))
            if(!evidence.contains(key+"=MATCH"))return false;
        return java.util.regex.Pattern.compile("(?:^|[；\\n])(?:FACE_HAIR|POSE_PROPORTIONS|BACKGROUND_LIGHTING|INNER_LAYER_PRESERVED)=(?:DIFFERENT|UNVERIFIABLE)").matcher(evidence).find()==false;
    }
    public record Review(boolean accepted,boolean pending,String evidence) { }
}
