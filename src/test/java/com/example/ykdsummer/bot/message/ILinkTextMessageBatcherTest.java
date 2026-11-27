package com.example.ykdsummer.bot.message;

import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.TextItem;
import io.github.morningwn.protocol.WeixinMessage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ILinkTextMessageBatcherTest {

    @Test
    void quickMessagesAreCombinedAndLatestMessageIsReplyAnchor() {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            scheduled.add(invocation.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(100), Duration.ofSeconds(1), scheduler);
        AtomicReference<ILinkTextMessageBatcher.Batch> result = new AtomicReference<>();
        try {
            batcher.submit("user", message(1, "白色 POLO"), List.of(text("白色 POLO")), batch -> {
                result.set(batch);
            });
            batcher.submit("user", message(2, "配一条深色裤子"), List.of(text("配一条深色裤子")), batch -> {
                result.set(batch);
            });

            assertThat(scheduled).hasSize(3);
            // The first quiet-period callback must not flush after a newer message extends the batch.
            scheduled.get(1).run();
            assertThat(result.get()).isNull();
            scheduled.get(2).run();
            ILinkTextMessageBatcher.Batch batch = result.get();
            assertThat(batch).isNotNull();
            assertThat(batch.messageCount()).isEqualTo(2);
            assertThat(batch.message().messageId()).isEqualTo(2L);
            assertThat(batch.items()).extracting(item -> item.textItem().text())
                    .containsExactly("白色 POLO", "配一条深色裤子");
        } finally {
            batcher.close();
        }
    }

    @Test
    void hardDeadlineWinsWhenUserKeepsAddingMessages() throws Exception {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(180), Duration.ofMillis(260));
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        long started = System.nanoTime();
        try {
            batcher.submit("user", message(1, "夏装"), List.of(text("夏装")), batch -> {
                count.set(batch.messageCount());
                delivered.countDown();
            });
            Thread.sleep(100);
            batcher.submit("user", message(2, "深色"), List.of(text("深色")), batch -> {
                count.set(batch.messageCount());
                delivered.countDown();
            });
            assertThat(delivered.await(1, TimeUnit.SECONDS)).isTrue();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(count.get()).isEqualTo(2);
            assertThat(elapsedMs).isLessThan(500);
        } finally {
            batcher.close();
        }
    }

    @Test
    void messagesAfterFlushStartANewBatch() throws Exception {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(40), Duration.ofMillis(200));
        CountDownLatch delivered = new CountDownLatch(2);
        AtomicInteger batches = new AtomicInteger();
        List<String> batchIds = new CopyOnWriteArrayList<>();
        try {
            batcher.submit("user", message(1, "第一问"), List.of(text("第一问")), batch -> {
                batches.incrementAndGet();
                batchIds.add(batch.batchId());
                delivered.countDown();
            });
            assertThat(delivered.await(1, TimeUnit.SECONDS)).isFalse();
            batcher.submit("user", message(2, "补充问题"), List.of(text("补充问题")), batch -> {
                batches.incrementAndGet();
                batchIds.add(batch.batchId());
                delivered.countDown();
            });
            assertThat(delivered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(batches.get()).isEqualTo(2);
            assertThat(batchIds).hasSize(2).doesNotHaveDuplicates();
        } finally {
            batcher.close();
        }
    }

    @Test
    void usersHaveIndependentBatches() throws Exception {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(50), Duration.ofMillis(300));
        CountDownLatch delivered = new CountDownLatch(2);
        AtomicReference<ILinkTextMessageBatcher.Batch> first = new AtomicReference<>();
        AtomicReference<ILinkTextMessageBatcher.Batch> second = new AtomicReference<>();
        try {
            batcher.submit("user-a", message(1, "A"), List.of(text("A")), batch -> {
                first.set(batch);
                delivered.countDown();
            });
            batcher.submit("user-b", message(2, "B"), List.of(text("B")), batch -> {
                second.set(batch);
                delivered.countDown();
            });

            assertThat(delivered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(first.get().items()).extracting(item -> item.textItem().text()).containsExactly("A");
            assertThat(second.get().items()).extracting(item -> item.textItem().text()).containsExactly("B");
        } finally {
            batcher.close();
        }
    }

    @Test
    void flushNowDeliversPendingTextBeforeLaterNonBatchWork() {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofSeconds(1), Duration.ofSeconds(2));
        List<String> order = new ArrayList<>();
        try {
            batcher.submit("user", message(1, "先说文字"), List.of(text("先说文字")), batch ->
                    order.add(batch.items().getFirst().textItem().text()));

            batcher.flushNow("user");
            order.add("后发图片");

            assertThat(order).containsExactly("先说文字", "后发图片");
            assertThat(batcher.pendingUsers()).isZero();
        } finally {
            batcher.close();
        }
    }

    @Test
    void combinesTextAndMediaInTheSameBatch() throws Exception {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(80), Duration.ofMillis(250));
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<ILinkTextMessageBatcher.Batch> result = new AtomicReference<>();
        try {
            batcher.submit("user", message(1, "这件上衣"), List.of(imageItem()), batch -> {
                result.set(batch);
                delivered.countDown();
            });
            Thread.sleep(40);
            batcher.submit("user", message(2, "保存到衣柜"), List.of(text("保存到衣柜")), batch -> {
                result.set(batch);
                delivered.countDown();
            });

            assertThat(delivered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(result.get().messageCount()).isEqualTo(2);
            assertThat(result.get().items()).hasSize(2);
            assertThat(result.get().items().get(0).imageItem()).isNotNull();
            assertThat(result.get().items().get(1).textItem().text()).isEqualTo("保存到衣柜");
        } finally {
            batcher.close();
        }
    }

    @Test
    void mediaBatchWaitsLongEnoughForSeparatelySentImagesAndFinalInstruction() throws Exception {
        ILinkTextMessageBatcher batcher = new ILinkTextMessageBatcher(
                Duration.ofMillis(40), Duration.ofMillis(180), Duration.ofSeconds(1),
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor());
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<ILinkTextMessageBatcher.Batch> result = new AtomicReference<>();
        try {
            batcher.submit("user", message(1, "image-1"), List.of(imageItem()), batch -> {
                result.set(batch);
                delivered.countDown();
            });
            Thread.sleep(70);
            batcher.submit("user", message(2, "image-2"), List.of(imageItem()), batch -> {
                result.set(batch);
                delivered.countDown();
            });
            Thread.sleep(70);
            batcher.submit("user", message(3, "image-3"), List.of(imageItem()), batch -> {
                result.set(batch);
                delivered.countDown();
            });
            Thread.sleep(70);
            batcher.submit("user", message(4, "换装指令"), List.of(text("换装指令")), batch -> {
                result.set(batch);
                delivered.countDown();
            });

            assertThat(delivered.await(100, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(delivered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(result.get().messageCount()).isEqualTo(4);
            assertThat(result.get().items()).hasSize(4);
            assertThat(result.get().items().stream().filter(item -> item.imageItem() != null)).hasSize(3);
            assertThat(result.get().items().getLast().textItem().text()).isEqualTo("换装指令");
        } finally {
            batcher.close();
        }
    }

    private static MessageItem text(String value) {
        return new MessageItem(ProtocolValues.ITEM_TYPE_TEXT, null, null, true, null, null,
                new TextItem(value), null, null, null, null);
    }

    private static MessageItem imageItem() {
        return new MessageItem(ProtocolValues.ITEM_TYPE_IMAGE, null, null, true, null, null,
                null, new io.github.morningwn.protocol.ImageItem(null, null, null, null, null, null, null, null, null),
                null, null, null);
    }

    private static WeixinMessage message(long id, String value) {
        return new WeixinMessage(id, id, "user", "bot", "client-" + id, System.currentTimeMillis(),
                null, null, null, null, ProtocolValues.MESSAGE_TYPE_USER,
                ProtocolValues.MESSAGE_STATE_FINISH, List.of(text(value)), "context");
    }
}
