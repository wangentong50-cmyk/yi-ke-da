package com.example.ykdsummer.admin.ilink;

import com.example.ykdsummer.admin.service.AdminPlatformService;
import com.example.ykdsummer.admin.service.SessionCipher;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.ai.orchestration.AgentTurnContext;
import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import com.example.ykdsummer.ai.orchestration.AgentTurnTraceRecorder;
import com.example.ykdsummer.bot.config.ILinkProperties;
import com.example.ykdsummer.bot.message.ILinkMessageDeduplicator;
import com.example.ykdsummer.bot.message.ILinkMessageType;
import com.example.ykdsummer.bot.message.RecentMessageIds;
import com.example.ykdsummer.bot.message.ILinkTextMessageBatcher;
import com.example.ykdsummer.bot.message.ConversationTurnStateMachine;
import com.example.ykdsummer.bot.runtime.ILinkRuntimeState;
import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.bot.service.ILinkMessageRateLimiter;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.bot.service.ILinkReplyService;
import com.example.ykdsummer.bot.service.ILinkSendCoordinator;
import com.example.ykdsummer.common.concurrent.GracefulExecutorShutdown;
import com.example.ykdsummer.fashion.application.FashionSentArtifactBindingService;
import com.example.ykdsummer.persistence.ManagedInstanceScope;
import com.example.ykdsummer.persistence.JdbcILinkInboxDispatcher;
import com.example.ykdsummer.persistence.JdbcILinkInboxStore;
import com.example.ykdsummer.persistence.JdbcILinkOutboxService;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.morningwn.client.ILinkBot;
import io.github.morningwn.client.ILinkClient;
import io.github.morningwn.client.ILinkClientConfig;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.WeixinMessage;
import jakarta.annotation.PreDestroy;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.DependsOn;

/**
 * Owns independent iLink SDK clients inside one JVM. Every platform user has exactly one active instance;
 * archived instances remain encrypted in MySQL until the administrator restores or permanently deletes them.
 */
