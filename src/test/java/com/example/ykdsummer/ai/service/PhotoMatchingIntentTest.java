package com.example.ykdsummer.ai.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;

class PhotoMatchingIntentTest {
    @ParameterizedTest @CsvSource({"配上装,BOTTOM","配下装,TOP","帮我配一件蓝色上衣,BOTTOM","找樱花粉上衣,BOTTOM","想换条裤子,TOP","给这个黑白上衣搭配裤子,TOP","找蓝色上衣搭配这条裤子,BOTTOM","用这件酒红上衣配下装,TOP","保留外套找裤子,OUTERWEAR","上衣搭下装,TOP","下装搭上衣,BOTTOM"})
    void knownDirectionSelectsExistingGarment(String request,String source){var scope=PhotoMatchingIntent.resolve(request);assertThat(scope.needsDirection()).isFalse();assertThat(scope.categories()).containsExactly(source);}
    @Test void ambiguousRequestDoesNotGuessDirection(){for(String prompt:List.of("","帮我搭配","上装或下装都可以","顾客进入了用我的衣服搭配，并上传了自己的照片。保留上衣推荐下装，或保留下装推荐上衣。"))assertThat(PhotoMatchingIntent.resolve(prompt).needsDirection()).as(prompt).isTrue();}
    @Test void actualCustomerChoiceOverridesTheGenericScenario(){var scope=PhotoMatchingIntent.resolve(com.example.ykdsummer.storefront.StorefrontScenario.MY_CLOTHES.instruction()+"\n顾客补充：配上装");assertThat(scope.categories()).containsExactly("BOTTOM");}
    @Test void buttonsKeepOriginalRequestAndResolveSourceInsteadOfChangingTargetColor(){String prompt=PhotoMatchingIntent.directionPrompt("春天通勤，不要红色", "BOTTOM");assertThat(prompt).contains("春天通勤，不要红色");assertThat(PhotoMatchingIntent.resolve(prompt).categories()).containsExactly("BOTTOM");assertThatThrownBy(()->PhotoMatchingIntent.directionPrompt("", "BAG")).isInstanceOf(IllegalArgumentException.class);}
    @Test void explicitRecognitionDefaultsToTopAndBottomWithoutAccessories(){assertThat(PhotoMatchingIntent.resolve("只识别衣物").categories()).containsExactlyInAnyOrder("TOP","BOTTOM");assertThat(PhotoMatchingIntent.resolve("保留上衣和裤子").categories()).containsExactlyInAnyOrder("TOP","BOTTOM");}
}
