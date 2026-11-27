package com.example.ykdsummer.fashion.application;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class BoundedCandidateImageReadsTest {
    @Test void limitsPoolAndConcurrencyAndPublishesOnlyActuallyReadImages(){
        var pool=java.util.stream.IntStream.range(0,300).mapToObj(i->StylingRecommendationServiceTest.item("c"+i)).toList();var active=new AtomicInteger();var peak=new AtomicInteger();var reads=new AtomicInteger();var previews=new AtomicInteger();
        var result=BoundedCandidateImageReads.read(pool,c->{reads.incrementAndGet();int n=active.incrementAndGet();peak.accumulateAndGet(n,Math::max);try{Thread.sleep(10);return Optional.of(new byte[]{1,2});}catch(InterruptedException e){Thread.currentThread().interrupt();return Optional.empty();}finally{active.decrementAndGet();}},20,3000,(first,bytes)->{previews.incrementAndGet();assertThat(first).hasSize(6);assertThat(bytes.keySet()).containsAll(first.stream().map(c->c.candidateCode()).toList());});
        assertThat(reads.get()).isEqualTo(20);assertThat(peak.get()).isBetween(2,4);assertThat(result.candidates()).hasSize(20);assertThat(previews.get()).isEqualTo(1);assertThat(result.budgetLimited()).isFalse();
    }
    @Test void badImagesAndExceptionsCannotAppearInPreview(){
        var pool=List.of(StylingRecommendationServiceTest.item("bad"),StylingRecommendationServiceTest.item("empty"),StylingRecommendationServiceTest.item("ok"));
        var result=BoundedCandidateImageReads.read(pool,c->{if(c.candidateCode().equals("bad"))throw new IllegalStateException();return c.candidateCode().equals("ok")?Optional.of(new byte[]{1}):Optional.empty();},20,1000,(first,bytes)->assertThat(first).extracting(c->c.candidateCode()).containsExactly("ok"));assertThat(result.candidates()).extracting(c->c.candidateCode()).containsExactly("ok");
    }
    @Test void deadlineStopsWaitingWithoutInventingSuccess(){long start=System.nanoTime();var result=BoundedCandidateImageReads.read(List.of(StylingRecommendationServiceTest.item("slow")),c->{try{Thread.sleep(5000);}catch(InterruptedException e){Thread.currentThread().interrupt();}return Optional.empty();},20,100,(first,bytes)->{throw new AssertionError("No valid image");});assertThat(result.candidates()).isEmpty();assertThat(result.budgetLimited()).isTrue();assertThat((System.nanoTime()-start)/1_000_000).isLessThan(1500);}
}
