package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import org.springframework.beans.factory.ObjectProvider;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;
class ColorLongTermPreferenceServiceTest {
    @Test void twoColorsAreVerifiedBeforeOneTransactionalBatchWrite(){
        var verifier=mock(LlmToolRoutePlanner.class);var core=mock(FashionCoreService.class);
        ObjectProvider<FashionCoreService> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(core);
        when(verifier.verifiesLongTermPreference(anyString(),eq("COLOR"),anyString(),eq("NEGATIVE"),eq(""),eq("EXCLUDE"))).thenReturn(true);
        var result=new ColorLongTermPreferenceService(verifier,provider).handle("user","以后不要推荐深蓝色、酒红色的衣服");
        assertThat(result).isPresent();verify(core).updatePreferences(eq("user"),argThat(list->list.size()==2&&list.stream().allMatch(p->p.scopeType().equals("EXPLICIT_GLOBAL"))));
        verify(verifier,times(2)).verifiesLongTermPreference(anyString(),eq("COLOR"),anyString(),eq("NEGATIVE"),eq(""),eq("EXCLUDE"));
    }
    @Test void aRejectedSecondMeaningNeverSavesOnlyTheFirstColor(){
        var verifier=mock(LlmToolRoutePlanner.class);var core=mock(FashionCoreService.class);
        ObjectProvider<FashionCoreService> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(core);
        when(verifier.verifiesLongTermPreference(anyString(),anyString(),anyString(),anyString(),anyString(),anyString())).thenReturn(true,false);
        new ColorLongTermPreferenceService(verifier,provider).handle("user","以后不要推荐深蓝色、酒红色的衣服");verifyNoInteractions(core);
    }
    @Test void temporaryStatementDoesNotWriteLongTermMemory(){
        var verifier=mock(LlmToolRoutePlanner.class);ObjectProvider<FashionCoreService> provider=mock(ObjectProvider.class);
        assertThat(new ColorLongTermPreferenceService(verifier,provider).handle("user","本次对话衬衫不要酒红色")).isEmpty();verifyNoInteractions(verifier,provider);
    }
}
