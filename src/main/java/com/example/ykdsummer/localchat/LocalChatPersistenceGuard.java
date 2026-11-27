package com.example.ykdsummer.localchat;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Prevents a production web channel from silently starting with process-local guest identities. */
@Component
@ConditionalOnProperty(prefix = "app.local-chat", name = "enabled", havingValue = "true")
public class LocalChatPersistenceGuard implements ApplicationRunner {
    private final LocalChatProperties properties;
    private final boolean persistenceEnabled;

    public LocalChatPersistenceGuard(LocalChatProperties properties,
            @Value("${app.persistence.enabled:false}") boolean persistenceEnabled) {
        this.properties = properties;
        this.persistenceEnabled = persistenceEnabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (properties.isSessionPersistenceRequired() && !persistenceEnabled) {
            throw new IllegalStateException("app.local-chat.session-persistence-required=true needs app.persistence.enabled=true");
        }
        if (properties.isSessionPersistenceRequired() && !properties.isSecureCookie()) {
            throw new IllegalStateException("Persistent local chat sessions require app.local-chat.secure-cookie=true behind HTTPS");
        }
    }
}
