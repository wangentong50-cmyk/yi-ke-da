package com.example.ykdsummer.ai.config;

import com.example.ykdsummer.ai.service.ProviderCostAccounting;
import com.example.ykdsummer.ai.service.ProviderCostHttpInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Configuration
@ConditionalOnProperty(name={"app.ai.cost-ledger.enabled","app.ai.cost-ledger.transport-enabled"},havingValue="true")
public class ProviderCostTransportConfiguration {
    @Bean RestClientCustomizer providerCostCustomizer(ProviderCostAccounting accounting,ObjectMapper json){
        return builder->builder.requestInterceptors(list->{if(list.stream().noneMatch(i->i instanceof ProviderCostHttpInterceptor))
            list.add(new ProviderCostHttpInterceptor(accounting,json));});
    }
}
