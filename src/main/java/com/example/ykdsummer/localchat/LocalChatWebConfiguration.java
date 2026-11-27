package com.example.ykdsummer.localchat;

import org.apache.catalina.connector.Connector;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(LocalChatProperties.class)
public class LocalChatWebConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "app.local-chat", name = "enabled", havingValue = "true")
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> localChatConnector(
            LocalChatProperties properties
    ) {
        return factory -> {
            Connector connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
            connector.setPort(properties.getPort());
            connector.setProperty("address", properties.getBindAddress());
            connector.setProperty("maxThreads", "16");
            connector.setProperty("acceptCount", "32");
            factory.addAdditionalTomcatConnectors(connector);
        };
    }
}
