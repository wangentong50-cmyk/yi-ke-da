package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.ai.service.JsonOutputContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class PlannedColorStrengthEvidenceTest {
    ColorConstraint color(String value,String evidence){
        return new ColorConstraint("TOP",value,ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,
            value.equals("LIGHT")?ColorConstraint.MatchScope.TONE:ColorConstraint.MatchScope.FAMILY,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,evidence,ColorConstraint.Requirement.PREFERRED,true);
    }
    @ParameterizedTest @ValueSource(strings={"GRAY","BROWN","BLUE","RED","GREEN","LIGHT"})
    void ordinaryColorSelectionCannotSilentlyBecomeUnboundedRanking(String value){
        var c=color(value,"普通颜色上衣");
        assertThatThrownBy(()->PlannedColorPolicy.validate("找普通颜色上衣",List.of(c))).hasMessageContaining("HARD+PREFERRED");
        var optional=color(value,"最好这个颜色，其他也可以");
        assertThat(PlannedColorPolicy.validate("最好这个颜色，其他也可以",List.of(optional)).constraints()).containsExactly(optional);
    }
    @Test void newGuideSchemaHasOnePlaceForColorsRatherThanAnUnverifiedPreferenceBypass(){
        var schema=new ObjectMapper().valueToTree(JsonOutputContract.GUIDE_ACTION.schema());
        var properties=schema.path("properties").path("query").path("properties").path("preferred").path("properties");
        assertThat(properties.has("STYLE")).isTrue();
        assertThat(properties.has("COLOR")).isFalse();assertThat(properties.has("COLOR_TONE")).isFalse();
    }
    @Test void exclusionInterpretationMistakesHaveFieldLevelRepairInstructionsInsteadOfAnOpaqueConstructorError(){
        var json=new ObjectMapper();var c=new ColorConstraint("TOP","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"不要黑色");
        var item=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(c);item.put("interpretationFamily","BLACK");
        assertThatThrownBy(()->PlannedColorPolicy.read(json.createArrayNode().add(item),json)).hasMessageContaining("interpretationFamily必须是空字符串");
        item.put("interpretationFamily","");assertThat(PlannedColorPolicy.read(json.createArrayNode().add(item),json)).containsExactly(c);
    }
}
