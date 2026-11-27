package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontSpeechServiceTest {
    @Test void offlineWorkerIsDisabledUnlessExplicitlyConfigured(){
        try(var closeable=new ServiceFixture()){
            var service=closeable.service;
            assertThat(service.configured()).isFalse();assertThat(service.status().available()).isFalse();assertThat(service.status().maxDurationSeconds()).isEqualTo(120);
            assertThatThrownBy(()->service.transcribe(new byte[]{1})).isInstanceOf(StorefrontSpeechService.Failure.class).hasMessage("UNAVAILABLE");
        }
    }
    @Test void emptyAndOversizeAudioNeverStartsAnOfflineProcess(){
        try(var fixture=new ServiceFixture()){
            assertThatThrownBy(()->fixture.service.transcribe(new byte[0])).hasMessage("AUDIO_EMPTY");
            assertThatThrownBy(()->fixture.service.transcribe(new byte[StorefrontSpeechService.MAX_AUDIO_BYTES+1])).hasMessage("AUDIO_SIZE");
        }
    }
    private static class ServiceFixture implements AutoCloseable{
        final StorefrontSpeechService service=new StorefrontSpeechService(new StorefrontSpeechProperties(),new ObjectMapper());
        @Override public void close(){service.close();}
    }
}
