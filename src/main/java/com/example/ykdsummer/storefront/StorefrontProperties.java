package com.example.ykdsummer.storefront;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.storefront")
public class StorefrontProperties {
    private boolean enabled;
    private boolean secureCookie = true;
    private boolean retentionEnabled;
    private String storeCode = "default-store";
    private String storeName = "AI 穿搭门店";
    private String deviceId = "00000000-0000-0000-0000-000000000001";
    private String deviceCode = "kiosk-1";
    private String deviceName = "门店穿搭大屏 1";
    private String deviceActivationToken = "";
    private Duration guestSessionTtl = Duration.ofMinutes(30);
    private Duration memberSessionTtl = Duration.ofHours(8);
    private Duration journeyTtl = Duration.ofMinutes(45);
    private Duration mediaRetention = Duration.ofDays(30);
    private String photoProcessingConsentVersion = "LOCAL-TEST-v2";
    private String photoProcessingConsentNotice = "本机测试说明：你拍摄或选择的照片会发送到本机配置的 AI 视觉/图片服务，用于服装识别、搭配推荐及人物照片质量检查。合格照片可作为本次试穿模板，只有你确认试穿后才生成上身效果；也可重新拍照。请只使用本人或已获授权的照片。";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isSecureCookie() { return secureCookie; }
    public void setSecureCookie(boolean secureCookie) { this.secureCookie = secureCookie; }
    public boolean isRetentionEnabled() { return retentionEnabled; }
    public void setRetentionEnabled(boolean retentionEnabled) { this.retentionEnabled = retentionEnabled; }
    public String getStoreCode() { return storeCode; }
    public void setStoreCode(String storeCode) { this.storeCode = clean(storeCode, "default-store"); }
    public String getStoreName() { return storeName; }
    public void setStoreName(String storeName) { this.storeName = clean(storeName, "AI 穿搭门店"); }
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = clean(deviceId, this.deviceId); }
    public String getDeviceCode() { return deviceCode; }
    public void setDeviceCode(String deviceCode) { this.deviceCode = clean(deviceCode, "kiosk-1"); }
    public String getDeviceName() { return deviceName; }
    public void setDeviceName(String deviceName) { this.deviceName = clean(deviceName, "门店穿搭大屏 1"); }
    public String getDeviceActivationToken() { return deviceActivationToken; }
    public void setDeviceActivationToken(String token) { this.deviceActivationToken = token == null ? "" : token.strip(); }
    public Duration getGuestSessionTtl() { return guestSessionTtl; }
    public void setGuestSessionTtl(Duration value) { guestSessionTtl = positive(value, Duration.ofMinutes(30)); }
    public Duration getMemberSessionTtl() { return memberSessionTtl; }
    public void setMemberSessionTtl(Duration value) { memberSessionTtl = positive(value, Duration.ofHours(8)); }
    public Duration getJourneyTtl() { return journeyTtl; }
    public void setJourneyTtl(Duration value) { journeyTtl = positive(value, Duration.ofMinutes(45)); }
    public Duration getMediaRetention() { return mediaRetention; }
    public void setMediaRetention(Duration value) { mediaRetention = positive(value, Duration.ofDays(30)); }
    public String getPhotoProcessingConsentVersion() { return photoProcessingConsentVersion; }
    public void setPhotoProcessingConsentVersion(String value) {
        photoProcessingConsentVersion = clean(value, "LOCAL-TEST-v1");
    }
    public String getPhotoProcessingConsentNotice() { return photoProcessingConsentNotice; }
    public void setPhotoProcessingConsentNotice(String value) {
        photoProcessingConsentNotice = clean(value, "");
    }

    private static String clean(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isNegative() || value.isZero() ? fallback : value;
    }
}
