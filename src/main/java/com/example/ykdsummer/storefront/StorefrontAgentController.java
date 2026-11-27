package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.service.ILinkMediaDownloader;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;

/** Storefront transport for the existing fashion Agent. It never accepts a client-supplied user id. */
@Controller
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontAgentController {
    private static final int MAX_IMAGES = 12;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 10L * 1024 * 1024;

    private final StorefrontIdentityService identities;
    private final LocalChatEventStore events;
    private final LocalImageAssetStore assets;
    private final StorefrontTurnStore turns;
    private final StorefrontMessageProcessor messages;
    private final StorefrontPhotoDraftService drafts;
    private final StorefrontPhotoConsentStore photoConsents;
    private final StorefrontProperties properties;
    private volatile StorefrontTryOnRecoveryService tryOnRecovery;
    private volatile StorefrontPersonPhotoService personPhotos;
    private StorefrontActionContextService actionContexts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private StorefrontImageQuoteService imageQuotes;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setActionContexts(StorefrontActionContextService value){actionContexts=value;}

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonPhotos(StorefrontPersonPhotoService service) { personPhotos = service; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTryOnRecovery(StorefrontTryOnRecoveryService service) { tryOnRecovery = service; }

    public StorefrontAgentController(StorefrontIdentityService identities,
                                     LocalChatEventStore events,
                                     LocalImageAssetStore assets, StorefrontTurnStore turns,
                                     StorefrontMessageProcessor messages, StorefrontPhotoDraftService drafts,
                                     StorefrontPhotoConsentStore photoConsents, StorefrontProperties properties) {
        this.identities = identities;
        this.events = events;
        this.assets = assets;
        this.turns = turns;
        this.messages = messages;
        this.drafts = drafts;
        this.photoConsents = photoConsents;
        this.properties = properties;
    }

    private StorefrontSingleTryOnService singleTryOn;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSingleTryOn(StorefrontSingleTryOnService value){singleTryOn=value;}
    private List<LocalChatCandidateActionService.QuickAction> completionActions(String user,String task) {
        var single=singleTryOn==null?List.<LocalChatCandidateActionService.QuickAction>of():singleTryOn.eventActions(user,task);
        return !single.isEmpty()?single:tryOnRecovery==null?List.of():tryOnRecovery.actions(user,task);
    }

    public ResponseEntity<?> send(String csrf,String requestId,String text,String scenarioId,List<MultipartFile> uploads,String photoPurpose,String imageQuote,HttpServletRequest request){return send(csrf,requestId,text,scenarioId,uploads,photoPurpose,imageQuote,null,request);}
    @PostMapping(path = "/api/storefront/messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseBody
    public ResponseEntity<?> send(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                  @RequestHeader(name = "X-Storefront-Request-ID", required = false) String requestId,
                                  @RequestParam(name = "text", required = false) String text,
                                  @RequestParam(name = "scenarioId", required = false) String scenarioId,
                                  @RequestParam(name = "images", required = false) List<MultipartFile> uploads,
                                  @RequestParam(name = "photoPurpose", required = false) String photoPurpose,
                                  @RequestParam(name = "imageQuote", required = false) String imageQuote,
                                  @RequestParam(name = "imageQuotes", required = false) String imageQuoteList,
                                  HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        String prompt = text == null ? "" : text.strip();
        StorefrontScenario scenario = null;
        if (scenarioId != null && !scenarioId.isBlank()) {
            try { scenario = StorefrontScenario.valueOf(scenarioId.strip()); }
            catch (IllegalArgumentException invalid) { return badRequest("穿搭入口不存在，请重新选择"); }
        }
        List<MultipartFile> files = uploads == null ? List.of() : uploads.stream()
                .filter(file -> file != null && !file.isEmpty()).toList();
        if(imageQuote!=null&&!imageQuote.isBlank()||imageQuoteList!=null&&!imageQuoteList.isBlank()){
            if(imageQuote!=null&&!imageQuote.isBlank()&&imageQuoteList!=null&&!imageQuoteList.isBlank())return badRequest("请使用同一组图片引用后重新发送");
            if(prompt.isBlank())return badRequest("引用后请写下你想找什么，或想怎么修改");
            if(!files.isEmpty())return badRequest("请先发送本次引用要求，再上传新照片");
            if(!photoConsents.isGranted(session.journeyId(),properties.getPhotoProcessingConsentVersion()))return photoConsentRequired();
            if(imageQuotes==null)return badRequest("图片引用暂不可用");
            try{return operationAccepted(messages.enqueueQuotedMany(session.journeyId(),session.scopedUserId(),requestId,prompt,
                imageQuoteList!=null&&!imageQuoteList.isBlank()?imageQuotes.parseMany(imageQuoteList):List.of(imageQuotes.parse(imageQuote))));}
            catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new ErrorView("IMAGE_QUOTE_CHANGED",invalid.getMessage()));}
        }
        if (!files.isEmpty() && !photoConsents.isGranted(session.journeyId(),
                properties.getPhotoProcessingConsentVersion())) return photoConsentRequired();
        if (prompt.isBlank() && files.isEmpty() && scenario == null) return badRequest("请先输入需求或上传照片");
        if (scenario != null && scenario.requiresImage() && files.isEmpty()) {
            return badRequest("请先上传你要搭配的衣服照片");
        }
        if (files.size() > MAX_IMAGES) return badRequest("一次最多上传 12 张照片");
        List<AiImage> images = new ArrayList<>(files.size());
        long total = 0;
        try {
            for (MultipartFile file : files) {
                if (file.getSize() > MAX_IMAGE_BYTES) return badRequest("单张照片不能超过 5 MiB");
                byte[] bytes = file.getBytes();
                total += bytes.length;
                if (total > MAX_TOTAL_BYTES) return badRequest("照片总大小不能超过 10 MiB");
                images.add(new AiImage(ILinkMediaDownloader.detectMediaType(bytes), bytes, AiImage.Detail.AUTO));
            }
        } catch (IOException | ILinkMediaDownloader.MediaProcessingException failure) {
            return badRequest("照片读取失败，请选择 JPEG、PNG 或 WebP 文件");
        }
        StorefrontPhotoPurpose purpose;
        try { purpose = StorefrontPhotoPurpose.parse(photoPurpose); }
        catch (IllegalArgumentException invalid) { return badRequest("照片用途无效，请重新选择"); }
        if (purpose != StorefrontPhotoPurpose.AUTO && images.size() != 1) return badRequest("请单独上传一张人物全身照");
        var queued = messages.enqueue(session.journeyId(), session.scopedUserId(), requestId, prompt, scenario, images, purpose);
        return operationAccepted(queued);
    }

    @PostMapping(path="/api/storefront/image-quotes/prepare",consumes=MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody public ResponseEntity<?> prepareImageQuote(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
            @RequestBody StorefrontImageQuoteService.Selector selector,HttpServletRequest request){
        Session session=requireActiveJourney(request,csrf);if(session==null)return unauthorized();
        if(imageQuotes==null)return badRequest("图片引用暂不可用");
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(imageQuotes.prepare(session.journeyId(),session.scopedUserId(),selector));}
        catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new ErrorView("IMAGE_QUOTE_CHANGED",invalid.getMessage()));}
    }

    @PostMapping(path = "/api/storefront/photo-drafts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseBody
    public ResponseEntity<?> photoDraft(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                        @RequestHeader(name = "X-Storefront-Request-ID", required = false) String draftId,
                                        @RequestParam(name = "images", required = false) List<MultipartFile> uploads,
                                        @RequestParam(name = "photoPurpose", required = false) String photoPurpose,
                                        HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        List<MultipartFile> files = uploads == null ? List.of() : uploads.stream()
                .filter(file -> file != null && !file.isEmpty()).toList();
        if (!files.isEmpty() && !photoConsents.isGranted(session.journeyId(),
                properties.getPhotoProcessingConsentVersion())) return photoConsentRequired();
        if (files.isEmpty() || files.size() > MAX_IMAGES) return badRequest("请上传 1 到 12 张照片");
        long total = 0;
        List<AiImage> images = new ArrayList<>();
        try {
            for (MultipartFile file : files) {
                if (file.getSize() > MAX_IMAGE_BYTES) return badRequest("单张照片不能超过 5 MiB");
                byte[] bytes = file.getBytes();
                total += bytes.length;
                if (total > MAX_TOTAL_BYTES) return badRequest("照片总大小不能超过 10 MiB");
                images.add(new AiImage(ILinkMediaDownloader.detectMediaType(bytes), bytes, AiImage.Detail.AUTO));
            }
        } catch (IOException | ILinkMediaDownloader.MediaProcessingException failure) {
            return badRequest("照片读取失败，请选择 JPEG、PNG 或 WebP 文件");
        }
        StorefrontPhotoPurpose purpose;
        try { purpose = StorefrontPhotoPurpose.parse(photoPurpose); }
        catch (IllegalArgumentException invalid) { return badRequest("照片用途无效，请重新选择"); }
        if (purpose != StorefrontPhotoPurpose.AUTO && images.size() != 1) return badRequest("请单独上传一张人物全身照");
        try { return ResponseEntity.accepted().body(drafts.create(session, draftId, images, purpose)); }
        catch (StorefrontPhotoDraftService.DraftFailure failure) {
            return ResponseEntity.status(failure.status()).body(new ErrorView(failure.code(), failure.publicMessage()));
        }
    }

    @PostMapping(path = "/api/storefront/photo-drafts/{draftId}/text", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> photoDraftText(@PathVariable String draftId,
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            @RequestBody(required = false) DraftText body, HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        try { return ResponseEntity.accepted().body(drafts.appendText(session, draftId,
                body == null ? "" : body.text())); }
        catch (StorefrontPhotoDraftService.DraftFailure failure) {
            return ResponseEntity.status(failure.status()).body(new ErrorView(failure.code(), failure.publicMessage()));
        }
    }

    @GetMapping("/api/storefront/photo-drafts/active")
    @ResponseBody
    public ResponseEntity<?> activePhotoDraft(
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drafts.active(session.journeyId()));
    }

    @GetMapping("/api/storefront/photo-drafts/latest")
    @ResponseBody
    public ResponseEntity<?> latestPhotoDraft(
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drafts.latest(session.journeyId()));
    }

    @GetMapping("/api/storefront/photo-drafts/{draftId}")
    @ResponseBody
    public ResponseEntity<?> photoDraftStatus(@PathVariable String draftId,
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        var found = drafts.get(session.journeyId(), draftId);
        return found == null ? ResponseEntity.notFound().build()
                : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found);
    }

    @GetMapping("/api/storefront/person-photo")
    @ResponseBody
    public ResponseEntity<?> personPhoto(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                        HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(personPhotos == null
                ? new StorefrontPersonPhotoService.View(false, false, "", "", "")
                : personPhotos.view(session.journeyId(), session.scopedUserId()));
    }

    @PostMapping(path = "/api/storefront/messages/from-current-photo", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> reusePhoto(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                       @RequestHeader(name = "X-Storefront-Request-ID", required = false) String requestId,
                                       @RequestBody ReusePhotoRequest body, HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        if (!photoConsents.isGranted(session.journeyId(), properties.getPhotoProcessingConsentVersion()))
            return photoConsentRequired();
        if (personPhotos == null || body == null || body.photoId() == null) return badRequest("请先拍摄或上传照片");
        try {
            AiImage image = personPhotos.original(session.journeyId(), session.scopedUserId(), body.photoId());
            var queued = messages.enqueue(session.journeyId(), session.scopedUserId(), requestId,
                    "", StorefrontScenario.MY_CLOTHES, List.of(image));
            return operationAccepted(queued);
        } catch (IllegalArgumentException stale) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView("PHOTO_CHANGED", "照片已变化或失效，请重新确认"));
        }
    }

    public record ReusePhotoRequest(String photoId) { }

    private StorefrontSelectionAdvanceService selectionAdvance;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSelectionAdvance(StorefrontSelectionAdvanceService value) { selectionAdvance=value; }

    @GetMapping("/api/storefront/actions/board-state")
    @ResponseBody
    public ResponseEntity<?> boardState(
            @RequestHeader(name=StorefrontController.CSRF_HEADER,required=false) String csrf,HttpServletRequest request) {
        Session session=requireActiveJourney(request,csrf);
        if(session==null)return unauthorized();
        var value=selectionAdvance==null?null:turns.latestBoard(session.journeyId(),selectionAdvance.currentBoardIdentity(session.scopedUserId()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value==null?java.util.Map.of():OperationView.from(value));
    }

    @PostMapping(path = "/api/storefront/actions/select", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> select(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                    @RequestHeader(name = "X-Storefront-Request-ID", required = false) String requestId,
                                    @RequestBody(required = false) SelectRequest body, HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        if (body == null || body.action() == null) return badRequest("候选信息不完整，请重新选择");
        boolean outfit = List.of("PERSONAL_OUTFIT", "EXTERNAL_OUTFIT").contains(body.action().type());
        String choice = body.action().ordinal() > 0 ? "选择第 " + body.action().ordinal() + (outfit ? " 套搭配" : " 件候选")
                : outfit ? "选择这套搭配" : "选择这件衣服";
        var userTimeline = new TimelineMessage("user", choice, List.of(), List.of(), "");
        var payload = new SelectPayload(body.action());
        var queued = turns.enqueue(session.journeyId(), requestId, "SELECT",
                StorefrontTurnStore.fingerprint(body.action().toString()), payload, userTimeline);
        return operationAccepted(queued);
    }

    @PostMapping(path = "/api/storefront/actions/prepare", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> prepareAction(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
            @RequestBody(required=false)ActionPreviewRequest body,HttpServletRequest request) {
        Session session=requireActiveJourney(request,csrf);
        if(session==null)return unauthorized();
        if(body==null||actionContexts==null)return badRequest("请选择对应搭配的按钮");
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(actionContexts.prepare(
            session.journeyId(),session.scopedUserId(),body.sourceRequestId(),body.actionId()));}
        catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new ErrorView("ACTION_CONTEXT_CHANGED",invalid.getMessage()));}
    }

    @PostMapping(path = "/api/storefront/actions/workflow", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> workflow(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                      @RequestHeader(name = "X-Storefront-Request-ID", required = false) String requestId,
                                      @RequestBody(required = false) WorkflowRequest body, HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        String actionId = body == null ? null : body.actionId();
        String normalizedActionId = actionId == null ? "" : actionId.strip();
        var userTimeline = new TimelineMessage("user", LocalChatWorkflowActionService.displayLabel(actionId),
                List.of(), List.of(), normalizedActionId.isBlank() ? "" : "WORKFLOW:" + normalizedActionId);
        var payload = body==null?new WorkflowPayload(actionId):new WorkflowPayload(actionId,body.sourceRequestId(),body.contextToken(),body.confirmHistorical());
        // Replays retain their original idempotent response, even after the action changed selection.
        if(actionContexts!=null&&turns.operation(session.journeyId(),requestId)==null)try {
            actionContexts.validate(session.journeyId(),session.scopedUserId(),payload);
        }catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new ErrorView(StorefrontActionContextService.errorCode(invalid),invalid.getMessage()));}
        var queued = turns.enqueue(session.journeyId(), requestId, "WORKFLOW",
                StorefrontTurnStore.fingerprint(payload.toString()), payload, userTimeline);
        return operationAccepted(queued);
    }

    @GetMapping("/api/storefront/requests/{requestId}")
    @ResponseBody
    public ResponseEntity<?> operation(@PathVariable String requestId,
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        var found = turns.operation(session.journeyId(), requestId);
        if (found == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(OperationView.from(found));
    }

    @GetMapping("/api/storefront/requests/active")
    @ResponseBody
    public ResponseEntity<?> activeOperations(
            @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
            HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(turns.activeOperations(session.journeyId()).stream().map(OperationView::from).toList());
    }

    private static ResponseEntity<?> operationAccepted(StorefrontTurnStore.OperationSnapshot operation) {
        if (operation == null || "INVALID".equals(operation.state()))
            return ResponseEntity.badRequest().body(new ErrorView("INVALID_REQUEST_ID", "请求编号无效"));
        if ("CONFLICT".equals(operation.state()))
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new ErrorView("REQUEST_CONFLICT", "请求编号已用于其他内容"));
        if ("FULL".equals(operation.state()))
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(new ErrorView("REQUEST_QUEUE_FULL", "当前有较多操作正在处理，请稍等片刻后再试"));
        if ("QUEUED".equals(operation.state()) || "RUNNING".equals(operation.state()))
            return ResponseEntity.accepted().body(OperationView.from(operation));
        int status = operation.httpStatus() == null ? 503 : operation.httpStatus();
        return ResponseEntity.status(status).body(operation.response());
    }

    private static ResponseEntity<?> photoConsentRequired() {
        return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED)
                .body(new ErrorView("PHOTO_CONSENT_REQUIRED", "请先阅读并确认照片 AI 处理说明"));
    }

    @GetMapping("/api/storefront/timeline")
    @ResponseBody
    public ResponseEntity<?> timeline(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                      HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(turns.timeline(session.journeyId()));
    }

    @GetMapping("/api/storefront/events")
    @ResponseBody
    public ResponseEntity<?> events(@RequestParam(defaultValue = "0") long after,
                                    @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                    HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        var batch = events.after(session.scopedUserId(), Math.max(0, after));
        var origins = turns.eventOrigins(session.journeyId(), session.scopedUserId(),
                batch.stream().map(LocalChatEventStore.LocalChatEvent::taskId).distinct().toList());
        var values = batch.stream()
                .map(event -> new EventView(event.id(), event.type(), event.taskId(), event.text(),
                        event.assetId().isBlank() ? "" : "/api/storefront/assets/" + event.assetId()
                                + "/" + event.assetVersion(), event.createdAt().toString(),
                        completionActions(session.scopedUserId(), event.taskId()),
                        origins.getOrDefault(event.taskId(), ""))).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(values);
    }

    @GetMapping("/api/storefront/assets/{assetId}/{version}")
    @ResponseBody
    public ResponseEntity<?> asset(@PathVariable String assetId, @PathVariable int version,
                                   @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                   HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return readAsset(session.scopedUserId(), assetId, version);
    }

    @GetMapping("/api/storefront/timeline-assets/{assetId}/{version}")
    @ResponseBody
    public ResponseEntity<?> timelineAsset(@PathVariable String assetId, @PathVariable int version,
                                           @RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                           HttpServletRequest request) {
        Session session = requireActiveJourney(request, csrf);
        if (session == null) return unauthorized();
        return readAsset(timelineUser(session), assetId, version);
    }

    private ResponseEntity<?> readAsset(String userId, String assetId, int version) {
        return assets.find(userId, assetId, version)
                .map(asset -> {
                    byte[] bytes = assets.readBytes(asset);
                    if (bytes == null || bytes.length == 0) return ResponseEntity.notFound().build();
                    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                            .header("X-Content-Type-Options", "nosniff")
                            .contentType(MediaType.parseMediaType(asset.mediaType()))
                            .body(new ByteArrayResource(bytes));
                }).orElseGet(() -> ResponseEntity.notFound().build());
    }

    private List<LocalChatController.AttachmentView> persistReplyAttachments(Session session, String requestId,
                                              List<LocalChatController.AttachmentView> source) {
        List<LocalChatController.AttachmentView> saved = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++) {
            var attachment = source.get(index);
            if (!attachment.mediaType().startsWith("image/") || attachment.dataUrl() == null
                    || !attachment.dataUrl().contains(",")) continue;
            byte[] bytes = Base64.getDecoder().decode(attachment.dataUrl().substring(
                    attachment.dataUrl().indexOf(',') + 1));
            saved.add(timelineAttachment(session, requestId, "assistant", index, attachment.name(),
                    attachment.mediaType(), bytes, attachment.selectionRank(), attachment.selectionAction()));
        }
        return saved;
    }

    private LocalChatController.AttachmentView timelineAttachment(Session session, String requestId,
                                                  String role, int index, String name, String mediaType,
                                                  byte[] bytes, int rank, SelectionAction action) {
        var stored = assets.saveIncomingIdempotent(timelineUser(session), name, bytes, mediaType,
                requestId + ":" + role + ":" + index);
        return new LocalChatController.AttachmentView(name, mediaType,
                "/api/storefront/timeline-assets/" + stored.assetId() + "/" + stored.version(), rank, action);
    }

    private static String timelineUser(Session session) { return "storefront-timeline:" + session.journeyId(); }

    private Session requireActiveJourney(HttpServletRequest request, String csrf) {
        String raw = StorefrontController.cookie(request, StorefrontController.SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return null;
        Session session = identities.current(raw,
                StorefrontController.cookie(request, StorefrontController.DEVICE_COOKIE)).orElse(null);
        return session != null && session.journey().active(java.time.Instant.now()) ? session : null;
    }

    private static ResponseEntity<ErrorView> unauthorized() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("JOURNEY_NOT_ACTIVE", "当前穿搭任务已失效，请重新开始"));
    }

    private static ResponseEntity<ErrorView> badRequest(String message) {
        return ResponseEntity.badRequest().body(new ErrorView("INVALID_REQUEST", message));
    }

    public record SelectRequest(SelectionAction action) { }
    public record ActionPreviewRequest(String actionId,String sourceRequestId) { }
    public record WorkflowRequest(String actionId,String sourceRequestId,String contextToken,boolean confirmHistorical) {
        public WorkflowRequest(String actionId){this(actionId,"","",false);}
    }
    public record WorkflowPayload(String actionId,String sourceRequestId,String contextToken,boolean confirmHistorical) {
        public WorkflowPayload(String actionId){this(actionId,"","",false);}
    }
    public record SelectPayload(SelectionAction action) { }
    public record OperationView(String requestId, String state, Integer httpStatus, Object response,Object progress) {
        public OperationView(String requestId,String state,Integer httpStatus,Object response){this(requestId,state,httpStatus,response,null);}
        static OperationView from(StorefrontTurnStore.OperationSnapshot value) {
            return new OperationView(value.requestId(), value.state(), value.httpStatus(), value.response(),value.progress());
        }
    }
    public record DraftText(String text) { }
    public record SelectView(boolean accepted, String message,
                             List<LocalChatCandidateActionService.QuickAction> nextActions,
                             LocalChatController.MessageView reply, String backgroundRequestId) {
        public SelectView(boolean accepted,String message,List<LocalChatCandidateActionService.QuickAction> nextActions,
                          LocalChatController.MessageView reply) {
            this(accepted,message,nextActions,reply,"");
        }
        public SelectView(boolean accepted, String message, List<LocalChatCandidateActionService.QuickAction> nextActions) {
            this(accepted, message, nextActions, null);
        }
    }
    public record WorkflowView(boolean accepted, String message, LocalChatController.MessageView reply,
                               List<LocalChatCandidateActionService.QuickAction> actions) {
        public WorkflowView(boolean accepted, String message, LocalChatController.MessageView reply) {
            this(accepted, message, reply, List.of());
        }
        public WorkflowView {
            actions = actions == null ? List.of() : List.copyOf(actions);
        }
    }
    public record EventView(long id, String kind, String taskId, String text, String imageUrl, String createdAt,
                            List<LocalChatCandidateActionService.QuickAction> actions, String sourceRequestId) { }
    public record ErrorView(String code, String message) { }
    public record TimelineMessage(String role,String text,List<?> attachments,List<?> actions,String meta,StorefrontImageQuoteService.View quote,List<StorefrontImageQuoteService.View> quotes) {
        public TimelineMessage(String role,String text,List<?> attachments,List<?> actions,String meta,StorefrontImageQuoteService.View quote){this(role,text,attachments,actions,meta,quote,List.of());}
        public TimelineMessage(String role,String text,List<?> attachments,List<?> actions,String meta){this(role,text,attachments,actions,meta,null);}
        public TimelineMessage{quotes=quotes==null?List.of():List.copyOf(quotes);}
    }
}
