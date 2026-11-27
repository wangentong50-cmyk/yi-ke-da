package com.example.ykdsummer.ai.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Separate image-only credentials. Disabled until a complete fallback connection is supplied. */
@Component
@ConfigurationProperties(prefix="app.ai.image-fallback")
public class ImageFallbackProperties {
    private boolean enabled;
    private boolean preferred;
    private boolean failoverOnUncertain;
    private boolean nativeAsync;
    private boolean secondaryEnabled=true;
    private String mediaSize="2K",outputFormat="jpeg";
    private Duration pollInterval=Duration.ofSeconds(3),submitTimeout=Duration.ofSeconds(120),queryTimeout=Duration.ofSeconds(12),secondaryTimeout=Duration.ofSeconds(150),recoveryWindow=Duration.ofMinutes(15);
    private String baseUrl="https://api.lk888.ai/v1",apiKey="not-configured",model="tt-image-2";
    private Duration timeout=Duration.ofSeconds(120);
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean value){enabled=value;}
    public boolean isPreferred(){return preferred;} public void setPreferred(boolean value){preferred=value;}
    public boolean isFailoverOnUncertain(){return failoverOnUncertain;} public void setFailoverOnUncertain(boolean value){failoverOnUncertain=value;}
    public boolean isNativeAsync(){return nativeAsync;} public void setNativeAsync(boolean value){nativeAsync=value;}
    public boolean isSecondaryEnabled(){return secondaryEnabled;} public void setSecondaryEnabled(boolean value){secondaryEnabled=value;}
    public String getMediaSize(){return mediaSize;} public void setMediaSize(String value){mediaSize=value;}
    public String getOutputFormat(){return outputFormat;} public void setOutputFormat(String value){outputFormat=value;}
    public Duration getPollInterval(){return pollInterval;} public void setPollInterval(Duration v){pollInterval=positive(v,"poll interval");}
    public Duration getSubmitTimeout(){return submitTimeout;} public void setSubmitTimeout(Duration v){submitTimeout=positive(v,"submit timeout");}
    public Duration getQueryTimeout(){return queryTimeout;} public void setQueryTimeout(Duration v){queryTimeout=positive(v,"query timeout");}
    public Duration getSecondaryTimeout(){return secondaryTimeout;} public void setSecondaryTimeout(Duration v){secondaryTimeout=positive(v,"secondary timeout");}
    public Duration getRecoveryWindow(){return recoveryWindow;} public void setRecoveryWindow(Duration v){recoveryWindow=positive(v,"recovery window");}
    private static Duration positive(Duration v,String name){if(v==null||!v.isPositive())throw new IllegalArgumentException("Invalid image "+name);return v;}
    public String getBaseUrl(){return baseUrl;} public void setBaseUrl(String value){baseUrl=value;}
    public String getApiKey(){return apiKey;} public void setApiKey(String value){apiKey=value;}
    public String getModel(){return model;} public void setModel(String value){model=value;}
    public Duration getTimeout(){return timeout;} public void setTimeout(Duration value){timeout=value;}
    public boolean configured(){return enabled&&apiKey!=null&&!apiKey.isBlank()&&!apiKey.equals("not-configured")&&baseUrl!=null&&!baseUrl.isBlank()&&model!=null&&!model.isBlank();}
}
