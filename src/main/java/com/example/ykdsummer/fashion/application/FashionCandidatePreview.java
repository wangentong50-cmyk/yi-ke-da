package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.io.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.util.*;

/** Bounded display thumbnail only; original bytes remain the final candidate and color evidence. */
public final class FashionCandidatePreview {
 private FashionCandidatePreview(){}
 public static Optional<FashionPipelineProgress.Preview> image(FashionExternalCandidate candidate,byte[] bytes){
  try{if(!Boolean.TRUE.equals(com.example.ykdsummer.ai.service.PhotoImageQuality.inspect(bytes).get("usable")))return Optional.empty();var original=ImageIO.read(new ByteArrayInputStream(bytes));if(original==null)return Optional.empty();double scale=Math.min(1d,320d/Math.max(original.getWidth(),original.getHeight()));var resized=new BufferedImage(Math.max(1,(int)(original.getWidth()*scale)),Math.max(1,(int)(original.getHeight()*scale)),BufferedImage.TYPE_INT_RGB);var g=resized.createGraphics();try{g.setColor(java.awt.Color.WHITE);g.fillRect(0,0,resized.getWidth(),resized.getHeight());g.drawImage(original,0,0,resized.getWidth(),resized.getHeight(),null);}finally{g.dispose();}var output=new ByteArrayOutputStream();ImageIO.write(resized,"jpeg",output);if(output.size()>150_000)return Optional.empty();return Optional.of(new FashionPipelineProgress.Preview(candidate.displayLabel(),"image/jpeg","data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(output.toByteArray())));
  }catch(IOException|RuntimeException failure){return Optional.empty();}
 }
}
