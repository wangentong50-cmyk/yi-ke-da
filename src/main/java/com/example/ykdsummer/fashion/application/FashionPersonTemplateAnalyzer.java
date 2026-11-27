package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.example.ykdsummer.fashion.domain.PersonTemplateAssessment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Checks usable full-body framing without requiring a particular camera-facing pose. */
@Service
public class FashionPersonTemplateAnalyzer {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(FashionPersonTemplateAnalyzer.class);
    private static final BigDecimal MIN_READY_CONFIDENCE = new BigDecimal("0.45");
    private static final Set<String> BLOCKING = Set.of("NO_PERSON", "MULTIPLE_PEOPLE", "SUBJECT_NOT_SINGLE",
            "BODY_CROPPED", "SEVERE_BLUR_OR_DARKNESS", "MAJOR_OCCLUSION");
    private static final Set<String> NON_BLOCKING = Set.of("SIDE_VIEW", "NOT_FRONTAL", "FACE_PROFILE", "NO_GROUND_MARGIN");
    private static final String PROMPT = """
            Inspect this submitted image only to decide whether it is suitable as a virtual try-on person template.
            Return JSON only: {"status":"READY|RETAKE_REQUIRED","summary":"...","retakeGuidance":"...","confidence":0.0,
            "blockingIssues":[],"framing":{"singlePerson":true,"headInFrame":true,"feetInFrame":true,"clothingPlacementClear":true}}.
            READY requires one clearly visible person, the full body from head to feet, and enough image quality to place clothing.
            Front-facing, three-quarter, and side/profile views are equally acceptable when the body and clothing are clear.
            A frontal face is NOT required. Preserve the submitted view and pose; do not demand that the person turn to face the camera.
            The person does not need to wear tight-fitting clothing. Loose clothing,
            ordinary clothing, an uncovered outline, a relaxed pose, arms held away from the body, hands in pockets, crossed arms,
            a shoulder bag, crossbody bag, hat, glasses, jewelry, or other accessories are all acceptable and must not by themselves
            cause rejection. Orientation alone, including a profile face, is never a blocking issue.
            Use RETAKE_REQUIRED only for evidence of NO_PERSON, MULTIPLE_PEOPLE, BODY_CROPPED, SEVERE_BLUR_OR_DARKNESS,
            or MAJOR_OCCLUSION that actually prevents clothing placement; list only these actual defects in blockingIssues.
            Check the actual image boundaries before claiming that the head or feet are cut off. Feet visible inside the frame,
            even touching its bottom edge, are in frame. Extra ground, empty margins below shoes, and centered framing are NOT required.
            Slight clipping of a shoe sole/tip at the boundary is acceptable if the head, torso, both legs, ankles and visible shoes
            clearly establish clothing placement. BODY_CROPPED means a missing head or substantial missing leg/body region,
            not a missing strip of ground or a few pixels of shoe sole. Do not invent unseen feet or require them to be regenerated.
            A rear foot partly hidden by the other leg in a relaxed pose is not by itself major occlusion or cropped framing.
            Inspect the whole image from top to bottom rather than only the central body region. If you cannot determine framing,
            use low confidence instead of inventing a defect. Only describe a visible defect when asking for a retake.
            Write summary and retakeGuidance in concise, natural Chinese for the customer.
            Do not infer or mention
            identity, age, gender, ethnicity, weight, body measurements, attractiveness, health, or personality. Only describe framing
            and pose suitability. When unsuitable, return one concise rephoto instruction.
            """;
    private final ImageInspectionService inspection;
    private final ObjectMapper objectMapper;

    public FashionPersonTemplateAnalyzer(ImageInspectionService inspection, ObjectMapper objectMapper) {
        this.inspection = inspection;
        this.objectMapper = objectMapper;
    }

    public PersonTemplateAssessment analyze(StoredImage image) {
        if (image == null) throw new IllegalArgumentException("Template image is required");
        String result = inspection.inspectFraming(image, PROMPT);
        if (ImageInspectionService.isTemporaryUnavailableReply(result))
            throw new IllegalStateException("人物照片检查暂时不可用");
        var assessment=parse(result);
        log.info("Person framing assessed, asset={}, status={}, confidence={}",image.assetId(),assessment.status(),assessment.confidence());
        if(!assessment.ready()&&boundaryOnly(result)) {
            String checked=inspection.inspectFramingBoundary(image,PROMPT);
            if(ImageInspectionService.isTemporaryUnavailableReply(checked))throw new IllegalStateException("人物照片边界复核暂未完成，原照片已保留");
            assessment=parse(checked);
            log.info("Person framing boundary rechecked, asset={}, status={}, confidence={}",image.assetId(),assessment.status(),assessment.confidence());
        }
        return assessment;
    }

    private boolean boundaryOnly(String raw) {
        try {
            var root=objectMapper.readTree(extractJson(raw));
            for(var issue:root.path("blockingIssues"))if(!"BODY_CROPPED".equals(issue.asText())&&!NON_BLOCKING.contains(issue.asText()))return false;
            var f=root.path("framing");
            return !isFalse(f,"singlePerson")&&!isFalse(f,"clothingPlacementClear")
                && (isFalse(f,"headInFrame")||isFalse(f,"feetInFrame")||root.path("blockingIssues").toString().contains("BODY_CROPPED"));
        }catch(Exception invalid){return false;}
    }

