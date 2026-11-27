package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.assertj.core.api.Assertions.*;

class PlannedColorInterpretationBoundaryTest {
    static Set<String> families(){return FashionColorTaxonomy.shades().values().stream().map(FashionColorTaxonomy.Shade::family).collect(java.util.stream.Collectors.toSet());}
    @ParameterizedTest @MethodSource("families")
    void interpretationSuggestionsCannotEscapeAnyPaletteFamily(String family) throws Exception {
        var json=new ObjectMapper();String other=families().stream().filter(f->!f.equals(family)).findFirst().orElseThrow();
        var c=new ColorConstraint("TOP",family,ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"用户原话",ColorConstraint.Requirement.PREFERRED,true,List.of(),family);
        var node=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(c);node.set("interpretedAlternatives",json.valueToTree(List.of(family,other)));
        var result=PlannedColorPolicy.read(json.createArrayNode().add(node),json).getFirst();
        assertThat(result.interpretedAlternatives()).containsExactly(family);
        node.put("operation","EXCLUDE");node.put("requirement","REQUIRED");
        assertThatThrownBy(()->PlannedColorPolicy.read(json.createArrayNode().add(node),json)).isInstanceOf(IllegalArgumentException.class);
    }
}
