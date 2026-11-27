package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Text-only route/guide/expert accounting. Other provider adapters require separate coverage. */
@Component
@ConditionalOnProperty(name="app.ai.cost-ledger.enabled",havingValue="true")
public class GuideCostAccounting {
    private final AiCostLedger ledger;
    private final BigDecimal inputPrice,outputPrice,journeyLimit;
    private final String model,currency,pricingSource;
    @Value("${app.ai.cost-ledger.transport-enabled:false}") private boolean transportEnabled;
    public GuideCostAccounting(AiCostLedger ledger,
            @Value("${app.ai.cost-ledger.input-price-per-million:-1}") BigDecimal inputPrice,
            @Value("${app.ai.cost-ledger.output-price-per-million:-1}") BigDecimal outputPrice,
            @Value("${app.ai.cost-ledger.journey-limit:0}") BigDecimal journeyLimit,
            @Value("${app.ai.cost-ledger.model:}") String model,
            @Value("${app.ai.cost-ledger.currency:}") String currency,
            @Value("${app.ai.cost-ledger.pricing-source:}") String pricingSource) {
        this.ledger=ledger;this.inputPrice=inputPrice;this.outputPrice=outputPrice;this.journeyLimit=journeyLimit;
        this.model=model;this.currency=currency;this.pricingSource=pricingSource;
    }
    public Future<ChatResponse> submit(ExecutorService executor,ChatModel chat,Prompt prompt,String kind) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||scope.journeyId().isBlank()||scope.requestId().isBlank())
            throw new IllegalStateException("Cost accounting requires owned journey scope");
        if(transportEnabled)return executor.submit(()->{try(var restored=RecommendationPreferenceContext.restore(scope)){return chat.call(prompt);}});
        if(inputPrice.signum()<0||outputPrice.signum()<0||journeyLimit.signum()<=0||model.isBlank()||currency.isBlank()||pricingSource.isBlank())
            throw new IllegalStateException("Cost ledger requires explicit model pricing and journey limit");
        String configured=chat.getDefaultOptions()==null?"":chat.getDefaultOptions().getModel();
        if(!model.equals(configured))throw new IllegalStateException("Provider model does not match priced model");
        Integer max=prompt.getOptions()==null?null:prompt.getOptions().getMaxTokens();
        if(max==null||max<=0)throw new IllegalStateException("Paid guide request requires explicit output cap");
        // A conservative byte count for this text-only prompt; no image/tool-response token assumptions.
        long bytes=prompt.getContents().getBytes(StandardCharsets.UTF_8).length;
        BigDecimal ceiling=price(bytes,max).max(new BigDecimal("0.000001"));
        var ticket=ledger.reserve(scope.userId(),scope.journeyId(),scope.requestId(),kind,model,currency,journeyLimit,ceiling,pricingSource);
        Future<ChatResponse> future;
        try {
            future=executor.submit(()->{
                ledger.submitted(ticket);long started=System.nanoTime();
                try {
                    var response=chat.call(prompt);long elapsed=(System.nanoTime()-started)/1_000_000;
                    var usage=response==null||response.getMetadata()==null?null:response.getMetadata().getUsage();
                    var responseModel=response==null||response.getMetadata()==null?"":response.getMetadata().getModel();
                    if(usage==null||usage.getPromptTokens()==null||usage.getCompletionTokens()==null||!model.equals(responseModel))
                        ledger.unknown(ticket,elapsed);
                    else ledger.reported(ticket,price(usage.getPromptTokens(),usage.getCompletionTokens()),usage.getPromptTokens(),usage.getCompletionTokens(),elapsed,
                        response.getMetadata().getId()==null?"":response.getMetadata().getId());
                    return response;
                }catch(RuntimeException failure){ledger.unknown(ticket,(System.nanoTime()-started)/1_000_000);throw failure;}
            });
        }catch(RejectedExecutionException busy){ledger.notSubmitted(ticket);throw busy;}
        return new Future<>() {
            public boolean cancel(boolean interrupt){boolean changed=future.cancel(interrupt);if(changed){ledger.unknown(ticket,0);ledger.notSubmitted(ticket);}return changed;}
            public boolean isCancelled(){return future.isCancelled();}
            public boolean isDone(){return future.isDone();}
            public ChatResponse get()throws InterruptedException,ExecutionException{return future.get();}
            public ChatResponse get(long timeout,TimeUnit unit)throws InterruptedException,ExecutionException,TimeoutException{return future.get(timeout,unit);}
        };
    }
    private BigDecimal price(long input,long output){return inputPrice.multiply(BigDecimal.valueOf(input)).add(outputPrice.multiply(BigDecimal.valueOf(output))).divide(BigDecimal.valueOf(1_000_000),6,RoundingMode.CEILING);}
}
