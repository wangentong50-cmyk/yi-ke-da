package com.example.ykdsummer.ai.port;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;

/** Outbound port for downloading provider-returned image URLs under a shared security policy. */
public interface RemoteMediaPort {
    RemoteImage downloadImage(String url, Duration timeout, int maxBytes, Set<String> trustedPrivateHosts)
            throws IOException, InterruptedException;

    record RemoteImage(byte[] bytes, String mediaType, String finalUrl) {
        public RemoteImage {
            bytes = bytes == null ? new byte[0] : bytes.clone();
            mediaType = mediaType == null ? "" : mediaType;
            finalUrl = finalUrl == null ? "" : finalUrl;
        }
    }
}
