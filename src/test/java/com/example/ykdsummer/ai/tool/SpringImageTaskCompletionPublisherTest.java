package com.example.ykdsummer.ai.tool;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import static org.mockito.Mockito.*;

class SpringImageTaskCompletionPublisherTest {
    @Test void pendingStatusReachesSpringInsteadOfBeingDroppedBeforeChatListener() {
        var bus=mock(ApplicationEventPublisher.class);
        var event=ImageTaskCompletionEvent.pending("storefront:guest:fixture","task","图片已生成，效果检查未通过，另一渠道待核实");
        new SpringImageTaskCompletionPublisher(bus).publish(event);
        verify(bus).publishEvent(event);
    }
    @Test void emptyNonStatusAndNullEventsDoNotCreateEmptyPictures() {
        var bus=mock(ApplicationEventPublisher.class);var publisher=new SpringImageTaskCompletionPublisher(bus);
        publisher.publish(null);publisher.publish(new ImageTaskCompletionEvent("u","t",new byte[0],"",0));
        verifyNoInteractions(bus);
    }
    @Test void pendingEventTraversesPublisherAndChatListenerAsTextWithoutAnImage() {
        var events=mock(com.example.ykdsummer.localchat.LocalChatEventStore.class);
        var listener=new com.example.ykdsummer.localchat.LocalChatCompletionListener(events);
        ApplicationEventPublisher bus=event->listener.imageTaskCompleted((ImageTaskCompletionEvent)event);
        var pending=ImageTaskCompletionEvent.pending("storefront:guest:fixture","task","另一渠道结果待核实，无需重新上传");
        new SpringImageTaskCompletionPublisher(bus).publish(pending);
        verify(events).progress(pending.userId(),pending.taskId(),pending.failureSummary());
        verify(events,never()).completedImage(anyString(),anyString(),anyString(),anyInt(),anyString());
    }
}
