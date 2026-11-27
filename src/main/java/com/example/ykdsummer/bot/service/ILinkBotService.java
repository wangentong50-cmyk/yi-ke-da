package com.example.ykdsummer.bot.service;

import com.example.ykdsummer.admin.config.AdminWebProperties;
import com.example.ykdsummer.bot.config.ILinkProperties;
import com.example.ykdsummer.bot.config.VideoProcessingProperties;
import com.example.ykdsummer.bot.message.ILinkMessageDeduplicator;
import com.example.ykdsummer.bot.message.ILinkMessageType;
import com.example.ykdsummer.bot.message.ILinkQuotedMessageExtractor;
import com.example.ykdsummer.bot.message.RecentMessageIds;
import com.example.ykdsummer.bot.runtime.ILinkDeliveryAudit;
import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.bot.runtime.ILinkRuntimeState;
import com.example.ykdsummer.bot.session.ILinkSessionStore;
import com.example.ykdsummer.bot.video.ILinkVideoDownloader;
import com.example.ykdsummer.fashion.application.FashionSentArtifactBindingService;
import com.example.ykdsummer.common.concurrent.GracefulExecutorShutdown;
import com.example.ykdsummer.persistence.JdbcILinkInboxDispatcher;
import com.example.ykdsummer.persistence.JdbcILinkInboxStore;
import com.example.ykdsummer.persistence.JdbcILinkOutboxService;
import io.github.morningwn.client.ILinkBot;
import io.github.morningwn.client.ILinkClient;
import io.github.morningwn.client.ILinkClientConfig;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.WeixinMessage;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.DependsOn;

