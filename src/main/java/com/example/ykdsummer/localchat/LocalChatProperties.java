package com.example.ykdsummer.localchat;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.local-chat")
public class LocalChatProperties {
    private boolean enabled;
    private boolean sessionPersistenceRequired;
    private boolean secureCookie;
    private int port = 8082;
    private String bindAddress = "127.0.0.1";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isSessionPersistenceRequired() { return sessionPersistenceRequired; }
    public void setSessionPersistenceRequired(boolean required) { sessionPersistenceRequired = required; }
    public boolean isSecureCookie() { return secureCookie; }
    public void setSecureCookie(boolean secureCookie) { this.secureCookie = secureCookie; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port >= 1024 && port <= 65535 ? port : 8082; }
    public String getBindAddress() { return bindAddress; }
    public void setBindAddress(String bindAddress) {
        // The local workbench is deliberately never allowed to bind a LAN or public interface.
        this.bindAddress = "127.0.0.1";
    }
}
