package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ImageChannelCompletionFeedbackTest {
    String user="storefront:guest:fixture";
    @Test void waitingForReceiptIsAProgressMessageInsteadOfFailureOrEmptyImage(){var events=new LocalChatEventStore(new InMemoryLocalChatEventRepository());var listener=new LocalChatCompletionListener(events);var e=ImageTaskCompletionEvent.pending(user,"task","正在继续查询，完成后会自动发图");listener.imageTaskCompleted(e);listener.imageTaskCompleted(e);assertThat(events.after(user,0)).hasSize(1);assertThat(events.after(user,0).getFirst().text()).doesNotContain("未完成","失败");assertThat(events.after(user,0).getFirst().type()).isEqualTo("TEXT");assertThat(e.failed()).isFalse();}
    @Test void twoDifferentChannelAssetsForOneTaskProduceOneImage(){var events=new LocalChatEventStore(new InMemoryLocalChatEventRepository());events.completedImage(user,"same-task","first",1,"TT image");events.completedImage(user,"same-task","second",1,"Kitty late image");assertThat(events.after(user,0)).hasSize(1);assertThat(events.after(user,0).getFirst().assetId()).isEqualTo("first");}
    @Test void twoSeparateTasksStillProduceTwoImages(){var events=new LocalChatEventStore(new InMemoryLocalChatEventRepository());events.completedImage(user,"first-task","first",1,"first task");events.completedImage(user,"second-task","second",1,"second task");assertThat(events.after(user,0)).hasSize(2);assertThat(events.after("storefront:guest:other",0)).isEmpty();}
}
