package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.service.ILinkMediaDownloader;
import com.example.ykdsummer.bot.service.ILinkReply;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;

@Controller
@ConditionalOnProperty(prefix = "app.local-chat", name = "enabled", havingValue = "true")
public class LocalChatController {
    private static final String SESSION_COOKIE = "YKD_LOCAL_CHAT_ID";
    private static final long SESSION_TTL_SECONDS = 6L * 60 * 60;
    private static final int MAX_IMAGES = 12;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 10L * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LocalChatIngressService ingress;
    private final LocalImageAssetStore imageAssets;
    private final LocalChatEventStore events;
    private final LocalChatCandidateActionService candidateActions;
    private final LocalChatWorkflowActionService workflowActions;
    private final LocalChatSessionStore sessions;
    private final LocalChatProperties properties;

    public LocalChatController(LocalChatIngressService ingress, LocalImageAssetStore imageAssets,
                               LocalChatEventStore events, LocalChatCandidateActionService candidateActions,
                               LocalChatWorkflowActionService workflowActions,
                               LocalChatSessionStore sessions, LocalChatProperties properties) {
        this.ingress = ingress;
        this.imageAssets = imageAssets;
        this.events = events;
        this.candidateActions = candidateActions;
        this.workflowActions = workflowActions;
        this.sessions = sessions;
        this.properties = properties;
    }

    @GetMapping("/local-chat")
    public String redirectToWorkbench() {
        return "redirect:/local-chat/";
    }

    @GetMapping("/local-chat/")
    public String workbench() {
        return "forward:/local-chat/index.html";
    }

    @GetMapping("/api/local-chat/session")
    @ResponseBody
    public SessionView session(HttpServletRequest request, HttpServletResponse response) {
        Instant now = Instant.now();
        String token = readSessionCookie(request);
        String keyHash = token == null ? "" : hash(token);
        LocalChatSessionStore.Session current = token == null ? null : sessions.active(keyHash, now).orElse(null);
        if (current == null) {
            token = randomToken();
            keyHash = hash(token);
            String userId = "local-web:" + UUID.randomUUID();
            sessions.create(keyHash, userId, now, now.plusSeconds(SESSION_TTL_SECONDS));
        } else if (!sessions.touch(keyHash, now, now.plusSeconds(SESSION_TTL_SECONDS))) {
            token = randomToken();
            keyHash = hash(token);
            sessions.create(keyHash, "local-web:" + UUID.randomUUID(), now, now.plusSeconds(SESSION_TTL_SECONDS));
        }
        setSessionCookie(response, token);
        String csrf = csrfToken(token);
        return new SessionView(csrf, MAX_IMAGES, MAX_IMAGE_BYTES, MAX_TOTAL_BYTES);
    }

