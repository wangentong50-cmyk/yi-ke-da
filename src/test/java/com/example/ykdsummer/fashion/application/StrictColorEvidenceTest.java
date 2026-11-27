package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.domain.ColorConstraint;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class StrictColorEvidenceTest {
    ColorConstraint color(String evidence,ColorConstraint.Operation operation,ColorConstraint.Requirement requirement){
        return new ColorConstraint("JEANS","DARK",operation,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,evidence,requirement,true);
    }
    @ParameterizedTest @ValueSource(strings={"深色的牛仔裤","保留我照片里的上衣，搭配深色牛仔裤","我想要深色牛仔裤","不必一定要深色","不需要严格深色"})
    void ordinaryPositiveAndNegatedStrictnessCannotBecomeRequired(String raw){
        assertThatThrownBy(()->PlannedColorPolicy.validate(raw,List.of(color(raw,ColorConstraint.Operation.INCLUDE,ColorConstraint.Requirement.REQUIRED))))
            .isInstanceOf(PipelineDiagnostics.PlanFieldException.class).hasMessageContaining("PREFERRED");
        assertThat(PlannedColorPolicy.validate(raw,List.of(color(raw,ColorConstraint.Operation.INCLUDE,ColorConstraint.Requirement.PREFERRED))).constraints()).hasSize(1);
    }
    @ParameterizedTest @ValueSource(strings={"必须深色","只能深色","只接受深色","深色，不接受替代","只找深色牛仔裤","只推荐深色","仅接受深色"})
    void explicitStrictEvidenceRemainsRequired(String raw){
        assertThat(PlannedColorPolicy.validate(raw,List.of(color(raw,ColorConstraint.Operation.INCLUDE,ColorConstraint.Requirement.REQUIRED))).constraints())
            .singleElement().extracting(ColorConstraint::requirement).isEqualTo(ColorConstraint.Requirement.REQUIRED);
    }
    @ParameterizedTest @ValueSource(strings={"不要深色牛仔裤","以后别给我深色的"})
    void negativeHardLimitsDoNotNeedPositiveStrictnessPhrases(String raw){
        assertThat(PlannedColorPolicy.validate(raw,List.of(color(raw,ColorConstraint.Operation.EXCLUDE,ColorConstraint.Requirement.REQUIRED))).constraints())
            .singleElement().extracting(ColorConstraint::operation).isEqualTo(ColorConstraint.Operation.EXCLUDE);
    }
}
