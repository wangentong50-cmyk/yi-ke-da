package com.example.ykdsummer.storefront;

import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.assertj.core.api.Assertions.*;

class StorefrontTryOnCaptionMatrixTest {
    static Stream<Arguments> cases() {
        return Stream.of("", "这是试穿人物照片").flatMap(text->Arrays.stream(StorefrontPhotoPurpose.values())
            .flatMap(purpose->Stream.of("TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT","TRY_ON_SINGLE","", "MY_CLOTHES")
                .flatMap(action->Stream.of(false,true).map(scenario->Arguments.of(text,purpose,action,scenario)))));
    }
    @ParameterizedTest @MethodSource("cases")
    void captionsOnlyContinueAnExplicitTryOnPurposeAndTypedPendingWorkflow(String text,StorefrontPhotoPurpose purpose,String action,boolean scenario) {
        var payload=new StorefrontMessageProcessor.MessagePayload(text,scenario?"TOPS":null,List.of(),action,"board","fingerprint",purpose);
        boolean expected=!scenario&&Set.of("TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT","TRY_ON_SINGLE").contains(action)
            &&purpose!=StorefrontPhotoPurpose.REPLACE_PERSON&&(text.isBlank()||purpose==StorefrontPhotoPurpose.TRY_ON);
        assertThat(StorefrontMessageProcessor.tryOnPhotoContinuationEligible(payload)).isEqualTo(expected);
    }
}