    PersonTemplateAssessment parse(String raw) {
        try {
            JsonNode root = objectMapper.readTree(extractJson(raw));
            FashionPersonTemplateStatus status = status(root.path("status").asText());
            String summary = text(root.path("summary").asText(), 512);
            String guidance = text(root.path("retakeGuidance").asText(), 512);
            BigDecimal confidence = confidence(root.path("confidence"));
            if(confidence.compareTo(MIN_READY_CONFIDENCE)<0)throw new IllegalStateException("人物照片检查证据不足");
            JsonNode framing=root.path("framing");
            boolean structured=root.has("blockingIssues")||framing.isObject();
            if(root.has("blockingIssues")&&!root.path("blockingIssues").isArray())throw new IllegalStateException("人物照片缺陷证据格式无效");
            for(String field:java.util.List.of("singlePerson","headInFrame","feetInFrame","clothingPlacementClear"))
                if(framing.has(field)&&!framing.path(field).isBoolean())throw new IllegalStateException("人物照片构图证据格式无效");
            Set<String> issues=new LinkedHashSet<>();
            boolean unknownIssue=false;
            if(root.path("blockingIssues").isArray())for(JsonNode issue:root.path("blockingIssues")){
                String code=issue.asText().strip().toUpperCase(Locale.ROOT);
                if(BLOCKING.contains(code))issues.add(code);
                else if(!NON_BLOCKING.contains(code))unknownIssue=true;
            }
            if(isFalse(framing,"singlePerson"))issues.add("SUBJECT_NOT_SINGLE");
            if(isFalse(framing,"headInFrame")||isFalse(framing,"feetInFrame"))issues.add("BODY_CROPPED");
            if(isFalse(framing,"clothingPlacementClear"))issues.add("MAJOR_OCCLUSION");
            if(structured){
                if(!issues.isEmpty()){
                    status=FashionPersonTemplateStatus.RETAKE_REQUIRED;
                    guidance=guidance(issues);
                }else if(!unknownIssue&&(status==FashionPersonTemplateStatus.READY||isTrue(framing,"singlePerson")&&isTrue(framing,"headInFrame")
                        &&isTrue(framing,"feetInFrame")&&isTrue(framing,"clothingPlacementClear"))){
                    status=FashionPersonTemplateStatus.READY;
                }else throw new IllegalStateException("人物照片构图检查尚未完成");
            }
            if(status==FashionPersonTemplateStatus.READY)guidance="";
            else if(guidance.isBlank())guidance="请上传一张单人、从头到脚完整入镜的清晰全身照。";
            return new PersonTemplateAssessment(status, summary, guidance, confidence);
        } catch (Exception exception) {
            throw new IllegalStateException("人物照片检查暂时没完成，原照片已保留",exception);
        }
    }

    private static boolean isTrue(JsonNode node,String field){return node.path(field).isBoolean()&&node.path(field).booleanValue();}
    private static boolean isFalse(JsonNode node,String field){return node.path(field).isBoolean()&&!node.path(field).booleanValue();}
    private static String guidance(Set<String> issues){
        if(issues.contains("NO_PERSON")||issues.contains("MULTIPLE_PEOPLE")||issues.contains("SUBJECT_NOT_SINGLE"))return "请上传只有一位清晰人物的全身照。";
        if(issues.contains("BODY_CROPPED"))return "请让人物从头到脚完整入镜，保持你方便的姿势即可。";
        if(issues.contains("SEVERE_BLUR_OR_DARKNESS"))return "照片太暗或模糊，请在光线充足时拍清楚一些。";
        return "人物主体被大面积遮挡，请让需要试穿的衣服区域看得清楚。";
    }

    private static FashionPersonTemplateStatus status(String value) {
        try {
            return FashionPersonTemplateStatus.valueOf(text(value, 32).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("人物照片检查状态无效",exception);
        }
    }

    private static BigDecimal confidence(JsonNode value) {
        if (value == null || !value.isNumber()) return BigDecimal.ZERO;
        BigDecimal score = value.decimalValue();
        return score.compareTo(BigDecimal.ZERO) < 0 || score.compareTo(BigDecimal.ONE) > 0 ? BigDecimal.ZERO : score;
    }

    private static String extractJson(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.startsWith("```")) {
            int firstNewline = value.indexOf('\n');
            int lastFence = value.lastIndexOf("```");
            if (firstNewline >= 0 && lastFence > firstNewline) value = value.substring(firstNewline + 1, lastFence).strip();
        }
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        return start >= 0 && end >= start ? value.substring(start, end + 1) : "{}";
    }

    private static String text(String value, int limit) {
        String clean = value == null ? "" : value.replace('\u0000', ' ').strip();
        return clean.length() <= limit ? clean : clean.substring(0, limit);
    }
}
