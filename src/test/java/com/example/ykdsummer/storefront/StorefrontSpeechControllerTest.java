package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import jakarta.servlet.http.Cookie;

class StorefrontSpeechControllerTest {
    StorefrontIdentityService identities=mock(StorefrontIdentityService.class);
    StorefrontSpeechService speech=mock(StorefrontSpeechService.class);
    StorefrontSpeechController controller=new StorefrontSpeechController(identities,speech);
    MockHttpServletRequest request=new MockHttpServletRequest();
    @BeforeEach void setup(){
        request.setCookies(new Cookie(StorefrontController.SESSION_COOKIE,"session"),new Cookie(StorefrontController.DEVICE_COOKIE,"device"));
        when(identities.validCsrf("session","csrf")).thenReturn(true);
        when(identities.current("session","device")).thenReturn(Optional.of(session("journey")));
    }
    private StorefrontIdentityRepository.Session session(String id){
        Instant now=Instant.now();
        var journey=new StorefrontIdentityRepository.Journey(id,1,"device","GUEST","visitor",null,"conversation","storefront:guest:visitor","ACTIVE",1,now,now,now.plusSeconds(600),null,null);
        return new StorefrontIdentityRepository.Session("hash",1,"store","门店","device","kiosk","GUEST",null,null,id,"storefront:guest:visitor",now,now,now.plusSeconds(600),journey);
    }
    MockMultipartFile audio(){return new MockMultipartFile("audio","speech.webm","audio/webm",new byte[]{1,2,3});}
    @Test void statusRequiresOwnedActiveSessionAndCsrf(){
        assertThat(controller.status("wrong",request).getStatusCode().value()).isEqualTo(403);verifyNoInteractions(speech);
    }
    @Test void capabilitiesDeclareLocalRecognitionAndDurationLimit(){
        when(speech.status()).thenReturn(new StorefrontSpeechService.Status(true,true,true,120));
        var result=controller.status("csrf",request);
        assertThat(result.getStatusCode().value()).isEqualTo(200);assertThat(result.getBody()).isEqualTo(new StorefrontSpeechService.Status(true,true,true,120));
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
    }
    @Test void unauthorizedAudioNeverReachesRecognizer(){
        assertThat(controller.transcribe("wrong",audio(),request).getStatusCode().value()).isEqualTo(403);verifyNoInteractions(speech);
    }
    @Test void emptyOrOversizeAudioIsRejectedBeforeInference(){
        assertThat(controller.transcribe("csrf",null,request).getStatusCode().value()).isEqualTo(400);
        var large=new MockMultipartFile("audio","speech.wav","audio/wav",new byte[StorefrontSpeechService.MAX_AUDIO_BYTES+1]);
        assertThat(controller.transcribe("csrf",large,request).getStatusCode().value()).isEqualTo(413);verifyNoInteractions(speech);
    }
    @Test void transcriptOnlyReturnsEditableTextWithNoChatOrImageSideEffect(){
        var text=new StorefrontSpeechService.Transcript("不要牛仔裤","sensevoice-int8",true,4.2,200);
        when(speech.transcribe(any())).thenReturn(text);
        var result=controller.transcribe("csrf",audio(),request);
        assertThat(result.getStatusCode().value()).isEqualTo(200);assertThat(result.getBody()).isEqualTo(text);verify(speech).transcribe(new byte[]{1,2,3});
    }
    @Test void endedOrChangedJourneyCannotReceiveTranscript(){
        when(speech.transcribe(any())).thenReturn(new StorefrontSpeechService.Transcript("上一位顾客","sensevoice-int8",true,2,100));
        when(identities.current("session","device")).thenReturn(Optional.of(session("journey")),Optional.of(session("new-journey")));
        assertThat(controller.transcribe("csrf",audio(),request).getStatusCode().value()).isEqualTo(410);
    }
    @Test void malformedAudioGetsActionableInputError(){
        when(speech.transcribe(any())).thenThrow(new StorefrontSpeechService.Failure("INVALID_AUDIO"));
        var result=controller.transcribe("csrf",audio(),request);assertThat(result.getStatusCode().value()).isEqualTo(400);
        assertThat(((StorefrontAgentController.ErrorView)result.getBody()).code()).isEqualTo("INVALID_AUDIO");
    }
    @Test void timeoutAndConcurrencyKeepRetrySemantics(){
        when(speech.transcribe(any())).thenThrow(new StorefrontSpeechService.Failure("TIMEOUT"),new StorefrontSpeechService.Failure("BUSY"));
        assertThat(controller.transcribe("csrf",audio(),request).getStatusCode().value()).isEqualTo(503);
        assertThat(controller.transcribe("csrf",audio(),request).getStatusCode().value()).isEqualTo(429);
    }
}
