package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Extracts bounded, request-scoped garment facts without creating wardrobe
 * candidates or annotating the source image.
 */
@Service
public class TemporaryGarmentImageAnalyzer {
    public static final String SCHEMA_VERSION = "temporary-garments-v7";
    private static final Set<String> FITS = Set.of("REGULAR", "SLIM", "LOOSE", "RELAXED", "OVERSIZED", "UNKNOWN");
    private static final int MAX_GARMENTS = 8;
    private static final Set<String> CATEGORIES = Set.of(
            "TOP", "BOTTOM", "ONE_PIECE", "OUTERWEAR", "SHOES", "BAG", "ACCESSORY", "UNKNOWN");
    private static final Set<String> PATTERNS = Set.of(
            "SOLID", "STRIPED", "CHECKED", "PRINTED", "PLAID", "UNKNOWN");
    private static final String PROMPT = """
            Inspect the image for separately visible garments or fashion accessories. Return JSON only:
            Allowed status values: GARMENTS_FOUND, NO_CLOTHING, UNCERTAIN, PARTIAL. Example of valid JSON:
            {"status":"GARMENTS_FOUND","summary":"一件上衣","garments":[
            {"category":"TOP","color":"BLACK","primaryColor":"BLACK","secondaryColors":["WHITE"],
            "pattern":"PRINTED","fit":"UNKNOWN","fitConfidence":0.0,
            "visibleDescription":"only observable garment properties","region":"brief location",
            "confidence":0.0}]}
            Choose one category from TOP, BOTTOM, ONE_PIECE, OUTERWEAR, SHOES, BAG, ACCESSORY, UNKNOWN.
            Choose one pattern from SOLID, STRIPED, CHECKED, PRINTED, PLAID, UNKNOWN.
            Choose one fit from REGULAR, SLIM, LOOSE, RELAXED, OVERSIZED, UNKNOWN.
            Example attributes illustrate the format only; do not copy them as observations.
            The summary must be one short, neutral scene description in Chinese for any image, including non-clothing
            content (for example, "一个普通水杯" or "一包零食") and partial/unclear clothing (for example,
            "画面中有一件被裁切的裤子"). Keep it concise and describe only visible facts.
            Use NO_CLOTHING and an empty garments array only when the image clearly contains no clothing, such as snacks,
            scenery, or animals without clothing. Use UNCERTAIN and an empty garments array when image quality prevents
            you from reliably deciding whether clothing is present. Use PARTIAL and an empty garments array when clothing
            is apparent but substantially cropped, occluded, folded, or otherwise incomplete so that reliable garment
            attributes cannot be extracted; describe only the visible fragment in summary and do not create a garment
            candidate. Use GARMENTS_FOUND only for garments visible enough to identify as usable references; set each
            unclear attribute to UNKNOWN. A person wearing clothing is valid only when the garment itself is sufficiently
            visible. Never infer ownership, brand, price, inventory, material composition, measurements, or hidden details.
            Report visible fit separately with fitConfidence. A loose silhouette may be observed, but never infer
            fit from body size, garment category or color. When occlusion prevents judging fit, use UNKNOWN and zero confidence.
            Limit the response to at most 8 garments.
            """;

    private boolean dualEnabled=true;
    private boolean directionEnabled;
    @org.springframework.beans.factory.annotation.Value("${app.fashion.photo-direction.enabled:true}") void setDirectionEnabled(boolean value){directionEnabled=value;}
    private boolean colorReviewEnabled=true;
    @org.springframework.beans.factory.annotation.Value("${app.fashion.photo-color-review.enabled:true}") void setColorReviewEnabled(boolean value){colorReviewEnabled=value;}
    private PhotoColorReviewService colorReview;
    @org.springframework.beans.factory.annotation.Autowired public void setColorReview(PhotoColorReviewService value){colorReview=value;}
    public void invalidateReview(String user,String asset,int version){colorReview.invalidate(user,asset,version);}
    @org.springframework.beans.factory.annotation.Value("${app.fashion.photo-recognition.enabled:true}") void setDualEnabled(boolean value){dualEnabled=value;}
    private PhotoRecognitionWorkflow recognitionWorkflow;
    @org.springframework.beans.factory.annotation.Autowired(required=false) public void setRecognitionWorkflow(PhotoRecognitionWorkflow value){recognitionWorkflow=value;}
    @jakarta.annotation.PostConstruct void requireConfirmationBackend(){if(recognitionWorkflow==null)dualEnabled=false;}
    private final LocalImageAssetStore imageStore;
    private final ImageInspectionService inspection;
    private final ObjectMapper objectMapper;

