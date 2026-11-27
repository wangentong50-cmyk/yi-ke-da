package com.example.ykdsummer.ai.memory;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.ai.memory")
public class ConversationMemoryProperties {
    private boolean enabled;
    private boolean summarizationEnabled;
    private int retentionDays = 90;
    private int triggerMessages = 20;
    private int keepMessages = 10;
    private int maxSnapshotMessages = 200;
    private int summaryMaxCharacters = 1600;
    private int maxContextCharacters = 24000;
    private String summaryModel = "";
    private int summaryJobBatchSize = 4;
    private Duration summaryJobLease = Duration.ofMinutes(2);
    private Duration summaryJobRetryDelay = Duration.ofMinutes(1);

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean value) { enabled = value; }
    public boolean isSummarizationEnabled() { return summarizationEnabled; }
    public void setSummarizationEnabled(boolean value) { summarizationEnabled = value; }
    public int getRetentionDays() { return retentionDays; }
    public void setRetentionDays(int value) {
        if (value < 1 || value > 90) throw new IllegalArgumentException("memory retention must be 1..90 days");
        retentionDays = value;
    }
    public int getTriggerMessages() { return triggerMessages; }
    public void setTriggerMessages(int value) { triggerMessages = Math.max(4, value); }
    public int getKeepMessages() { return keepMessages; }
    public void setKeepMessages(int value) { keepMessages = Math.max(2, value); }
    public int getMaxSnapshotMessages() { return maxSnapshotMessages; }
    public void setMaxSnapshotMessages(int value) { maxSnapshotMessages = Math.max(20, Math.min(1000, value)); }
    public int getSummaryMaxCharacters() { return summaryMaxCharacters; }
    public void setSummaryMaxCharacters(int value) { summaryMaxCharacters = Math.max(200, Math.min(4000, value)); }
    public int getMaxContextCharacters() { return maxContextCharacters; }
    public void setMaxContextCharacters(int value) { maxContextCharacters = Math.max(2000, value); }
    public String getSummaryModel() { return summaryModel; }
    public void setSummaryModel(String value) { summaryModel = value == null ? "" : value.strip(); }
    public int getSummaryJobBatchSize() { return summaryJobBatchSize; }
    public void setSummaryJobBatchSize(int value) { summaryJobBatchSize = Math.max(1, Math.min(50, value)); }
    public Duration getSummaryJobLease() { return summaryJobLease; }
    public void setSummaryJobLease(Duration value) {
        summaryJobLease = value != null && !value.isNegative() && !value.isZero()
                ? value : Duration.ofMinutes(2);
    }
    public Duration getSummaryJobRetryDelay() { return summaryJobRetryDelay; }
    public void setSummaryJobRetryDelay(Duration value) {
        summaryJobRetryDelay = value != null && !value.isNegative() && !value.isZero()
                ? value : Duration.ofMinutes(1);
    }
}
