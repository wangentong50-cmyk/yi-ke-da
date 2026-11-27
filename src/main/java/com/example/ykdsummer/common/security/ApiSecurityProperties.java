package com.example.ykdsummer.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Local debug API boundary. It does not trust proxy headers by default. */
@Component
@ConfigurationProperties("app.api-security")
public class ApiSecurityProperties {
    private boolean localhostOnly = true;

    public boolean isLocalhostOnly() { return localhostOnly; }
    public void setLocalhostOnly(boolean localhostOnly) { this.localhostOnly = localhostOnly; }
}