@Component
@DependsOn("productionReliabilityGuard")
@ConditionalOnProperty(prefix = "app.admin", name = "enabled", havingValue = "true")
public class ManagedBotInstanceManager implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ManagedBotInstanceManager.class);
    private static final int PARTITIONS = 8;
    private final AdminPlatformService platform;
    private final SessionCipher cipher;
    private final ILinkProperties ilinkProperties;
    private final ILinkReplyService replyService;
    private final ILinkMessageRateLimiter rateLimiter;
    private final ILinkReplyContextStore replyContexts;
    private volatile ILinkMessageDeduplicator messageDeduplicator;
    private volatile FashionSentArtifactBindingService sentArtifactBindings;
    private volatile AgentTurnTraceRecorder turnTraces;
    private volatile JdbcILinkInboxStore durableInbox;
    private volatile JdbcILinkInboxDispatcher inboxDispatcher;
    private volatile JdbcILinkOutboxService durableOutbox;
    private final Map<String, ManagedRunner> runners = new ConcurrentHashMap<>();
    private final Cache<String, ReplyTarget> replyTargets = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();
    private final Cache<String, Long> inputGenerations = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();
    private final ExecutorService[] replyExecutors;
    private final AtomicBoolean closing = new AtomicBoolean();
    private final ILinkSendCoordinator sendCoordinator = new ILinkSendCoordinator();
    private final ILinkTextMessageBatcher textMessageBatcher = new ILinkTextMessageBatcher();
    private final ConversationTurnStateMachine conversationStates = new ConversationTurnStateMachine();
    private static final Set<String> NON_BATCH_COMMANDS = Set.of("帮助", "状态", "清空");

    public ManagedBotInstanceManager(
            AdminPlatformService platform,
            SessionCipher cipher,
            ILinkProperties ilinkProperties,
            ILinkReplyService replyService,
            ILinkMessageRateLimiter rateLimiter,
            ILinkReplyContextStore replyContexts
    ) {
        this.platform = platform;
        this.cipher = cipher;
        this.ilinkProperties = ilinkProperties;
        this.replyService = replyService;
        this.rateLimiter = rateLimiter;
        this.replyContexts = replyContexts;
        this.replyExecutors = java.util.stream.IntStream.range(0, PARTITIONS)
                .mapToObj(index -> new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(Math.max(1, ilinkProperties.getTextQueueCapacity())),
                        runnable -> daemonThread(runnable, "managed-ilink-reply-" + index),
                        new ThreadPoolExecutor.AbortPolicy()))
                .toArray(ExecutorService[]::new);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureMessageDeduplicator(ILinkMessageDeduplicator messageDeduplicator) {
        this.messageDeduplicator = messageDeduplicator;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureSentArtifactBindings(FashionSentArtifactBindingService sentArtifactBindings) {
        this.sentArtifactBindings = sentArtifactBindings;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureTurnTraces(AgentTurnTraceRecorder turnTraces) {
        this.turnTraces = turnTraces;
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

    @Override
    public void run(org.springframework.boot.ApplicationArguments arguments) {
        closing.set(false);
        if (!ilinkProperties.isEnabled()) {
            log.info("Managed iLink instances are configured but ilink.enabled=false");
            return;
        }
        validateDurableWiring();
        if (ilinkProperties.getInstanceAllowlist().isEmpty()) {
            bootstrapLegacySession();
        } else {
            log.info("Skipping legacy iLink session migration because an instance allowlist is configured");
        }
        // Only stored, previously connected sessions start after a JVM restart. Fresh users request QR manually.
        platform.activeInstances().stream()
                .filter(instance -> "CONNECTED".equals(instance.connectionStatus()))
                .filter(instance -> {
                    boolean allowed = isAllowedInstance(instance.instanceId(), ilinkProperties.getInstanceAllowlist());
                    if (!allowed) {
                        log.info("Skipping connected managed iLink instance because it is outside the configured allowlist");
                    }
                    return allowed;
                })
                .forEach(instance -> start(instance.instanceId()));
    }

    public void requestQr(long platformUserId) {
        AdminPlatformService.UserOverview user = platform.findUser(platformUserId)
                .orElseThrow(() -> new IllegalArgumentException("Platform user was not found"));
        if (user.instanceId() == null) throw new IllegalStateException("Platform user has no active bot instance");
        stop(user.instanceId());
        platform.clearSession(user.instanceId());
        platform.requestBinding(platformUserId);
        start(user.instanceId());
    }

    public void stop(String instanceId) {
        ManagedRunner runner = runners.remove(instanceId);
        if (runner != null) runner.close();
    }

    /** Starts an existing restored session; if its credential is expired the SDK requests a fresh QR code. */
    public void resume(String instanceId) {
        start(instanceId);
    }

    public String qrCodeUrl(String instanceId) {
        ManagedRunner runner = runners.get(instanceId);
        return runner == null ? "" : runner.status().qrCodeUrl();
    }

    public ILinkRuntimeState.Snapshot status(String instanceId) {
        ManagedRunner runner = runners.get(instanceId);
        return runner == null ? null : runner.status();
    }

    /** Returns true only when the completed image belongs to a currently managed conversation. */
    public boolean sendCompletedImage(ImageTaskCompletionEvent event) {
        if (closing.get() || event == null || event.imageBytes().length == 0) return false;
        ReplyTarget target = replyTargets.getIfPresent(event.userId());
        String instanceId = target == null ? ManagedInstanceScope.parse(event.userId()).instanceId() : target.instanceId();
        String contextToken = target == null ? replyContexts.find(event.userId()).orElse(null) : target.contextToken();
        if (instanceId == null || contextToken == null || contextToken.isBlank()) return false;
        ManagedRunner runner = runners.get(instanceId);
        if (runner == null) return false;
        try {
            runner.sendImage(rawUserId(event.userId()), contextToken, event.imageBytes());
            return true;
        } catch (RuntimeException exception) {
            log.warn("Could not send completed managed image task {}, instance={}", event.taskId(), instanceId, exception);
            return false;
        }
    }

    /** Sends a durable background notification to a user of the matching managed bot instance. */
    public boolean sendText(String scopedUserId, String contextToken, String text) {
        if (closing.get()) return false;
        ManagedInstanceScope scope = ManagedInstanceScope.parse(scopedUserId);
        if (!scope.managed() || contextToken == null || contextToken.isBlank() || text == null || text.isBlank()) {
            return false;
        }
        ManagedRunner runner = runners.get(scope.instanceId());
        if (runner == null) return false;
        try {
            runner.sendText(rawUserId(scopedUserId), contextToken, text);
            return true;
        } catch (RuntimeException exception) {
            log.warn("Could not send managed background text, instance={}, user={}", scope.instanceId(),
                    anonymize(scopedUserId), exception);
            return false;
        }
    }

    /** Sends a background image only through the managed bot that owns the scoped user. */
    public boolean sendImage(String scopedUserId, String contextToken, byte[] bytes) {
        if (closing.get()) return false;
        ManagedInstanceScope scope = ManagedInstanceScope.parse(scopedUserId);
        if (!scope.managed() || contextToken == null || contextToken.isBlank() || bytes == null || bytes.length == 0) {
            return false;
        }
        ManagedRunner runner = runners.get(scope.instanceId());
        if (runner == null) return false;
        try {
            runner.sendImage(rawUserId(scopedUserId), contextToken, bytes);
            return true;
        } catch (RuntimeException exception) {
            log.warn("Could not send managed background image, instance={}, user={}", scope.instanceId(),
                    anonymize(scopedUserId), exception);
            return false;
        }
    }

    /** Sends a background file only through the managed bot that owns the scoped user. */
    public boolean sendFile(String scopedUserId, String contextToken, String fileName, byte[] bytes) {
        if (closing.get()) return false;
        ManagedInstanceScope scope = ManagedInstanceScope.parse(scopedUserId);
        if (!scope.managed() || contextToken == null || contextToken.isBlank()
                || fileName == null || fileName.isBlank() || bytes == null || bytes.length == 0) {
            return false;
        }
        ManagedRunner runner = runners.get(scope.instanceId());
        if (runner == null) return false;
        try {
            runner.sendFile(rawUserId(scopedUserId), contextToken, fileName, bytes);
            return true;
        } catch (RuntimeException exception) {
            log.warn("Could not send managed background file, instance={}, user={}", scope.instanceId(),
                    anonymize(scopedUserId), exception);
            return false;
        }
    }

    private void start(String instanceId) {
        if (!isAllowedInstance(instanceId, ilinkProperties.getInstanceAllowlist())) {
            throw new IllegalStateException("Managed iLink instance is outside the configured allowlist");
        }
        runners.computeIfAbsent(instanceId, id -> {
            AdminPlatformService.ManagedInstance instance = platform.activeInstances().stream()
                    .filter(value -> value.instanceId().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Managed bot instance was not found"));
            ManagedRunner runner = new ManagedRunner(instance);
            runner.start();
            return runner;
        });
    }

    static boolean isAllowedInstance(String instanceId, Set<String> allowlist) {
        if (instanceId == null || instanceId.isBlank()) return false;
        if (allowlist == null || allowlist.isEmpty()) return true;
        return allowlist.contains(instanceId);
    }

    private void bootstrapLegacySession() {
        if (platform.hasPlatformUsers()) return;
        Path sessionFile = ilinkProperties.getSessionFile().toAbsolutePath().normalize();
        if (!Files.isRegularFile(sessionFile)) return;
        try {
            String raw = Files.readString(sessionFile, StandardCharsets.UTF_8);
            Properties values = new Properties();
            values.load(new StringReader(raw));
            String accountId = values.getProperty("accountId", "");
            if (accountId.isBlank() || values.getProperty("token", "").isBlank()) return;
            platform.bootstrapExistingSession(cipher.encrypt(raw), accountId);
            Files.deleteIfExists(sessionFile);
            log.info("Migrated the existing local iLink session into managed user 管理员本人");
        } catch (Exception exception) {
            log.warn("Could not migrate the existing local iLink session", exception);
        }
    }

    @PreDestroy
    public void close() {
        if (!closing.compareAndSet(false, true)) return;
        textMessageBatcher.close();
        GracefulExecutorShutdown.shutdown("managed-ilink-reply", Duration.ofSeconds(30), log,
                java.util.Arrays.asList(replyExecutors));
        runners.values().forEach(ManagedRunner::close);
        runners.clear();
    }

    private ExecutorService executorFor(String scopedUserId) {
        return replyExecutors[Math.floorMod(Objects.hashCode(scopedUserId), replyExecutors.length)];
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

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    /** The persisted application identity is managed:{instanceId}:{wechatUserId}; iLink only accepts the suffix. */
    private static String rawUserId(String scopedUserId) {
        ManagedInstanceScope scope = ManagedInstanceScope.parse(scopedUserId);
        if (!scope.managed()) return scopedUserId == null ? "" : scopedUserId;
        int offset = "managed:".length() + scope.instanceId().length() + 1;
        return scopedUserId != null && scopedUserId.length() > offset ? scopedUserId.substring(offset) : "";
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    private final class ManagedRunner {
        private final AdminPlatformService.ManagedInstance instance;
        private final ILinkRuntimeState runtimeState = new ILinkRuntimeState();
        private final RecentMessageIds recentMessages = new RecentMessageIds(1_000);
        private final long startedAtMs = System.currentTimeMillis();
        private volatile ILinkClient client;
        private volatile ILinkBot bot;
        private volatile AutoCloseable inboxRegistration;

        private ManagedRunner(AdminPlatformService.ManagedInstance instance) { this.instance = instance; }

        private void start() {
            validateDurableWiring();
            runtimeState.starting();
            platform.updateConnection(instance.instanceId(), "STARTING", "");
            try {
                ILinkClientConfig config = ILinkClientConfig.builder()
                        .baseUrl(ilinkProperties.getBaseUrl())
                        .channelVersion(ilinkProperties.getChannelVersion())
                        .build();
                ManagedILinkSessionStore sessions = new ManagedILinkSessionStore(instance.instanceId(), platform, cipher, runtimeState);
                ILinkClient createdClient = new ILinkClient(config);
                ILinkBot createdBot = new ILinkBot(createdClient, config, "ykd-summer", sessions);
                createdBot.setGetUpdatesBuf(sessions.loadCursor());
                client = createdClient;
                bot = createdBot;
                createdBot.startAutoPull(this::handle);
                if (durableInbox != null && inboxDispatcher != null) {
                    inboxRegistration = inboxDispatcher.register(instance.instanceId(), this::processDurableInbox);
                }
                log.info("Managed iLink polling started, user={}, instance={}", instance.username(), instance.instanceId());
            } catch (RuntimeException exception) {
                runtimeState.failed(safeError(exception));
                platform.updateConnection(instance.instanceId(), "ERROR", safeError(exception));
                close();
                throw exception;
            }
        }

        private void handle(WeixinMessage message) {
            if (closing.get() || message == null
                    || !Objects.equals(message.messageType(), ProtocolValues.MESSAGE_TYPE_USER)) return;
            if (durableInboxEnabled()) {
                if (message.createTimeMs() != null && message.createTimeMs() < startedAtMs - 120_000) {
                    return;
                }
                String scopedUserId = scopedUser(message.fromUserId());
                durableInbox.accept(instance.instanceId(), scopedUserId, message);
                runtimeState.messageReceived(messageType(message.itemList() == null ? List.of() : message.itemList()));
                return;
            }
            if (!claimInboundMessage(message)) return;
            if (message.createTimeMs() != null && message.createTimeMs() < startedAtMs - 120_000) {
                return;
            }
            List<MessageItem> items = message.itemList() == null ? List.of() : List.copyOf(message.itemList());
            log.info("Received managed iLink message, instance={}, user={}, messageId={}, itemCount={}, itemShapes={}",
                    instance.instanceId(), anonymize(message.fromUserId()), message.messageId(), items.size(), itemShapes(items));
            logQuotedItems(message, items);
            String scopedUserId = scopedUser(message.fromUserId());
            String type = messageType(items);
            runtimeState.messageReceived(type);
            if (!rateLimiter.tryAcquire(scopedUserId, rateLimitType(items))) {
                replyDirect(message, "消息发送过快，请稍后再试");
                return;
            }
            replyTargets.put(scopedUserId, new ReplyTarget(instance.instanceId(), message.fromUserId(), message.contextToken()));
            replyContexts.remember(scopedUserId, message.contextToken(), contextObservedAt(message));
            if (isBatchableMessage(items)) {
                long generation = advanceGeneration(scopedUserId);
                observeInput(scopedUserId, generation);
                textMessageBatcher.submit(scopedUserId, message, items,
                        batch -> {
                            // The callback belongs to the latest submit captured by this batch. Re-reading the
                            // global generation here can mislabel an old batch when a new message arrives between
                            // flush completion and callback execution.
                            if (!isCurrentGeneration(scopedUserId, generation)) return;
                            if (conversationStates.move(scopedUserId, generation,
                                    ConversationTurnStateMachine.State.QUEUED).isEmpty()) return;
                            enqueueReply(batch.message(), batch.items(), scopedUserId, generation, batch.batchId());
                        });
            } else {
                textMessageBatcher.flushNow(scopedUserId);
                long generation = advanceGeneration(scopedUserId);
                observeInput(scopedUserId, generation);
                conversationStates.move(scopedUserId, generation, ConversationTurnStateMachine.State.QUEUED);
                enqueueReply(message, items, scopedUserId, generation, AgentTurnContext.newBatchId());
            }
        }

        private String processDurableInbox(JdbcILinkInboxStore.Claimed claimed) {
            if (durableOutbox == null) throw new IllegalStateException("Durable iLink outbox is unavailable");
            if (!durableOutbox.hasParts(claimed.id())) {
                claimed = durableInbox.collectTextBatch(claimed,
                        java.time.Duration.ofSeconds(8), java.time.Duration.ofSeconds(15));
            }
            WeixinMessage message = claimed.message();
            if (message == null || message.fromUserId() == null || message.fromUserId().isBlank()) return "FAILED";
            List<MessageItem> items = message.itemList() == null ? List.of() : List.copyOf(message.itemList());
            String scopedUserId = scopedUser(message.fromUserId());
            replyTargets.put(scopedUserId,
                    new ReplyTarget(instance.instanceId(), message.fromUserId(), message.contextToken()));
            replyContexts.remember(scopedUserId, message.contextToken(), contextObservedAt(message));
            if (durableOutbox.hasParts(claimed.id())) {
                return sendDurableOutbox(claimed, message, scopedUserId);
            }
            if (durableInbox.recentlyDeliveredExactText(claimed, java.time.Duration.ofSeconds(90))) {
                durableOutbox.persistReply(claimed.id(), scopedUserId,
                        new ILinkReply.Text("刚才相同请求的结果已经发给你了，请查看上一组回复；如果想重新搜索，可以补充新的要求。"),
                        contextObservedAt(message));
                return sendDurableOutbox(claimed, message, scopedUserId);
            }
            if (!rateLimiter.tryAcquire(scopedUserId, rateLimitType(items))) {
                durableOutbox.persistReply(claimed.id(), scopedUserId,
                        new ILinkReply.Text("消息发送过快，请稍后再试"), contextObservedAt(message));
                return sendDurableOutbox(claimed, message, scopedUserId);
            }
            long generation = advanceGeneration(scopedUserId);
            observeInput(scopedUserId, generation);
            conversationStates.move(scopedUserId, generation, ConversationTurnStateMachine.State.QUEUED);
            return processReply(message, items, scopedUserId, generation, "inbox-" + claimed.id(), claimed);
        }

        private String sendDurableOutbox(JdbcILinkInboxStore.Claimed claimed, WeixinMessage message,
                                         String scopedUserId) {
            String worker = claimed.leaseOwner();
            while (true) {
                if (!durableInbox.extendLease(claimed.id(), worker,
                        java.time.Instant.now().plus(java.time.Duration.ofMinutes(10)))) {
                    return "UNKNOWN";
                }
                var next = durableOutbox.claimNext(claimed.id(), worker, java.time.Instant.now(), message.contextToken());
                if (next.isEmpty()) break;
                JdbcILinkOutboxService.Part part = next.get();
                boolean platformCallStarted = false;
                try {
                    if (part.type().equals("IMAGE_FAILURE_NOTICE")) {
                        if (!durableOutbox.hasFailedImage(claimed.id())) {
                            durableOutbox.finish(part, worker, "SKIPPED", null);
                            continue;
                        }
                        ILinkBot currentBot = requireBot();
                        platformCallStarted = true;
                        sendCoordinator.executeOnce(scopedUserId, "managed-durable-image-failure-notice", () ->
                                currentBot.replyText(message, "有图片未能上传，请稍后重新发送该图片。"));
                    } else if (part.type().equals("TEXT")) {
                        ILinkBot currentBot = requireBot();
                        platformCallStarted = true;
                        sendCoordinator.executeOnce(scopedUserId, "managed-durable-reply-text", () ->
                                currentBot.replyText(message, part.content()));
                    } else {
                        byte[] bytes = durableOutbox.readAttachment(part, scopedUserId);
                        ILinkBot currentBot = requireBot();
                        platformCallStarted = true;
                        sendCoordinator.executeOnce(scopedUserId, "managed-durable-reply-" + part.type(), () -> {
                            if (part.type().equals("IMAGE")) {
                                currentBot.sendImage(message.fromUserId(), message.contextToken(), bytes);
                                recordSentFashionImage(scopedUserId, message, bytes, part.ordinal());
                            } else {
                                currentBot.sendFile(message.fromUserId(), message.contextToken(), part.content(), bytes);
                            }
                            return null;
                        });
                    }
                    if (!durableOutbox.finish(part, worker, "PLATFORM_ACCEPTED", null)) return "UNKNOWN";
                    runtimeState.messageSent();
                } catch (RuntimeException failure) {
                    durableOutbox.finish(part, worker, platformCallStarted ? "UNKNOWN" : "FAILED",
                            safeError(failure));
                    runtimeState.messageDeliveryFailed(safeError(failure));
                }
            }
            return durableOutbox.finalStatus(claimed.id());
        }

        private void enqueueReply(WeixinMessage message, List<MessageItem> items, String scopedUserId,
                                  long generation, String batchId) {
            try {
                executorFor(scopedUserId).execute(
                        () -> processReply(message, items, scopedUserId, generation, batchId));
            } catch (RejectedExecutionException exception) {
                markConversationFailed(scopedUserId, generation);
                runtimeState.messageDeliveryFailed("当前对话任务较多，请稍后重试");
                replyDirect(message, "当前对话任务较多，请稍后重试");
            }
        }

        private void logQuotedItems(WeixinMessage message, List<MessageItem> items) {
            for (com.example.ykdsummer.bot.message.ILinkQuotedMessageExtractor.QuotedMessage quoted
                    : com.example.ykdsummer.bot.message.ILinkQuotedMessageExtractor.extract(items)) {
                MessageItem nested = quoted.messageItem();
                log.info("Received managed iLink quoted {} item from {}, refMessageId={}, nestedType={}, hasImageItem={}, hasTextItem={}",
                        quoted.type(), Integer.toHexString(Objects.hashCode(message.fromUserId())),
                        quoted.referencedMessageId(), nested.type(), nested.imageItem() != null, nested.textItem() != null);
            }
        }

        private boolean claimInboundMessage(WeixinMessage message) {
            ILinkMessageDeduplicator deduplicator = messageDeduplicator;
            return deduplicator == null
                    ? recentMessages.claim(message.messageId()) || message.messageId() == null
                    : deduplicator.claim("managed:" + instance.instanceId(), message.messageId());
        }

        private String processReply(WeixinMessage message, List<MessageItem> items, String scopedUserId,
                                    long generation, String batchId) {
            return processReply(message, items, scopedUserId, generation, batchId, null);
        }

        private String processReply(WeixinMessage message, List<MessageItem> items, String scopedUserId,
                                    long generation, String batchId, JdbcILinkInboxStore.Claimed durableClaim) {
            AgentTurnContext turn = AgentTurnContext.create(
                    scopedUserId,
                    batchId,
                    generation,
                    "ilink-managed",
                    phase -> conversationStates.move(scopedUserId, generation,
                            ConversationTurnStateMachine.State.valueOf(phase.name())));
            try (AgentTurnContextHolder.Scope ignored = AgentTurnContextHolder.open(turn)) {
                transitionTurn(turn, AgentTurnContext.Phase.PLANNING, "reply-started");
                ILinkReply reply = replyService.createReply(message, items, status(), scopedUserId, client);
                boolean imageAnalysisDeferred = replyService.consumeImageAnalysisDeferral();
                boolean provisionalImageReply = replyService.consumeAutomaticImageOnlyReply();
                if (durableClaim != null && imageAnalysisDeferred) return "WAITING_IMAGE";
                WeixinMessage durableMessage = message;
                if (durableClaim != null && provisionalImageReply) {
                    JdbcILinkInboxStore.Claimed combined = durableInbox.collectImageFollowUp(
                            durableClaim, java.time.Duration.ofSeconds(12), java.time.Duration.ofSeconds(25));
                    if (combined != durableClaim) {
                        durableMessage = combined.message();
                        log.info("Combined image with following text before reply, instance={}, inboxId={}, itemCount={}",
                                instance.instanceId(), durableClaim.id(), durableMessage.itemList().size());
                        reply = replyService.createReply(durableMessage, durableMessage.itemList(),
                                status(), scopedUserId, client);
                        boolean combinedAnalysisDeferred = replyService.consumeImageAnalysisDeferral();
                        replyService.consumeAutomaticImageOnlyReply();
                        if (combinedAnalysisDeferred) return "WAITING_IMAGE";
                    }
                }
                if (!isCurrentGeneration(scopedUserId, generation)) {
                    log.info("Discarding stale managed iLink reply, user={}, generation={}",
                            Integer.toHexString(Objects.hashCode(scopedUserId)), generation);
                    transitionTurn(turn, AgentTurnContext.Phase.INTERRUPTED, "stale-generation");
                    return "ACCEPTED";
                }
                if (durableClaim != null) {
                    if (reply == null) return "ACCEPTED";
                    durableOutbox.persistReply(durableClaim.id(), scopedUserId, reply, contextObservedAt(durableMessage));
                    transitionTurn(turn, AgentTurnContext.Phase.RESPONDING, "durable-reply-ready");
                    String deliveryStatus = sendDurableOutbox(durableClaim, durableMessage, scopedUserId);
                    if ("ACCEPTED".equals(deliveryStatus)) {
                        transitionTurn(turn, AgentTurnContext.Phase.COMPLETED, "platform-accepted");
                    } else {
                        transitionTurn(turn, AgentTurnContext.Phase.FAILED, "durable-outbox-" + deliveryStatus.toLowerCase());
                        runtimeState.messageDeliveryFailed("Durable reply did not reach a confirmed terminal success");
                    }
                    return deliveryStatus;
                }
                transitionTurn(turn, AgentTurnContext.Phase.RESPONDING, "reply-ready");
                long sendStartedAt = System.nanoTime();
                ILinkReply replyForSend = reply;
                try {
                    boolean allPartsAccepted = sendCoordinator.execute(scopedUserId, "managed-reply", () -> {
                        if (!isCurrentGeneration(scopedUserId, generation)) return false;
                        ILinkBot currentBot = requireBot();
                        if (replyForSend instanceof ILinkReply.Text text && text.value() != null && !text.value().isBlank()) {
                            currentBot.replyText(message, text.value());
                        } else if (replyForSend instanceof ILinkReply.Image image) {
                            currentBot.sendImage(message.fromUserId(), message.contextToken(), image.bytes());
                            recordSentFashionImage(scopedUserId, message, image.bytes(), 1);
                            if (image.followUpText() != null && !image.followUpText().isBlank()) currentBot.replyText(message, image.followUpText());
                        } else if (replyForSend instanceof ILinkReply.ImageBatch images) {
                            String initialText = textBeforeImages(images.followUpText());
                            boolean initialTextFailed = false;
                            if (!initialText.isBlank()) {
                                try {
                                    currentBot.replyText(message, initialText);
                                } catch (RuntimeException textFailure) {
                                    initialTextFailed = true;
                                    log.warn("Could not send managed iLink text before image batch, instance={}",
                                            instance.instanceId(), textFailure);
                                }
                            }
                            int displayRank = 1;
                            int failedImages = 0;
                            for (byte[] image : images.images()) {
                                int rank = displayRank++;
                                try {
                                    // An image batch is best-effort per artifact. A
                                    // transient CDN failure must not restart the
                                    // whole batch and duplicate already-sent images.
                                    sendCoordinator.execute(scopedUserId, "managed-image-" + rank, () -> {
                                        currentBot.sendImage(message.fromUserId(), message.contextToken(), image);
                                        return null;
                                    });
                                    recordSentFashionImage(scopedUserId, message, image, rank);
                                } catch (RuntimeException imageFailure) {
                                    failedImages++;
                                    log.warn("Could not send managed iLink image; continuing with text, instance={}, rank={}",
                                            instance.instanceId(), rank, imageFailure);
                                }
                            }
                            if (failedImages > 0) {
                                String text = "有 " + failedImages + " 张图片暂时上传失败，但文字结果仍已发送。";
                                try {
                                    sendCoordinator.execute(scopedUserId, "managed-image-failure-notice",
                                            () -> { currentBot.replyText(message, text); return null; });
                                } catch (RuntimeException textFailure) {
                                    log.warn("Could not send managed iLink image failure notice, instance={}",
                                            instance.instanceId(), textFailure);
                                }
                            }
                            return failedImages == 0 && !initialTextFailed;
                        } else if (replyForSend instanceof ILinkReply.AudioFile audio) {
                            currentBot.sendFile(message.fromUserId(), message.contextToken(), audio.fileName(), audio.bytes());
                        } else if (replyForSend instanceof ILinkReply.DocumentFile document) {
                            currentBot.sendFile(message.fromUserId(), message.contextToken(), document.fileName(), document.bytes());
                            if (document.followUpText() != null && !document.followUpText().isBlank()) currentBot.replyText(message, document.followUpText());
                        }
                        return true;
                    });
                    recordSend(allPartsAccepted, sendStartedAt,
                            allPartsAccepted ? "sent" : "partial-send-failed");
                    if (!allPartsAccepted) {
                        transitionTurn(turn, AgentTurnContext.Phase.FAILED, "partial-send-failed");
                        runtimeState.messageDeliveryFailed("One or more reply parts were not accepted by iLink");
                        return "UNKNOWN";
                    }
                } catch (RuntimeException sendFailure) {
                    recordSend(false, sendStartedAt, "send-failed");
                    throw sendFailure;
                }
                transitionTurn(turn, AgentTurnContext.Phase.COMPLETED, "sent");
                runtimeState.messageSent();
                return "ACCEPTED";
            } catch (RuntimeException exception) {
                transitionTurn(turn, AgentTurnContext.Phase.FAILED, safeError(exception));
                runtimeState.messageDeliveryFailed(safeError(exception));
                log.warn("Could not reply through managed iLink instance {}", instance.instanceId(), exception);
                return "UNKNOWN";
            }
        }

        private static String textBeforeImages(String value) {
            if (value == null) return "";
            return value.strip()
                    .replace("已经一起发给你", "将随后发给你")
                    .replace("已一起发给你", "将随后发给你");
        }

        private void transitionTurn(AgentTurnContext turn, AgentTurnContext.Phase phase, String reason) {
            turn.observe(phase);
            AgentTurnTraceRecorder recorder = turnTraces;
            if (recorder != null) recorder.phase(phase, reason);
        }

        private void recordSend(boolean succeeded, long startedAt, String reason) {
            AgentTurnTraceRecorder recorder = turnTraces;
            if (recorder != null) {
                recorder.send(succeeded, (System.nanoTime() - startedAt) / 1_000_000, reason);
            }
        }

        private boolean replyDirect(WeixinMessage message, String text) {
            try {
                sendCoordinator.execute(message.fromUserId(), "managed-queue-busy", () ->
                        requireBot().replyText(message, text));
                runtimeState.messageSent();
                return true;
            } catch (RuntimeException exception) {
                runtimeState.messageDeliveryFailed(safeError(exception));
                return false;
            }
        }

        private void recordSentFashionImage(
                String scopedUserId, WeixinMessage inbound, byte[] bytes, int displayRank
        ) {
            FashionSentArtifactBindingService bindings = sentArtifactBindings;
            if (bindings == null) return;
            try {
                bindings.recordSentImage(scopedUserId, String.valueOf(inbound.messageId()), bytes, displayRank);
            } catch (RuntimeException failure) {
                log.warn("Could not record managed sent fashion image binding, instance={}, message={}",
                        instance.instanceId(), inbound.messageId(), failure);
            }
        }

        private void sendImage(String toUserId, String contextToken, byte[] bytes) {
            sendCoordinator.execute(toUserId, "managed-image", () -> requireBot().sendImage(toUserId, contextToken, bytes));
            runtimeState.messageSent();
        }

        private void sendFile(String toUserId, String contextToken, String fileName, byte[] bytes) {
            sendCoordinator.execute(toUserId, "managed-file", () -> requireBot().sendFile(toUserId, contextToken, fileName, bytes));
            runtimeState.messageSent();
        }

        private void sendText(String toUserId, String contextToken, String text) {
            sendCoordinator.execute(toUserId, "managed-text", () -> requireBot().sendText(toUserId, contextToken, text));
            runtimeState.messageSent();
        }

        private ILinkRuntimeState.Snapshot status() {
            ILinkBot current = bot;
            return runtimeState.snapshot(true, current != null && current.isAutoPulling());
        }

        private ILinkBot requireBot() {
            ILinkBot current = bot;
            if (current == null || !current.isAutoPulling()) throw new IllegalStateException("Managed iLink instance is not running");
            return current;
        }

        private void close() {
            closeInboxRegistration();
            textMessageBatcher.discardPrefix("managed:" + instance.instanceId() + ':');
            conversationStates.clearPrefix("managed:" + instance.instanceId() + ':');
            ILinkBot currentBot = bot;
            ILinkClient currentClient = client;
            bot = null;
            client = null;
            if (currentBot != null) currentBot.close();
            if (currentClient != null) currentClient.close();
        }

        private void closeInboxRegistration() {
            AutoCloseable registration = inboxRegistration;
            inboxRegistration = null;
            if (registration == null) return;
            try {
                registration.close();
            } catch (Exception failure) {
                log.warn("Could not close managed iLink inbox registration, instance={}", instance.instanceId(), failure);
            }
        }

        private String scopedUser(String userId) { return "managed:" + instance.instanceId() + ':' + (userId == null ? "unknown" : userId); }

        private java.time.Instant contextObservedAt(WeixinMessage message) {
            return message.createTimeMs() == null ? java.time.Instant.now()
                    : java.time.Instant.ofEpochMilli(message.createTimeMs());
        }
    }

    private static String messageType(List<MessageItem> items) {
        return items.stream().filter(Objects::nonNull).map(ILinkMessageType::fromItem)
                .map(Enum::name).distinct().reduce((first, second) -> first + ',' + second).orElse("UNKNOWN");
    }

    /** Logs only protocol shape, never text, URLs, keys, or media bytes. */
    private static String itemShapes(List<MessageItem> items) {
        if (items == null || items.isEmpty()) return "none";
        return items.stream().map(ManagedBotInstanceManager::itemShape)
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String itemShape(MessageItem item) {
        if (item == null) return "null";
        return "declared=" + item.type()
                + ":classified=" + ILinkMessageType.fromItem(item)
                + ":text=" + (item.textItem() != null)
                + ":image=" + (item.imageItem() != null)
                + ":voice=" + (item.voiceItem() != null)
                + ":file=" + (item.fileItem() != null)
                + ":video=" + (item.videoItem() != null)
                + ":ref=" + (item.refMsg() != null);
    }

    static boolean isBatchableMessage(List<MessageItem> items) {
        if (items == null || items.isEmpty()) return false;
        StringBuilder text = new StringBuilder();
        for (MessageItem item : items) {
            if (item == null) return false;
            if (ILinkMessageType.fromItem(item) == ILinkMessageType.TEXT) {
                if (item.textItem() == null || item.textItem().text() == null
                        || item.textItem().text().isBlank()) return false;
                if (!text.isEmpty()) text.append('\n');
                text.append(item.textItem().text().trim());
            } else if (ILinkMessageType.fromItem(item) == ILinkMessageType.UNKNOWN
                    && item.refMsg() == null) {
                return false;
            }
        }
        return !NON_BATCH_COMMANDS.contains(text.toString().trim());
    }

    private long advanceGeneration(String scopedUserId) {
        return inputGenerations.asMap().compute(scopedUserId,
                (ignored, current) -> current == null ? 1L : current + 1L);
    }

    private long currentGeneration(String scopedUserId) {
        Long generation = inputGenerations.getIfPresent(scopedUserId);
        return generation == null ? 0L : generation;
    }

    private boolean isCurrentGeneration(String scopedUserId, long generation) {
        return currentGeneration(scopedUserId) == generation;
    }

    private void observeInput(String scopedUserId, long generation) {
        ConversationTurnStateMachine.Transition transition = conversationStates.receive(scopedUserId, generation);
        if (transition.interruptedPrevious()) {
            log.info("Managed iLink conversation interrupted by newer input, user={}, oldGeneration={}, newGeneration={}",
                    Integer.toHexString(Objects.hashCode(scopedUserId)),
                    transition.previous().generation(), generation);
        }
    }

    private void markConversationFailed(String scopedUserId, long generation) {
        conversationStates.current(scopedUserId)
                .filter(snapshot -> snapshot.generation() == generation && snapshot.state().active())
                .ifPresent(ignored -> conversationStates.move(
                        scopedUserId, generation, ConversationTurnStateMachine.State.FAILED));
    }

    private static String rateLimitType(List<MessageItem> items) {
        boolean image = false, file = false, voice = false;
        for (MessageItem item : items) {
            if (item == null) continue;
            ILinkMessageType type = ILinkMessageType.fromItem(item);
            if (type == ILinkMessageType.VIDEO) return "video";
            if (type == ILinkMessageType.IMAGE) image = true;
            if (type == ILinkMessageType.FILE) file = true;
            if (type == ILinkMessageType.VOICE) voice = true;
        }
        return image ? "image" : file ? "file" : voice ? "voice" : "text";
    }

    private static String safeError(RuntimeException exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private record ReplyTarget(String instanceId, String toUserId, String contextToken) { }
}
