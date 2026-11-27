package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class WebpFrameGeometryTest {
    @Test void allHeaderTypesPreservePortraitLandscapeAndSquare() throws Exception {
        for(String type:new String[]{"VP8 ","VP8L","VP8X"}) {
            assertThat(OpenAiImageEditGateway.frameSize(webp(type,1080,1440))).isEqualTo("1024x1536");
            assertThat(OpenAiImageEditGateway.frameSize(webp(type,1440,1080))).isEqualTo("1536x1024");
            assertThat(OpenAiImageEditGateway.frameSize(webp(type,1080,1080))).isEqualTo("1024x1024");
        }
    }
    @Test void rejectsTruncatedContainersAndOverflowingChunks() {
        byte[] valid=webp("VP8X",1080,1440);
        assertThatThrownBy(()->OpenAiImageEditGateway.frameSize(Arrays.copyOf(valid,valid.length-1))).isInstanceOf(IOException.class);
        byte[] overflow=valid.clone();Arrays.fill(overflow,16,20,(byte)0xff);
        assertThatThrownBy(()->OpenAiImageEditGateway.frameSize(overflow)).isInstanceOf(IOException.class);
    }
    @Test void rejectsInvalidLossySignatureAndZeroDimensions() {
        byte[] invalid=webp("VP8 ",1080,1440);invalid[23]=0;
        assertThatThrownBy(()->OpenAiImageEditGateway.frameSize(invalid)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->OpenAiImageEditGateway.frameSize(webp("VP8 ",0,100))).isInstanceOf(IOException.class);
    }
    @Test void rejectsUnknownLosslessVersion() {
        byte[] invalid=webp("VP8L",1080,1440);invalid[24]|=(byte)0x20;
        assertThatThrownBy(()->OpenAiImageEditGateway.frameSize(invalid)).isInstanceOf(IOException.class);
    }
    @Test void skipsPaddedUnknownChunkWithoutAllocatingItsPayload() throws Exception {
        byte[] valid=webp("VP8L",1080,1440), prefixed=new byte[valid.length+10];
        System.arraycopy(valid,0,prefixed,0,12);
        System.arraycopy("META".getBytes(StandardCharsets.US_ASCII),0,prefixed,12,4);
        prefixed[16]=1;prefixed[20]=7;
        System.arraycopy(valid,12,prefixed,22,valid.length-12);
        ByteBuffer.wrap(prefixed).order(ByteOrder.LITTLE_ENDIAN).putInt(4,prefixed.length-8);
        assertThat(OpenAiImageEditGateway.frameSize(prefixed)).isEqualTo("1024x1536");
    }
    // Deliberate minimal geometry headers: this method tests header reading, not pixel decoding.
    static byte[] webp(String type,int width,int height) {
        int payload=type.equals("VP8L")?5:10;
        byte[] bytes=new byte[20+payload+(payload&1)];
        ByteBuffer buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(bytes.length-8)
            .put("WEBP".getBytes(StandardCharsets.US_ASCII)).put(type.getBytes(StandardCharsets.US_ASCII)).putInt(payload);
        if(type.equals("VP8X")) {
            for(int i=0;i<3;i++){bytes[24+i]=(byte)((width-1)>>(8*i));bytes[27+i]=(byte)((height-1)>>(8*i));}
        }else if(type.equals("VP8L")) {
            bytes[20]=0x2f;buffer.putInt(21,(width-1)|((height-1)<<14));
        }else {
            bytes[23]=(byte)0x9d;bytes[24]=1;bytes[25]=0x2a;
            buffer.putShort(26,(short)width).putShort(28,(short)height);
        }
        return bytes;
    }
}
