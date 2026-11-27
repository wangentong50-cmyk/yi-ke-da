package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.fashion.application.FashionResponseEvidenceGuard;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PlannerClarificationDeliveryTest {
    @Test void anUnresolvedTwoPantsTryonKeepsItsQuestionInsteadOfClaimingASubmissionFailed(){
        String question="你引用了两件裤子，请只引用要保留的那条再发送。";
        int[] calls={0};
        LlmGateway gateway=(history,prompt,images,files)->{calls[0]++;return new LlmGateway.ModelReply(question,"llm-tool-route-planner",List.of(),AiModelUsage.unknown(),"llm-tool-route-planner",List.of());};
        var service=new AiChatService(new AiProperties(),gateway);service.setFashionResponseEvidenceGuard(new FashionResponseEvidenceGuard());
        var answer=service.answerRich("storefront:test","将引用的这一套穿到我身上试试。",List.of(),List.of());
        assertThat(answer.text()).isEqualTo(question);assertThat(answer.artifacts()).isEmpty();assertThat(calls[0]).isEqualTo(1);
    }
}
