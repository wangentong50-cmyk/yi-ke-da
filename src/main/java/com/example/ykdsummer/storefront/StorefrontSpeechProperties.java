package com.example.ykdsummer.storefront;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.storefront.speech")
public class StorefrontSpeechProperties {
    private boolean enabled;
    private String python = ".runtime/speech/venv/Scripts/python.exe";
    private String worker = "scripts/offline-speech-worker.py";
    private String modelDirectory = ".runtime/speech/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17";
    private String ffmpeg = "ffmpeg";
    public boolean isEnabled(){return enabled;}
    public void setEnabled(boolean value){enabled=value;}
    public String getPython(){return python;}
    public void setPython(String value){python=value;}
    public String getWorker(){return worker;}
    public void setWorker(String value){worker=value;}
    public String getModelDirectory(){return modelDirectory;}
    public void setModelDirectory(String value){modelDirectory=value;}
    public String getFfmpeg(){return ffmpeg;}
    public void setFfmpeg(String value){ffmpeg=value;}
}