    public TemporaryGarmentImageAnalyzer(
            LocalImageAssetStore imageStore, ImageInspectionService inspection, ObjectMapper objectMapper
    ) {
        this.imageStore = imageStore;
        this.inspection = inspection;
        this.objectMapper = objectMapper;
        this.colorReview = new PhotoColorReviewService(inspection,objectMapper);
    }

    public Result analyze(String userId,String sessionId,String turnRequest,String assetId,Integer version) {
        return analyzeInternal(userId,sessionId,turnRequest,assetId,version,false);
    }
    /** Inventory only: no interactive workflow, selected garment, or preference side effects. */
    public Result observe(String userId,String eventId,String assetId,int version) {
        return analyzeInternal(userId,eventId,"后台原图衣物观察",assetId,version,true);
    }
    private Result analyzeInternal(
            String userId, String sessionId, String turnRequest, String assetId, Integer version,boolean observation
    ) {
        if (userId == null || userId.isBlank()) throw new IllegalArgumentException("userId is required");
        if ((assetId == null || assetId.isBlank()) != (version == null)) {
            throw new IllegalArgumentException("assetId and version must be provided together");
        }
        if (version != null && version < 1) throw new IllegalArgumentException("version must be positive");

        var source = assetId == null || assetId.isBlank()
                ? imageStore.current(userId)
                : imageStore.find(userId, assetId, version);
        if (source.isEmpty()) {
            return result(Status.ASSET_NOT_FOUND, userId, sessionId, turnRequest, null, "",
                    "找不到当前用户指定版本的图片。请先查询图片编号和版本。", List.of());
        }
        StoredImage image = source.get();
        if (!"uploaded".equalsIgnoreCase(image.source())) {
            return result(Status.NOT_UPLOADED, userId, sessionId, turnRequest, image, "",
                    "临时服装识别只接受用户本轮上传的图片，不会把生成图或修改图当作衣物来源。", List.of());
        }

        String contentHash = safeContentHash(image);
        if(!observation&&recognitionWorkflow!=null&&dualEnabled){recognitionWorkflow.beginAnalyzing(userId,sessionId,turnRequest,image);if(!recognitionWorkflow.active(userId,image.assetId(),image.version()))return result(Status.ASSET_CHANGED,userId,sessionId,turnRequest,image,contentHash,"这张照片已被更新，请使用当前照片。",List.of());}
        var scope=observation?new PhotoMatchingIntent.Scope(false,Set.of("TOP","BOTTOM","OUTERWEAR","ONE_PIECE")):PhotoMatchingIntent.resolve(turnRequest);
        /* Scope is selected after first inventory; no pixel/review work before direction. */
        String visionPrompt = PROMPT + "\nColors must use these canonical codes (or UNKNOWN/MULTICOLOR): "
            +String.join("|",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().keySet())
            +"\nAlso return patternDetails: {basePattern, direction:HORIZONTAL/VERTICAL/DIAGONAL/MIXED/UNKNOWN, density:FINE/MEDIUM/BOLD/UNKNOWN, overlayPatterns:[PRINTED/LOGO/GRAPHIC/EMBROIDERED], overlayDescription:brief visible motif, confidence:0..1}. Base stripes and a chest print coexist; do not replace stripes with PRINTED or infer text meaning. Return primaryColor for the visually dominant base fabric over the whole garment, and secondaryColors for stripes, panels, prints and logos; a black T-shirt with white stripes and a red print has primaryColor BLACK and secondaryColors WHITE,RED, not just MULTICOLOR. Keep pattern and print details separately. For each garment also return colorConfidence, categoryConfidence, subCategory, and polygon: [[x,y],...] normalized to [0,1], 3 to 8 points strictly INSIDE visible garment fabric. Exclude skin, background, other garments, logos and glare. Select a small representative inner-fabric patch, generally less than half the image area, rather than the full garment outline. Never supply a whole-image polygon or a bounding box as a fabric mask. If reliable fabric points are unavailable return polygon:[], not invented coordinates. Category and fit remain independent observations."
            +((directionEnabled||observation)?PhotoMatchingIntent.visionInstruction(scope.needsDirection()?new PhotoMatchingIntent.Scope(false,Set.of("TOP","BOTTOM")):scope):"");
        String visualResponse;try(var timing=com.example.ykdsummer.fashion.application.FashionPipelineProgress.time("PHOTO_IDENTIFY")){visualResponse = observation?inspection.inspectGarmentInventoryStrict(image,contentHash,visionPrompt):directionEnabled ? inspection.inspectGarmentInventory(image,contentHash,visionPrompt) : inspection.inspect(image,visionPrompt);}
        if(!observation&&recognitionWorkflow!=null&&dualEnabled&&!recognitionWorkflow.active(userId,image.assetId(),image.version()))return result(Status.ASSET_CHANGED,userId,sessionId,turnRequest,image,contentHash,"这张照片已被更新或本次已不使用，请使用当前选择。",List.of());
        if (ImageInspectionService.isTemporaryUnavailableReply(visualResponse)) {
            var failed=result(Status.UNAVAILABLE, userId, sessionId, turnRequest, image, contentHash,visualResponse,List.of());
            if(!observation&&recognitionWorkflow!=null&&dualEnabled)recognitionWorkflow.record(userId,turnRequest,failed);return failed;
        }
        ParseResult parsed = parse(visualResponse);
        if (!parsed.valid()) {
            var failed=result(Status.INVALID_RESPONSE,userId,sessionId,turnRequest,image,contentHash,"图片视觉结果不是有效的临时服装结构，未据此继续。",List.of());
            if(!observation&&recognitionWorkflow!=null&&dualEnabled)recognitionWorkflow.record(userId,turnRequest,failed);return failed;
        }

        var stillOwnedVersion = imageStore.find(userId, image.assetId(), image.version());
        if (stillOwnedVersion.isEmpty()
                || !sameHash(contentHash, safeContentHash(stillOwnedVersion.orElse(image)))) {
            return result(Status.ASSET_CHANGED, userId, sessionId, turnRequest, image, contentHash,
                    "图片版本在识别期间发生变化，请重新选择当前图片。", List.of());
        }
        var garments=parsed.garments();var status=parsed.status();
        if(!observation&&directionEnabled&&scope.needsDirection()&&status==Status.GARMENTS_FOUND){var waiting=result(Status.NEEDS_DIRECTION,userId,sessionId,turnRequest,image,contentHash,PhotoMatchingIntent.QUESTION,garments.stream().map(g->new Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),g.evidence().revised(g.evidence().polygon(),g.evidence().regionSource(),null,"WAITING_DIRECTION","等待搭配方向，尚未取色复核","INITIAL_INVENTORY",List.of()))).toList());if(!observation&&recognitionWorkflow!=null&&dualEnabled)recognitionWorkflow.record(userId,turnRequest,waiting);return waiting;}
        if(!observation&&directionEnabled&&status==Status.GARMENTS_FOUND){garments=PhotoMatchingIntent.relevant(garments,scope);if(garments.isEmpty()){var missing=result(Status.PARTIAL,userId,sessionId,turnRequest,image,contentHash,"照片里未能定位本次要保留的衣物，请补拍它；搭配目标已保留。",List.of());if(!observation&&recognitionWorkflow!=null&&dualEnabled)recognitionWorkflow.record(userId,turnRequest,missing);return missing;}}
        if(dualEnabled&&status==Status.GARMENTS_FOUND){
            var verified=verifyGarments(userId,sessionId,turnRequest,image,contentHash,parsed.summary(),garments,observation);
            if(verified.status()==Status.ASSET_CHANGED)return verified;
            garments=verified.garments();status=verified.status();
        }
        if(!dualEnabled)garments=garments.stream().map(g->new Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence())).toList();
        var completed=result(status,userId,sessionId,turnRequest,image,contentHash,parsed.summary(),garments);
        if(!observation&&recognitionWorkflow!=null&&dualEnabled)recognitionWorkflow.record(userId,turnRequest,completed);
        return completed;
    }

    /** Resolves only the selected source garments from the saved initial inventory. No first vision rerun. */
    public Result resolveDirection(String userId,String sessionId,String turnRequest,Result inventory){
        if(inventory==null||inventory.garments().isEmpty())throw new IllegalArgumentException("照片尚无可用衣物，请重新识别");
        var scope=PhotoMatchingIntent.resolve(turnRequest);
        if(scope.needsDirection())throw new IllegalArgumentException(PhotoMatchingIntent.QUESTION);
        var image=imageStore.find(userId,inventory.assetId(),inventory.version()).orElseThrow(()->new IllegalArgumentException("原照片不可用，请重新上传"));
        if(!"uploaded".equals(image.source())||!sameHash(inventory.contentHash(),safeContentHash(image)))throw new IllegalArgumentException("原照片已变化，请重新上传");
        var garments=PhotoMatchingIntent.relevant(inventory.garments(),scope);
        if(garments.isEmpty())return result(Status.PARTIAL,userId,sessionId,turnRequest,image,inventory.contentHash(),"照片里没有清楚看到要保留的衣物，请补拍它；搭配目标已保留。",List.of());
        return verifyGarments(userId,sessionId,turnRequest,image,inventory.contentHash(),inventory.summary(),garments);
    }
    /** Exact server-selected slot: no natural-language reparsing or replacement of the original image. */
    public Result verifyObservedGarment(String user,String request,Result inventory,String garmentId){
        var garment=inventory.garments().stream().filter(g->g.anchorId().equals(garmentId)).findFirst().orElseThrow(()->new IllegalArgumentException("原照片衣物编号已变化"));
        var source=imageStore.find(user,inventory.assetId(),inventory.version()).filter(i->"uploaded".equals(i.source()))
            .orElseThrow(()->new IllegalArgumentException("原照片已不可用"));
        return verifyGarments(user,request,"复核已选择的原照片衣物",source,inventory.contentHash(),inventory.summary(),List.of(garment),true);
    }
    private Result verifyGarments(String userId,String sessionId,String turnRequest,StoredImage image,String contentHash,String summary,List<Garment> garments){
        return verifyGarments(userId,sessionId,turnRequest,image,contentHash,summary,garments,false);
    }
    private Result verifyGarments(String userId,String sessionId,String turnRequest,StoredImage image,String contentHash,String summary,List<Garment> garments,boolean observation){
        Status status=Status.GARMENTS_FOUND;
            byte[] original=imageStore.readBytes(image);
            if(original==null||!LocalImageAssetStore.sha256(original).equals(contentHash)){var changed=result(Status.ASSET_CHANGED,userId,sessionId,turnRequest,image,contentHash,"原图像素与保存的指纹不一致，请重新上传核实。",List.of());return changed;}
            var quality=PhotoImageQuality.inspect(original);
            garments=directionEnabled||observation?garments:PhotoGarmentTargetSelector.select(garments,turnRequest);
            long pixelStarted=System.nanoTime();com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("PHOTO_PIXELS");
            garments=garments.stream().map(g->g.evidence()!=null&&"IGNORED".equals(g.evidence().state())?g:PhotoPixelColorObserver.observe(Boolean.TRUE.equals(quality.get("usable"))?original:null,contentHash,g,false)).toList();
            garments=PhotoPixelColorObserver.checkOverlaps(garments);
            org.slf4j.LoggerFactory.getLogger(TemporaryGarmentImageAnalyzer.class).info("Photo pixels completed, garments={}, durationMs={}",garments.size(),(System.nanoTime()-pixelStarted)/1_000_000);
            if(colorReviewEnabled)try(var timing=com.example.ykdsummer.fashion.application.FashionPipelineProgress.time("PHOTO_REVIEW")){garments=colorReview.review(userId,image,contentHash,original,garments);}
            var reviewedSource=imageStore.find(userId,image.assetId(),image.version());
            byte[] finalPixels=reviewedSource.isEmpty()?null:imageStore.readBytes(reviewedSource.get());
            if(finalPixels==null||!sameHash(contentHash,LocalImageAssetStore.sha256(finalPixels))
                    ||!observation&&recognitionWorkflow!=null&&!recognitionWorkflow.active(userId,image.assetId(),image.version()))
                return result(Status.ASSET_CHANGED,userId,sessionId,turnRequest,image,contentHash,"照片或本次选择已更新，未采用迟到的复核结果。",List.of());
            garments=garments.stream().map(g->fineColorCheck(g,directionEnabled?PhotoMatchingIntent.customerText(turnRequest):turnRequest)).toList();
            if(garments.stream().anyMatch(g->g.evidence().pending()))status=Status.NEEDS_CONFIRMATION;
        return result(status,userId,sessionId,turnRequest,image,contentHash,summary,garments);
    }

    ParseResult parse(String raw) {
        try {
            JsonNode root = new StructuredJsonOutput(objectMapper).read(raw,null,false).value();
            if (root == null || !root.isObject() || !root.path("garments").isArray()) {
                return new ParseResult(false, "", List.of());
            }
            String statedStatus = root.path("status").asText("").toUpperCase(Locale.ROOT);
            if (!statedStatus.equals("GARMENTS_FOUND") && !statedStatus.equals("NO_CLOTHING")
                    && !statedStatus.equals("UNCERTAIN") && !statedStatus.equals("PARTIAL")) {
                return new ParseResult(false, "", List.of());
            }
            List<Garment> garments = new ArrayList<>();
            for (JsonNode node : root.path("garments")) {
                if (!node.isObject() || garments.size() >= MAX_GARMENTS) continue;
                garments.add(new Garment(
                        "garment-" + (garments.size() + 1),
                        boundedEnum(node.path("category").asText(), CATEGORIES),
                        colorCode(node.path("color").asText()),
                        boundedEnum(node.path("pattern").asText(), PATTERNS),
                        text(node.path("visibleDescription").asText(), 256),
                        text(node.path("region").asText(), 96),
                        confidence(node.path("confidence")),
                        boundedEnum(node.path("fit").asText(), FITS), confidence(node.path("fitConfidence")),
                        new PhotoGarmentEvidence(colorCode(node.path("color").asText()),boundedEnum(node.path("category").asText(),CATEGORIES),boundedEnum(node.path("fit").asText(),FITS),text(node.path("subCategory").asText(),64),
                            confidence(node.has("colorConfidence")?node.path("colorConfidence"):node.path("confidence")),confidence(node.has("categoryConfidence")?node.path("categoryConfidence"):node.path("confidence")),polygon(node.path("polygon")),"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","尚未取色","UNRESOLVED",colorCode(node.has("primaryColor")?node.path("primaryColor").asText():node.path("color").asText()),secondaryColors(node.path("secondaryColors")),null).patterns(PhotoPatternDetails.read(node.path("patternDetails"),boundedEnum(node.path("pattern").asText(),PATTERNS)))));

            }
            if (!statedStatus.equals("GARMENTS_FOUND") && !garments.isEmpty()) {
                return new ParseResult(false, "", List.of());
            }
            if (statedStatus.equals("GARMENTS_FOUND") && garments.isEmpty()) {
                return new ParseResult(false, "", List.of());
            }
            return new ParseResult(true, Status.valueOf(statedStatus),
                    text(root.path("summary").asText(), 512), List.copyOf(garments));
        } catch (Exception invalidJson) {
            return new ParseResult(false, "", List.of());
        }
    }

    private String safeContentHash(StoredImage image) {
        try {
            String value = inspection.contentHash(image);
            if(value!=null&&value.matches("[0-9a-fA-F]{64}"))return value.toLowerCase(Locale.ROOT);
            byte[] bytes=imageStore.readBytes(image);return bytes!=null&&bytes.length>0?LocalImageAssetStore.sha256(bytes):"";
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static boolean sameHash(String before, String after) {
        return !before.isBlank()&&!after.isBlank()&&before.equals(after);
    }

    private static Result result(
            Status status, String userId, String sessionId, String request, StoredImage image,
            String contentHash, String summary, List<Garment> garments
    ) {
        String turnBinding = LocalImageAssetStore.sha256(
                ((sessionId == null ? "" : sessionId) + "\n" + (request == null ? "" : request))
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new Result(status, SCHEMA_VERSION, OpaqueUserKey.from(userId), turnBinding,
                image == null ? "" : image.assetId(), image == null ? 0 : image.version(),
                contentHash, summary, garments);
    }

    static Garment fineColorCheck(Garment g,String request){
        var e=g.evidence();if(e==null||e.pending()||"IGNORED".equals(e.state())||"USER_CONFIRMED".equals(e.effectiveSource()))return g;
        var statedSource=PhotoGarmentTargetSelector.sourceColor(g,request);
        if(statedSource.isPresent()&&!com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.matches(statedSource.get(),g.color())){var pending=e.revised(e.polygon(),e.regionSource(),e.pixels(),"NEEDS_CONFIRMATION","你描述的这件衣物颜色与照片复核结论不同，请确认实际主色；搭配目标仍保留","UNRESOLVED",List.of("COLOR"));return new Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),pending);}
        if(e.colorReview()!=null&&"ACCEPTED_FINE".equals(e.colorReview().path("status").asText())&&g.color().equals(e.colorReview().path("effectivePrimaryColor").asText()))return g;
        if(g.color().equals(e.visionColor())&&!g.color().equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(g.color())))return g;
        boolean fine=PhotoGarmentTargetSelector.hasFineSourceColor(g,request);
        if(!fine)return g;
        var pending=e.revised(e.polygon(),e.regionSource(),e.pixels(),"NEEDS_CONFIRMATION","本次涉及具体细色调，不能按大色族代替，请确认","UNRESOLVED",List.of("COLOR"));
        return new Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),pending);
    }
    static String colorCode(String value){var code=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.code(value);return com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(code)&&!code.startsWith("EXACT")?code:"MULTICOLOR".equals(code)?code:"UNKNOWN";}
    private static List<String> secondaryColors(JsonNode node){var colors=new ArrayList<String>();if(node.isArray())for(var value:node){String code=colorCode(value.asText());if(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(code)&&!colors.contains(code))colors.add(code);if(colors.size()==8)break;}return List.copyOf(colors);}
    private static List<List<Double>> polygon(JsonNode points){
        if(!points.isArray()||points.size()>40)return List.of();var out=new ArrayList<List<Double>>();
        for(var p:points){if(!p.isArray()||p.size()!=2||!p.get(0).isNumber()||!p.get(1).isNumber())return List.of();out.add(List.of(p.get(0).asDouble(),p.get(1).asDouble()));}return List.copyOf(out);
    }
    private static String boundedEnum(String value, Set<String> allowed) {
        String normalized = text(value, 64).toUpperCase(Locale.ROOT);
        return allowed.contains(normalized) ? normalized : "UNKNOWN";
    }

    private static BigDecimal confidence(JsonNode node) {
        if (node == null || !node.isNumber()) return BigDecimal.ZERO;
        BigDecimal value = node.decimalValue();
        return value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(BigDecimal.ONE) > 0
                ? BigDecimal.ZERO : value;
    }

    private static String text(String value, int limit) {
        String clean = value == null ? "" : value.replace('\u0000', ' ').strip();
        return clean.length() <= limit ? clean : clean.substring(0, limit);
    }

    public enum Status {
        GARMENTS_FOUND, NEEDS_DIRECTION, NEEDS_CONFIRMATION, NO_CLOTHING, UNCERTAIN, PARTIAL, UNAVAILABLE, INVALID_RESPONSE, ASSET_NOT_FOUND,
        NOT_UPLOADED, ASSET_CHANGED
    }

    public record Garment(
            String anchorId, String category, String color, String pattern,
            String visibleDescription, String region, BigDecimal confidence, String fit, BigDecimal fitConfidence,PhotoGarmentEvidence evidence
    ) {
        public Garment(String anchorId,String category,String color,String pattern,String visibleDescription,String region,BigDecimal confidence,String fit,BigDecimal fitConfidence){this(anchorId,category,color,pattern,visibleDescription,region,confidence,fit,fitConfidence,null);}
        public Garment(String anchorId,String category,String color,String pattern,String visibleDescription,String region,BigDecimal confidence) {
            this(anchorId,category,color,pattern,visibleDescription,region,confidence,"UNKNOWN",BigDecimal.ZERO);
        }
        public Garment {
            fit=boundedEnum(fit,FITS);
            fitConfidence=fitConfidence==null||fitConfidence.signum()<0||fitConfidence.compareTo(BigDecimal.ONE)>0?BigDecimal.ZERO:fitConfidence;
            if("UNKNOWN".equals(fit))fitConfidence=BigDecimal.ZERO;
        }
    }

    public record Result(
            Status status, String schemaVersion, String userScope, String turnBinding,
            String assetId, int version, String contentHash, String summary, List<Garment> garments
    ) {
        public Result {
            garments = garments == null ? List.of() : List.copyOf(garments);
        }
    }

    record ParseResult(boolean valid, Status status, String summary, List<Garment> garments) {
        private ParseResult(boolean valid, String summary, List<Garment> garments) {
            this(valid, null, summary, garments);
        }
    }
}
