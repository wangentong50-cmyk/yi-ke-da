package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.fashion.application.FashionResponseEvidenceGuard;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class TerminalToolFailureDeliveryTest {
    @ParameterizedTest @ValueSource(booleans={true,false})
    void onlyAnExecutedAuthorizedToolCanDeliverAnUnavailableReplyWithoutBeingReplanned(boolean authorized){
        String tool="search_quoted_companions",message="原衣物外观核对暂不可用，原衣物和要求已保留，请稍后重试。";
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of(tool),"","SEARCH_QUOTED_COMPANIONS","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE","TOP",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
        int[] calls={0};LlmGateway gateway=(history,prompt,images,files)->{calls[0]++;return new LlmGateway.ModelReply(message,"test",List.of(),AiModelUsage.unknown(),"chat-completions",List.of(new ToolExecutionEvidence("EXECUTION_UNAVAILABLE",authorized?tool:"unrelated_tool","ORIGINAL_GARMENT_PREPARATION_UNAVAILABLE",0)),plan);};
        var service=new AiChatService(new AiProperties(),gateway);service.setFashionResponseEvidenceGuard(new FashionResponseEvidenceGuard());
        var answer=service.answerRich("storefront:test","保留照片中的裤子，找三件上衣搭配。",List.of(),List.of());
        assertThat(answer.artifacts()).isEmpty();
        if(authorized){assertThat(answer.text()).isEqualTo(message);assertThat(calls[0]).isEqualTo(1);}else assertThat(answer.text()).isNotEqualTo(message);
    }
}