    @RequestMapping(path = "/api/local-chat/messages", method = org.springframework.web.bind.annotation.RequestMethod.POST,
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseBody
    public ResponseEntity<?> send(@RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
                                  @RequestParam(name = "text", required = false) String text,
                                  @RequestParam(name = "images", required = false) List<MultipartFile> uploads,
                                  HttpServletRequest request, HttpServletResponse response) {
        String userId = requireSession(request, response, csrf);
        if (userId == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView("会话校验失败，请刷新页面"));
        String prompt = text == null ? "" : text.strip();
        List<MultipartFile> files = uploads == null ? List.of() : uploads.stream()
                .filter(file -> file != null && !file.isEmpty()).toList();
        if (prompt.isBlank() && files.isEmpty()) {
            return ResponseEntity.badRequest().body(new ErrorView("请先写一句话或选择图片"));
        }
        if (files.size() > MAX_IMAGES) return ResponseEntity.badRequest().body(new ErrorView("一次最多上传 12 张图片"));

        List<AiImage> images = new ArrayList<>(files.size());
        long total = 0;
        try {
            for (MultipartFile upload : files) {
                if (upload.getSize() > MAX_IMAGE_BYTES) {
                    return ResponseEntity.badRequest().body(new ErrorView("单张图片不能超过 5 MiB"));
                }
                byte[] bytes = upload.getBytes();
                total += bytes.length;
                if (total > MAX_TOTAL_BYTES) {
                    return ResponseEntity.badRequest().body(new ErrorView("图片总大小不能超过 10 MiB"));
                }
                images.add(new AiImage(ILinkMediaDownloader.detectMediaType(bytes), bytes, AiImage.Detail.AUTO));
            }
        } catch (IOException | ILinkMediaDownloader.MediaProcessingException failure) {
            return ResponseEntity.badRequest().body(new ErrorView("图片读取失败，请选择 JPEG、PNG 或 WebP 文件"));
        }

        ILinkReply reply;
        try {
            reply = ingress.submit(userId, prompt, images);
        } catch (RuntimeException failure) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new ErrorView("这次请求暂时没有完成，可以保留当前对话后重试"));
        }
        return ResponseEntity.ok(view(reply));
    }

    @RequestMapping(path = "/api/local-chat/actions/select",
            method = org.springframework.web.bind.annotation.RequestMethod.POST,
            consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> selectCandidate(
            @RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
            @RequestBody(required = false) SelectionRequest request,
            HttpServletRequest servletRequest, HttpServletResponse response
    ) {
        String userId = requireSession(servletRequest, response, csrf);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView("会话校验失败，请刷新页面"));
        }
        if (request == null || request.action() == null) {
            return ResponseEntity.badRequest().body(new ErrorView("候选操作信息不完整，请重新选择"));
        }
        LocalChatCandidateActionService.Result result = candidateActions.select(userId, request.action());
        return ResponseEntity.status(result.accepted() ? HttpStatus.OK : HttpStatus.CONFLICT)
                .body(new ActionView(result.accepted(), result.text(), result.nextActions()));
    }

    @org.springframework.web.bind.annotation.PostMapping(path = "/api/local-chat/actions/workflow",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<?> continueWorkflow(
            @RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
            @RequestBody(required = false) WorkflowActionRequest request,
            HttpServletRequest servletRequest, HttpServletResponse response
    ) {
        String userId = requireSession(servletRequest, response, csrf);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView("会话校验失败，请刷新页面"));
        }
        LocalChatWorkflowActionService.Result result = workflowActions.execute(userId,
                request == null ? null : request.actionId());
        WorkflowActionView body = new WorkflowActionView(result.accepted(), result.message(),
                result.reply() == null ? null : view(result.reply()));
        return ResponseEntity.status(result.statusCode()).body(body);
    }

    @org.springframework.web.bind.annotation.PostMapping("/api/local-chat/conversation")
    @ResponseBody
    public ResponseEntity<?> newConversation(@RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
                                             HttpServletRequest request, HttpServletResponse response) {
        String userId = requireSession(request, response, csrf);
        if (userId == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView("会话校验失败，请刷新页面"));
        ingress.startNewConversation(userId);
        events.clear(userId);
        return ResponseEntity.ok(new NewConversationView(
                "新对话已开始。长期偏好和已保存的衣物会保留。"));
    }

    @GetMapping("/api/local-chat/events")
    @ResponseBody
    public ResponseEntity<?> events(@RequestParam(defaultValue = "0") long after,
                                    @RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
                                    HttpServletRequest request, HttpServletResponse response) {
        String userId = requireSession(request, response, csrf);
        if (userId == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView("会话校验失败，请刷新页面"));
        List<EventView> values = events.after(userId, Math.max(0, after)).stream()
                .map(event -> new EventView(event.id(), event.type(), event.taskId(), event.text(),
                        event.assetId().isBlank() ? "" : "/api/local-chat/assets/" + event.assetId()
                                + "/" + event.assetVersion(), event.createdAt().toString()))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(values);
    }

    @GetMapping("/api/local-chat/assets/{assetId}/{version}")
    @ResponseBody
    public ResponseEntity<?> asset(@PathVariable String assetId, @PathVariable int version,
                                   @RequestHeader(name = "X-Local-Chat-CSRF", required = false) String csrf,
                                   HttpServletRequest request, HttpServletResponse response) {
        String userId = requireSession(request, response, csrf);
        if (userId == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return imageAssets.find(userId, assetId, version)
                .map(asset -> {
                    byte[] bytes = imageAssets.readBytes(asset);
                    if (bytes == null || bytes.length == 0) return ResponseEntity.notFound().build();
                    MediaType mediaType = MediaType.parseMediaType(asset.mediaType());
                    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                            .header("X-Content-Type-Options", "nosniff")
                            .contentType(mediaType).body(new ByteArrayResource(bytes));
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private String requireSession(HttpServletRequest request, HttpServletResponse response, String suppliedToken) {
        String token = readSessionCookie(request);
        if (token == null || suppliedToken == null) return null;
        String keyHash = hash(token);
        Instant now = Instant.now();
        LocalChatSessionStore.Session session = sessions.active(keyHash, now).orElse(null);
        if (session == null || !MessageDigest.isEqual(csrfToken(token).getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8))) return null;
        if (!sessions.touch(keyHash, now, now.plusSeconds(SESSION_TTL_SECONDS))) return null;
        setSessionCookie(response, token);
        return session.scopedUserId();
    }

    private static String readSessionCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (SESSION_COOKIE.equals(cookie.getName())) {
                String value = cookie.getValue();
                return value != null && value.matches("[A-Za-z0-9_-]{40,64}") ? value : null;
            }
        }
        return null;
    }

    private void setSessionCookie(HttpServletResponse response, String token) {
        org.springframework.http.ResponseCookie cookie = org.springframework.http.ResponseCookie.from(SESSION_COOKIE, token)
                .httpOnly(true).secure(properties.isSecureCookie()).sameSite("Strict")
                .path("/api/local-chat").maxAge(SESSION_TTL_SECONDS).build();
        response.addHeader("Set-Cookie", cookie.toString());
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String csrfToken(String token) {
        try {
            byte[] key = Base64.getUrlDecoder().decode(token);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] value = mac.doFinal("ykd-local-chat-csrf-v1".getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            throw new IllegalStateException("Unable to create local chat CSRF token", failure);
        }
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public static MessageView view(ILinkReply reply) {
        if (reply instanceof ILinkReply.Text text) return new MessageView("TEXT", text.value(), List.of());
        if (reply instanceof ILinkReply.Image image) return new MessageView("IMAGE", image.followUpText(),
                List.of(imageAttachment(image.bytes(), image.description(), image.selectionRank(),
                        image.selectionAction())));
        if (reply instanceof ILinkReply.ImageBatch batch) {
            List<byte[]> images = batch.images();
            List<AttachmentView> attachments = new ArrayList<>(images.size());
            for (int index = 0; index < images.size(); index++) {
                attachments.add(imageAttachment(images.get(index), batch.imageDescriptions().get(index),
                        batch.selectionRanks().get(index), batch.selectionActions().get(index)));
            }
            return new MessageView("IMAGE", batch.followUpText(), attachments);
        }
        if (reply instanceof ILinkReply.AudioFile audio) return new MessageView("FILE", "已生成语音文件：" + audio.fileName(),
                List.of(attachment("audio/mpeg", audio.bytes(), audio.fileName())));
        if (reply instanceof ILinkReply.DocumentFile file) return new MessageView("FILE", file.followUpText(),
                List.of(attachment("application/octet-stream", file.bytes(), file.fileName())));
        return new MessageView("TEXT", "本轮没有可展示的回复。", List.of());
    }

    private static AttachmentView attachment(String mime, byte[] bytes, String name) {
        return new AttachmentView(name, mime,
                "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes), 0, null);
    }

    private static AttachmentView imageAttachment(byte[] bytes, String name, int selectionRank,
                                                   SelectionAction selectionAction) {
        String mime = ILinkMediaDownloader.detectMediaType(bytes);
        String displayName = name == null || name.isBlank() ? "结果图片" : name;
        return new AttachmentView(displayName, mime,
                "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes), selectionRank,
                selectionAction);
    }

    public record SessionView(String csrfToken, int maxImages, long maxImageBytes, long maxTotalBytes) { }
    public record ErrorView(String message) { }
    public record SelectionRequest(SelectionAction action) { }
    public record ActionView(boolean accepted, String message,
                             List<LocalChatCandidateActionService.QuickAction> nextActions) { }
    public record WorkflowActionRequest(String actionId) { }
    public record WorkflowActionView(boolean accepted, String message, MessageView reply) { }
    public record NewConversationView(String message) { }
    public record MessageView(String kind, String text, List<AttachmentView> attachments,
                              List<LocalChatCandidateActionService.QuickAction> actions) {
        public MessageView(String kind, String text, List<AttachmentView> attachments) {
            this(kind, text, attachments, List.of());
        }
        public MessageView {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            actions = actions == null ? List.of() : List.copyOf(actions);
        }
    }
    public record AttachmentView(String name, String mediaType, String dataUrl, int selectionRank,
                                 SelectionAction selectionAction,com.example.ykdsummer.fashion.domain.FashionCandidateSnapshot candidateSnapshot) {
        public AttachmentView(String name,String mediaType,String dataUrl,int selectionRank,SelectionAction selectionAction){this(name,mediaType,dataUrl,selectionRank,selectionAction,null);}
    }
    public record EventView(long id, String kind, String taskId, String text, String imageUrl, String createdAt) { }

}