import java.util.List;
import java.util.Objects;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * iLink 的主业务编排类：管理 SDK 生命周期，把收到的消息交给命令/AI 回复服务。
 *
 * <p>建议按下面顺序阅读：</p>
 * <ol>
 *     <li>{@link #start()}：Spring 启动后创建 SDK 客户端；</li>
 *     <li>{@code startAutoPull(this::handleInboundMessage)}：SDK 在后台长轮询微信消息；</li>
 *     <li>{@link #handleInboundMessage(WeixinMessage)}：SDK 每收到一条消息就回调本项目；</li>
 *     <li>本项目分类、去重，交给 {@link ILinkReplyService} 决定回复内容；</li>
 *     <li>再调用 SDK 的 {@code replyText} 把统一的文字回复发回微信；</li>
 *     <li>{@link #stop()}：Spring 关闭时释放 SDK 的轮询线程和网络资源。</li>
 * </ol>
 *
 * <p><strong>边界：</strong>HTTP 请求、协议序列化、鉴权、getupdates 长轮询和 sendmessage
 * 请求由第三方 Java SDK 封装；是否回复、回复什么以及图片/语音如何进入 AI，主要由
 * {@link ILinkReplyService} 决定，本类负责把这些步骤串起来。</p>
 */
@Service
@DependsOn("productionReliabilityGuard")
public class ILinkBotService {

    private static final Logger log = LoggerFactory.getLogger(ILinkBotService.class);
    /** Redis 未启用或暂时不可用时，本地最多记住 1000 个近期 messageId。 */
    private static final int RECENT_MESSAGE_WINDOW = 1_000;

    /** 启动时只接受最近两分钟的消息，避免恢复旧游标后回复很久以前的历史消息。 */
    private static final long STARTUP_MESSAGE_GRACE_MS = 120_000;
    private static final String VIDEO_QUEUE_BUSY_REPLY = "当前视频任务较多，请稍后重试";
    private static final String TEXT_QUEUE_BUSY_REPLY = "当前对话任务较多，请稍后重试";
    private static final int TEXT_EXECUTOR_PARTITIONS = 8;

    private final ILinkProperties settings;
    private final ILinkSessionStore sessionStore;
    private final ILinkRuntimeState runtimeState;
    private final ILinkDeliveryAudit deliveryAudit;
    private final ILinkReplyContextStore replyContexts;
    private final ILinkReplyService replyService;
    private final ILinkMessageRateLimiter rateLimiter;
    private final ILinkMediaDownloader mediaDownloader;
    private final ILinkFileDownloader fileDownloader;
    private final ILinkVideoDownloader videoDownloader;
    private final RecentMessageIds recentMessageIds = new RecentMessageIds(RECENT_MESSAGE_WINDOW);
    private final long startedAtMs = System.currentTimeMillis();
    private volatile ILinkMessageDeduplicator messageDeduplicator;
    private volatile FashionSentArtifactBindingService sentArtifactBindings;
    private volatile JdbcILinkInboxStore durableInbox;
    private volatile JdbcILinkInboxDispatcher inboxDispatcher;
    private volatile JdbcILinkOutboxService durableOutbox;
    private volatile AutoCloseable inboxRegistration;
    private final ILinkSendCoordinator sendCoordinator = new ILinkSendCoordinator();

    /**
     * 8 条文字队列。相同用户总是进入同一条单线程队列，因此文字消息严格保持提交顺序；
     * 不同用户通常可以并行处理；每条队列都有等待上限，慢模型不会造成无限堆积。
     */
    private final ExecutorService[] textReplyExecutors;

    /**
     * 视频下载、FFmpeg 解码和多图模型调用都比较重，因此只允许一个任务执行，并限制等待数量。
     * AbortPolicy 会在队列满时抛出 RejectedExecutionException，让用户收到“稍后重试”。
     */
    private final ExecutorService videoReplyExecutor;

    /** 当前 SDK 客户端；volatile 让 HTTP 线程和 SDK 回调线程看到最新引用。 */
    private volatile ILinkBot bot;
    /** 与 ILinkBot 共用的底层客户端，供图片、文件和视频从腾讯 CDN 下载解密。 */
    private volatile ILinkClient lowLevelClient;
    /** When the administrator site is enabled, managed instances own their own SDK clients instead. */
    private volatile boolean managedInstanceMode;
    private final AtomicBoolean stopping = new AtomicBoolean();

    public ILinkBotService(
            ILinkProperties settings,
            ILinkSessionStore sessionStore,
            ILinkRuntimeState runtimeState,
            ILinkDeliveryAudit deliveryAudit,
            ILinkReplyService replyService,
            ILinkMessageRateLimiter rateLimiter,
            ILinkMediaDownloader mediaDownloader,
            ILinkFileDownloader fileDownloader,
            ILinkVideoDownloader videoDownloader,
            VideoProcessingProperties videoProperties
    ) {
        this(settings, sessionStore, runtimeState, deliveryAudit, replyService, rateLimiter, mediaDownloader,
                fileDownloader, videoDownloader, videoProperties, new ILinkReplyContextStore());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ILinkBotService(
            ILinkProperties settings,
            ILinkSessionStore sessionStore,
            ILinkRuntimeState runtimeState,
            ILinkDeliveryAudit deliveryAudit,
            ILinkReplyService replyService,
            ILinkMessageRateLimiter rateLimiter,
            ILinkMediaDownloader mediaDownloader,
            ILinkFileDownloader fileDownloader,
            ILinkVideoDownloader videoDownloader,
            VideoProcessingProperties videoProperties,
            ILinkReplyContextStore replyContexts
    ) {
        // 这些对象都由 Spring 创建并传入；构造器本身不会连接腾讯服务器。
        this.settings = settings;
        this.sessionStore = sessionStore;
        this.runtimeState = runtimeState;
        this.deliveryAudit = deliveryAudit;
        this.replyContexts = replyContexts;
        this.replyService = replyService;
        this.rateLimiter = rateLimiter;
        this.mediaDownloader = mediaDownloader;
        this.fileDownloader = fileDownloader;
        this.videoDownloader = videoDownloader;
        this.textReplyExecutors = IntStream.range(0, TEXT_EXECUTOR_PARTITIONS)
                .mapToObj(index -> boundedExecutor(
                        1,
                        settings.getTextQueueCapacity(),
                        "ilink-text-reply-" + index
                ))
                .toArray(ExecutorService[]::new);
        this.videoReplyExecutor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(videoProperties.getQueueCapacity()),
                runnable -> daemonThread(runnable, "ilink-video-reply"),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureManagedInstanceMode(AdminWebProperties properties) {
        managedInstanceMode = properties != null && properties.isEnabled();
    }

    /** Keeps direct unit-test construction working while Spring wires in the Redis-aware guard. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureMessageDeduplicator(ILinkMessageDeduplicator messageDeduplicator) {
        this.messageDeduplicator = messageDeduplicator;
    }

    /** Optional fashion integration; plain iLink deployments can run without the reference dataset. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureSentArtifactBindings(FashionSentArtifactBindingService bindings) {
        this.sentArtifactBindings = bindings;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureDurableInbox(JdbcILinkInboxStore inbox, JdbcILinkInboxDispatcher dispatcher) {
        durableInbox = inbox;
        inboxDispatcher = dispatcher;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureDurableOutbox(JdbcILinkOutboxService outbox) {
        durableOutbox = outbox;
    }

    /**
     * Spring 完成依赖注入后自动调用一次，不需要再在 PowerShell 手动启动第二个程序。
     *
     * <p>如果 {@code ilink.enabled=false}，只跳过 iLink 连接，Spring Web 服务仍然可以运行。</p>
     */
    @PostConstruct
    public void start() {
        if (managedInstanceMode) {
            runtimeState.disabled();
            log.info("Legacy single iLink service is disabled; managed instances own SDK connections");
            return;
        }
        if (!settings.isEnabled()) {
            runtimeState.disabled();
            log.info("iLink is disabled. Set ILINK_ENABLED=true to start QR login.");
            return;
        }

        validateDurableWiring();

        runtimeState.starting();
        stopping.set(false);
        try {
            // 这是 SDK 自己的网络配置对象，本项目只把 application.properties 中的值交给它。
            ILinkClientConfig clientConfig = ILinkClientConfig.builder()
                    .baseUrl(settings.getBaseUrl())
                    .channelVersion(settings.getChannelVersion())
                    .build();

            /*
             * 创建 SDK 客户端，并把 sessionStore 注册为回调。
             * SDK 随后会通过 SessionHandler 自动加载旧会话或生成扫码二维码。
             */
            ILinkClient startedClient = new ILinkClient(clientConfig);
            ILinkBot startedBot = new ILinkBot(startedClient, clientConfig, "ykd-summer", sessionStore);

            // 把上次已确认的消息位置交给 SDK，避免每次重启都从旧消息重新开始。
            startedBot.setGetUpdatesBuf(sessionStore.loadCursor());
            lowLevelClient = startedClient;
            mediaDownloader.attach(startedClient);
            fileDownloader.attach(startedClient);
            videoDownloader.attach(startedClient);
            bot = startedBot;

            /*
             * SDK 从这里启动后台 getupdates 长轮询。
             * this::handleInboundMessage 是 Java 方法引用：每收到一条消息，SDK 就调用下面的
             * handleInboundMessage(message)。这里不是我们自己写 while(true) 循环。
             */
            startedBot.startAutoPull(this::handleInboundMessage);
            if (durableInbox != null && inboxDispatcher != null) {
                inboxRegistration = inboxDispatcher.register("legacy", this::processDurableInbox);
            }
            log.info("iLink long polling started");
        } catch (RuntimeException exception) {
            closeSdkClients();
            runtimeState.failed(safeErrorMessage(exception));
            log.error("Cannot start iLink bot", exception);
        }
    }

    /** Spring 应用停止时自动调用，关闭 SDK，避免后台线程和连接泄漏。 */
    @PreDestroy
    public void stop() {
        stopping.set(true);
        closeInboxRegistration();
        List<ExecutorService> executors = new java.util.ArrayList<>(java.util.Arrays.asList(textReplyExecutors));
        executors.add(videoReplyExecutor);
        GracefulExecutorShutdown.shutdown("ilink-reply", Duration.ofSeconds(30), log, executors);
        closeSdkClients();
    }

    private void closeSdkClients() {
        ILinkBot currentBot = bot;
        ILinkClient currentClient = lowLevelClient;
        bot = null;
        lowLevelClient = null;
        // 先关闭 ILinkBot 的自动拉取，再解除下载器引用，最后关闭共用的 HTTP 客户端。
        if (currentBot != null) {
            currentBot.close();
            log.info("iLink bot stopped");
        }
        mediaDownloader.detach(currentClient);
        fileDownloader.detach(currentClient);
        videoDownloader.detach(currentClient);
        if (currentClient != null) {
            currentClient.close();
        }
    }

    /**
     * @return 当前公开状态；polling 表示 SDK 的自动拉取线程是否正在工作
     */
    public ILinkRuntimeState.Snapshot status() {
        ILinkBot currentBot = bot;
        return runtimeState.snapshot(settings.isEnabled(), currentBot != null && currentBot.isAutoPulling());
    }

    /**
     * 主动发送文字，供 {@code POST /api/ilink/send} 调用。
     *
     * <p>SDK 的 {@code sendText} 会封装 sendmessage 网络请求，但调用者仍要提供目标用户和
     * contextToken。它们应来自真实会话上下文，不能凭空编造，也不应写死到源码。</p>
     */
    public void sendText(String toUserId, String contextToken, String text) {
        ILinkBot currentBot = requireRunningBot();
        requireText(toUserId, "toUserId");
        requireText(contextToken, "contextToken");
        requireText(text, "text");
        sendCoordinator.execute(toUserId, "send-text", () ->
                currentBot.sendText(toUserId, contextToken, text));
        runtimeState.messageSent();
    }

    /** Sends a background image using a previously observed, valid iLink reply context. */
    public void sendImage(String toUserId, String contextToken, byte[] imageBytes) {
        ILinkBot currentBot = requireRunningBot();
        requireText(toUserId, "toUserId");
        requireText(contextToken, "contextToken");
        if (imageBytes == null || imageBytes.length == 0) throw new IllegalArgumentException("imageBytes cannot be blank");
        sendCoordinator.execute(toUserId, "send-image", () ->
                currentBot.sendImage(toUserId, contextToken, imageBytes));
        runtimeState.messageSent();
    }

    /** Sends a background file using a previously observed, valid iLink reply context. */
    public void sendFile(String toUserId, String contextToken, String fileName, byte[] bytes) {
        ILinkBot currentBot = requireRunningBot();
        requireText(toUserId, "toUserId");
        requireText(contextToken, "contextToken");
        requireText(fileName, "fileName");
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("bytes cannot be blank");
        sendCoordinator.execute(toUserId, "send-file", () ->
                currentBot.sendFile(toUserId, contextToken, fileName, bytes));
        runtimeState.messageSent();
    }

    /** 供后台图片任务在完成后主动推送结果，仍使用该用户最近一次有效微信会话上下文。 */
    public void sendGeneratedImage(String toUserId, String contextToken, String taskId, byte[] imageBytes) {
        ILinkBot currentBot = requireRunningBot();
        requireText(toUserId, "toUserId");
        requireText(contextToken, "contextToken");
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("imageBytes cannot be blank");
        }
        try {
            sendCoordinator.execute(toUserId, "send-generated-image", () -> {
                currentBot.sendImage(toUserId, contextToken, imageBytes);
                return null;
            });
            runtimeState.messageSent();
            deliveryAudit.gatewayAccepted(taskId, toUserId, "image", imageBytes.length);
        } catch (RuntimeException exception) {
            runtimeState.messageDeliveryFailed(safeErrorMessage(exception));
            deliveryAudit.failed(taskId, toUserId, "image", imageBytes.length, exception);
            try {
                sendCoordinator.execute(toUserId, "send-image-fallback", () ->
                        currentBot.sendText(toUserId, contextToken,
                                "图片已生成，但自动推送失败。你可以说“把刚才生成的图片再发一次”。"));
                runtimeState.fallbackMessageSent();
                deliveryAudit.fallbackAccepted(taskId, toUserId, "image");
            } catch (RuntimeException fallbackException) {
                log.warn("Could not send image-task fallback, task={}", taskId, fallbackException);
            }
            throw exception;
        }
    }

    /**
     * SDK 的单条入站消息回调，也是本项目最重要的业务入口。
     *
     * <p>{@link WeixinMessage} 是 SDK 已经反序列化好的对象。一条消息可以包含多个
     * {@link MessageItem}，所以代码不能假设只有一段文字。</p>
     *
     * @param message SDK 从 getupdates 响应中解析出的微信消息
     */
    void handleInboundMessage(WeixinMessage message) {
        // 这里只处理普通用户消息；系统事件、状态通知等协议消息直接忽略。
        if (stopping.get() || message == null
                || !Objects.equals(message.messageType(), ProtocolValues.MESSAGE_TYPE_USER)) {
            return;
        }

        // SDK 可能返回 null itemList，先转换为空列表，后面流式处理就不会空指针。
        List<MessageItem> items = message.itemList() == null ? List.of() : message.itemList();

        // 把所有 item 的协议整数类型翻译为可读名称，供状态接口观察。
        String messageTypes = items.stream()
                .filter(Objects::nonNull)
                .map(ILinkMessageType::fromItem)
                .map(Enum::name)
                .distinct()
                .collect(Collectors.joining(","));
        if (ILinkQuotedMessageExtractor.hasReferencedImage(items)) {
            messageTypes = messageTypes.isBlank() ? "QUOTE_IMAGE" : messageTypes + ",QUOTE_IMAGE";
        }
        runtimeState.messageReceived(messageTypes.isBlank() ? ILinkMessageType.UNKNOWN.name() : messageTypes);

        // 记录消息类型，但不记录用户的文字、语音转写或图片内容。
        logNonTextItems(message, items);

        // Production persistence is the SDK cursor boundary: commit the full callback payload first.
        // The dispatcher will recover RECEIVED rows after a restart; duplicates reuse the original row.
        if (durableInboxEnabled()) {
            if (isStaleAtStartup(message)) {
                log.info("Skip stale iLink message {} from before this startup", message.messageId());
                return;
            }
            durableInbox.accept("legacy", message.fromUserId(), message);
            return;
        }

        // 先去重，防止 getupdates 重试时同一 messageId 被再次回复。
        if (!claimInboundMessage(message)) {
            log.info("Skip duplicate iLink message {}", message.messageId());
            return;
        }
        replyContexts.remember(message.fromUserId(), message.contextToken(), contextObservedAt(message));
        // 恢复旧游标时可能短暂拉到历史消息，启动保护期内跳过过旧消息。
        if (isStaleAtStartup(message)) {
            log.info("Skip stale iLink message {} from before this startup", message.messageId());
            return;
        }

        String rateLimitType = rateLimitType(items);
        if (!rateLimiter.tryAcquire(message.fromUserId(), rateLimitType)) {
            log.info("Rate limited iLink message {}, user={}, type={}",
                    message.messageId(), anonymize(message.fromUserId()), rateLimitType);
            replyQueueBusy(message, "消息发送过快，请稍后再试");
            return;
        }

        log.info(
                "Processing iLink message {}, user={}, itemCount={}, types={}",
                message.messageId(),
                anonymize(message.fromUserId()),
                items.size(),
                messageTypes
        );
        /*
         * 从这里开始可能要等待外部 AI 数十秒，必须移交给回复线程池。
         * SDK 的 ilink-auto-pull 线程立即返回，继续维持 getupdates 长轮询连接。
         */
        try {
            List<MessageItem> safeItems = List.copyOf(items);
            /*
             * 用户意图不再由前缀选路。普通文字、语音转写和模型工具规划都按用户 ID
             * 分配到同一文字队列，以便多轮上下文保持顺序。
             */
            boolean videoMessage = replyService.isVideoMessage(safeItems);
            ExecutorService executor = videoMessage
                    ? videoReplyExecutor
                    : textExecutorFor(message.fromUserId());
            executor.execute(() -> processReply(message, safeItems));
            // The local compatibility path queues in memory. Production uses the durable inbox branch above.
        } catch (RejectedExecutionException exception) {
            boolean videoMessage = replyService.isVideoMessage(items);
            String reason = videoMessage ? VIDEO_QUEUE_BUSY_REPLY : TEXT_QUEUE_BUSY_REPLY;
            runtimeState.messageDeliveryFailed(reason);
            log.warn("Could not schedule reply for iLink message {}", message.messageId());
            replyQueueBusy(message, reason);
        }
    }

    private boolean claimInboundMessage(WeixinMessage message) {
        ILinkMessageDeduplicator deduplicator = messageDeduplicator;
        return deduplicator == null
                ? recentMessageIds.claim(message.messageId()) || message.messageId() == null
                : deduplicator.claim("legacy", message.messageId());
    }

    /** 任一有界队列满时直接发送固定提示，不再调用外部 AI。 */
    private boolean replyQueueBusy(WeixinMessage message, String reason) {
        try {
            ILinkBot currentBot = requireRunningBot();
            sendCoordinator.execute(message.fromUserId(), "send-queue-busy", () ->
                    currentBot.replyText(message, reason));
            runtimeState.messageSent();
            return true;
        } catch (RuntimeException exception) {
            log.warn("Could not send queue busy reply for message {}", message.messageId());
            return false;
        }
    }

    private String processDurableInbox(JdbcILinkInboxStore.Claimed claimed) {
        WeixinMessage message = claimed.message();
        if (durableOutbox == null) throw new IllegalStateException("Durable iLink outbox is unavailable");
        if (message == null || message.fromUserId() == null || message.fromUserId().isBlank()) return "FAILED";
        List<MessageItem> items = message.itemList() == null ? List.of() : List.copyOf(message.itemList());
        replyContexts.remember(message.fromUserId(), message.contextToken(), contextObservedAt(message));
        long inboxId = claimed.id();
        if (!durableOutbox.hasParts(inboxId)) {
            ILinkReply reply = rateLimiter.tryAcquire(message.fromUserId(), rateLimitType(items))
                    ? replyService.createReply(message, items, status())
                    : new ILinkReply.Text("消息发送过快，请稍后再试");
            if (replyService.consumeImageAnalysisDeferral()) return "WAITING_IMAGE";
            if (reply == null) return "ACCEPTED";
            durableOutbox.persistReply(inboxId, message.fromUserId(), reply, contextObservedAt(message));
        }
        return sendDurableOutbox(claimed, message, message.fromUserId());
    }

    private String sendDurableOutbox(JdbcILinkInboxStore.Claimed claimed, WeixinMessage message, String userId) {
        JdbcILinkOutboxService outbox = durableOutbox;
        String worker = claimed.leaseOwner();
        while (true) {
            if (!durableInbox.extendLease(claimed.id(), worker, java.time.Instant.now().plus(java.time.Duration.ofMinutes(10)))) {
                return "UNKNOWN";
            }
            var next = outbox.claimNext(claimed.id(), worker, java.time.Instant.now(), message.contextToken());
            if (next.isEmpty()) break;
            JdbcILinkOutboxService.Part part = next.get();
            boolean platformCallStarted = false;
            try {
                if (part.type().equals("IMAGE_FAILURE_NOTICE")) {
                    if (!outbox.hasFailedImage(claimed.id())) {
                        outbox.finish(part, worker, "SKIPPED", null);
                        continue;
                    }
                    ILinkBot currentBot = requireRunningBot();
                    platformCallStarted = true;
                    sendCoordinator.executeOnce(userId, "durable-image-failure-notice", () ->
                            currentBot.replyText(message, "有图片未能上传，请稍后重新发送该图片。"));
                } else if (part.type().equals("TEXT")) {
                    ILinkBot currentBot = requireRunningBot();
                    platformCallStarted = true;
                    sendCoordinator.executeOnce(userId, "durable-reply-text", () ->
                            currentBot.replyText(message, part.content()));
                } else {
                    byte[] bytes = outbox.readAttachment(part, userId);
                    ILinkBot currentBot = requireRunningBot();
                    platformCallStarted = true;
                    sendCoordinator.executeOnce(userId, "durable-reply-" + part.type(), () -> {
                        if (part.type().equals("IMAGE")) {
                            currentBot.sendImage(userId, message.contextToken(), bytes);
                            recordSentFashionImage(message, bytes, part.ordinal());
                        } else {
                            currentBot.sendFile(userId, message.contextToken(), part.content(), bytes);
                        }
                        return null;
                    });
                }
                if (!outbox.finish(part, worker, "PLATFORM_ACCEPTED", null)) return "UNKNOWN";
                runtimeState.messageSent();
            } catch (RuntimeException failure) {
                outbox.finish(part, worker, platformCallStarted ? "UNKNOWN" : "FAILED",
                        safeErrorMessage(failure));
                runtimeState.messageDeliveryFailed(safeErrorMessage(failure));
            }
        }
        return outbox.finalStatus(claimed.id());
    }

    /** 在独立工作线程中调用大模型并发送回复，不阻塞 iLink 长轮询。 */
    private String processReply(WeixinMessage message, List<MessageItem> items) {
        ILinkReply reply = null;
        ILinkBot runningBot = null;
        try {
            reply = replyService.createReply(message, items, status());
            if (reply == null) {
                return "ACCEPTED";
            }
            /*
             * replyText 是 SDK 封装的方法。SDK 会从入站 message 中取得回复目标和
             * contextToken，再发出 sendmessage；本项目只决定回复的文本内容。
            */
            runningBot = requireRunningBot();
            final ILinkReply replyToSend = reply;
            final ILinkBot botToUse = runningBot;
            boolean allPartsAccepted = sendCoordinator.execute(message.fromUserId(), "reply", () -> {
                if (replyToSend instanceof ILinkReply.Text textReply) {
                    if (textReply.value() == null || textReply.value().isBlank()) return false;
                    botToUse.replyText(message, textReply.value());
                } else if (replyToSend instanceof ILinkReply.Image imageReply) {
                    /* 图片上传、sendmessage 和后续说明必须属于同一用户的串行发送序列。 */
                    botToUse.sendImage(message.fromUserId(), message.contextToken(), imageReply.bytes());
                    recordSentFashionImage(message, imageReply.bytes(), 1);
                    if (imageReply.followUpText() != null && !imageReply.followUpText().isBlank()) {
                        botToUse.replyText(message, imageReply.followUpText());
                    }
                } else if (replyToSend instanceof ILinkReply.ImageBatch imageBatch) {
                    String initialText = textBeforeImages(imageBatch.followUpText());
                    boolean initialTextFailed = false;
                    if (!initialText.isBlank()) {
                        try {
                            botToUse.replyText(message, initialText);
                        } catch (RuntimeException textFailure) {
                            initialTextFailed = true;
                            log.warn("Could not send iLink text before image batch", textFailure);
                        }
                    }
                    int displayRank = 1;
                    int failedImages = 0;
                    for (byte[] image : imageBatch.images()) {
                        int rank = displayRank++;
                        try {
                            sendCoordinator.execute(message.fromUserId(), "reply-image-" + rank, () -> {
                                botToUse.sendImage(message.fromUserId(), message.contextToken(), image);
                                return null;
                            });
                            recordSentFashionImage(message, image, rank);
                        } catch (RuntimeException imageFailure) {
                            failedImages++;
                            log.warn("Could not send iLink image; continuing with text, rank={}", rank, imageFailure);
                        }
                    }
                    if (failedImages > 0) {
                        String text = "有 " + failedImages + " 张图片暂时上传失败，但文字结果仍已发送。";
                        try {
                            sendCoordinator.execute(message.fromUserId(), "reply-image-failure-notice",
                                    () -> { botToUse.replyText(message, text); return null; });
                        } catch (RuntimeException textFailure) {
                            log.warn("Could not send iLink image failure notice", textFailure);
                        }
                    }
                    return failedImages == 0 && !initialTextFailed;
                } else if (replyToSend instanceof ILinkReply.AudioFile audioReply) {
                    botToUse.sendFile(message.fromUserId(), message.contextToken(), audioReply.fileName(), audioReply.bytes());
                } else if (replyToSend instanceof ILinkReply.DocumentFile documentReply) {
                    botToUse.sendFile(message.fromUserId(), message.contextToken(),
                            documentReply.fileName(), documentReply.bytes());
                    if (documentReply.followUpText() != null && !documentReply.followUpText().isBlank()) {
                        botToUse.replyText(message, documentReply.followUpText());
                    }
                }
                return true;
            });
            if (allPartsAccepted) {
                deliveryAudit.gatewayAccepted(String.valueOf(message.messageId()), message.fromUserId(), replyType(reply), attachmentBytes(reply));
                runtimeState.messageSent();
                log.info("Replied to iLink message {}", message.messageId());
            } else {
                runtimeState.messageDeliveryFailed("One or more reply parts were not accepted by iLink");
                log.warn("Part of iLink reply failed, message={}", message.messageId());
                return "UNKNOWN";
            }
            return "ACCEPTED";
        } catch (RuntimeException exception) {
            // This in-memory compatibility path logs failures and avoids making the SDK replay the whole batch.
            runtimeState.messageDeliveryFailed(safeErrorMessage(exception));
            deliveryAudit.failed(String.valueOf(message.messageId()), message.fromUserId(), replyType(reply), attachmentBytes(reply), exception);
            log.warn(
                    "Could not reply to iLink message {}; continue so the message cursor can advance",
                    message.messageId(),
                    exception
            );
            sendMediaFailureNotice(runningBot, message, reply);
            return "UNKNOWN";
        }

        }

    private static String textBeforeImages(String value) {
        if (value == null) return "";
        return value.strip()
                .replace("已经一起发给你", "将随后发给你")
                .replace("已一起发给你", "将随后发给你");
    }

    private void recordSentFashionImage(WeixinMessage message, byte[] bytes, int displayRank) {
        FashionSentArtifactBindingService bindings = sentArtifactBindings;
        if (bindings == null) return;
        try {
            bindings.recordSentImage(message.fromUserId(), String.valueOf(message.messageId()), bytes, displayRank);
        } catch (RuntimeException failure) {
            // Binding is observability/identity metadata; it must never turn a successful image send into a failure.
            log.warn("Could not record sent fashion image binding, message={}", message.messageId(), failure);
        }
    }

    /**
     * 附件发送失败后尝试只发一条文字解释。它不重试原附件，避免重复上传或重复扣费；
     * 若文本也失败，审计日志仍保留原始附件失败原因，供下一次真机测试定位。
     */
    private void sendMediaFailureNotice(ILinkBot runningBot, WeixinMessage message, ILinkReply reply) {
        if (runningBot == null || !(reply instanceof ILinkReply.DocumentFile
                || reply instanceof ILinkReply.AudioFile || reply instanceof ILinkReply.Image
                || reply instanceof ILinkReply.ImageBatch)) {
            return;
        }
        String type = reply instanceof ILinkReply.DocumentFile ? "文件"
                : reply instanceof ILinkReply.AudioFile ? "音频文件" : "图片";
        try {
            sendCoordinator.execute(message.fromUserId(), "send-media-failure", () ->
                    runningBot.replyText(message, type + "已在机器人本地生成，但上传或发送到微信失败。请稍后重新执行原请求。"));
            runtimeState.fallbackMessageSent();
            deliveryAudit.fallbackAccepted(String.valueOf(message.messageId()), message.fromUserId(), replyType(reply));
        } catch (RuntimeException fallbackException) {
            log.warn("Could not send iLink media failure notice for message {}", message.messageId(), fallbackException);
        }
    }

    private static String replyType(ILinkReply reply) {
        if (reply instanceof ILinkReply.DocumentFile) return "document";
        if (reply instanceof ILinkReply.AudioFile) return "audio";
        if (reply instanceof ILinkReply.Image) return "image";
        if (reply instanceof ILinkReply.ImageBatch) return "image_batch";
        if (reply instanceof ILinkReply.Text) return "text";
        return "unknown";
    }

    private static int attachmentBytes(ILinkReply reply) {
        if (reply instanceof ILinkReply.DocumentFile document) return document.bytes().length;
        if (reply instanceof ILinkReply.AudioFile audio) return audio.bytes().length;
        if (reply instanceof ILinkReply.Image image) return image.bytes().length;
        if (reply instanceof ILinkReply.ImageBatch images) return images.images().stream().mapToInt(bytes -> bytes.length).sum();
        return 0;
    }

    private static java.time.Instant contextObservedAt(WeixinMessage message) {
        return message.createTimeMs() == null ? java.time.Instant.now()
                : java.time.Instant.ofEpochMilli(message.createTimeMs());
    }

    private void closeInboxRegistration() {
        AutoCloseable registration = inboxRegistration;
        inboxRegistration = null;
        if (registration == null) return;
        try {
            registration.close();
        } catch (Exception failure) {
            log.warn("Could not close legacy iLink inbox registration", failure);
        }
    }

    private boolean durableInboxEnabled() {
        boolean any = durableInbox != null || inboxDispatcher != null || durableOutbox != null;
        if (!any) return false;
        validateDurableWiring();
        return true;
    }

    private void validateDurableWiring() {
        if (durableInbox == null || inboxDispatcher == null || durableOutbox == null) {
            throw new IllegalStateException("Durable iLink inbox/outbox wiring is incomplete");
        }
    }

    private ExecutorService textExecutorFor(String userId) {
        /*
         * 相同 userId 每次算出的 index 相同，所以会进入同一条单线程队列并按顺序执行。
         * 这里只建了 8 条队列，不同用户也可能算到同一个 index；这时他们会共用队列，
         * 但 AiChatService 中的聊天记录仍按真实 userId 分开。
         */
        int index = Math.floorMod(Objects.hashCode(userId), textReplyExecutors.length);
        return textReplyExecutors[index];
    }

    private static String rateLimitType(List<MessageItem> items) {
        boolean hasImage = false;
        boolean hasFile = false;
        boolean hasVoice = false;
        for (MessageItem item : items) {
            if (item == null) {
                continue;
            }
            ILinkMessageType type = ILinkMessageType.fromItem(item);
            if (type == ILinkMessageType.VIDEO) return "video";
            if (type == ILinkMessageType.IMAGE) hasImage = true;
            if (type == ILinkMessageType.FILE) hasFile = true;
            if (type == ILinkMessageType.VOICE) hasVoice = true;
        }
        if (hasImage) return "image";
        if (hasFile) return "file";
        if (hasVoice) return "voice";
        return "text";
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static ExecutorService boundedExecutor(int threadCount, int queueCapacity, String threadName) {
        return new ThreadPoolExecutor(
                threadCount,
                threadCount,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                runnable -> daemonThread(runnable, threadName),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /** 判断消息创建时间是否早于“本次启动时间减去两分钟”。 */
    private boolean isStaleAtStartup(WeixinMessage message) {
        Long createTimeMs = message.createTimeMs();
        return createTimeMs != null && createTimeMs < startedAtMs - STARTUP_MESSAGE_GRACE_MS;
    }

    /**
     * 演示不同 MessageItem 的分支入口。
     *
     * <p>语音对象若带有 {@code text()}，它通常是微信侧提供的语音转文字结果；图片、文件和
     * 视频目前只记录类型。后续真实处理应在这些分支中读取对应 item，再交给独立服务。</p>
     */
    private void logNonTextItems(WeixinMessage message, List<MessageItem> items) {
        for (MessageItem item : items) {
            if (item == null) {
                continue;
            }
            ILinkMessageType type = ILinkMessageType.fromItem(item);
            if (type == ILinkMessageType.VOICE && item.voiceItem() != null) {
                log.info(
                        "Received iLink voice from {}, transcript={}",
                        anonymize(message.fromUserId()),
                        item.voiceItem().text() != null && !item.voiceItem().text().isBlank()
                );
            } else if (type != ILinkMessageType.TEXT) {
                log.info("Received iLink {} item from {}", type, anonymize(message.fromUserId()));
            }
        }
        for (ILinkQuotedMessageExtractor.QuotedMessage quoted : ILinkQuotedMessageExtractor.extract(items)) {
            MessageItem nested = quoted.messageItem();
            log.info("Received iLink quoted {} item from {}, refMessageId={}, nestedType={}, hasImageItem={}, hasTextItem={}",
                    quoted.type(), anonymize(message.fromUserId()), quoted.referencedMessageId(),
                    nested == null ? null : nested.type(), nested != null && nested.imageItem() != null,
                    nested != null && nested.textItem() != null);
        }
    }

    /** 获取可用 SDK 客户端；未启用或轮询未启动时立即给出明确错误。 */
    private ILinkBot requireRunningBot() {
        ILinkBot currentBot = bot;
        if (currentBot == null || !currentBot.isAutoPulling()) {
            throw new IllegalStateException("iLink 尚未启用或正在等待启动");
        }
        return currentBot;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
    }

    private static String safeErrorMessage(RuntimeException exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }
}
