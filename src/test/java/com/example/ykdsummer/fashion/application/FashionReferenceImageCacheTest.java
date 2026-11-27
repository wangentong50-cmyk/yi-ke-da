package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.nio.file.Path;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FashionReferenceImageCacheTest{
 @Test void cacheIsVersionedAndReturnedBytesCannotPoisonLaterReaders(@TempDir Path directory)throws Exception{
  var store=spy(new LocalImageAssetStore(directory));var image=new BufferedImage(64,64,BufferedImage.TYPE_INT_RGB);var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);byte[] first=output.toByteArray();var saved=store.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,"public",first,"image/png");var refs=new FashionReferenceService(mock(FashionReferenceRepository.class),store);
  var returned=refs.garmentImage(saved.assetId(),1).orElseThrow();returned[0]=0;assertThat(refs.garmentImage(saved.assetId(),1).orElseThrow()).containsExactly(first);verify(store,times(1)).readBytes(saved);
  image.setRGB(0,0,0xffffff);output.reset();ImageIO.write(image,"png",output);byte[] second=output.toByteArray();var changed=store.saveRevision(FashionReferenceImportService.PUBLIC_ASSET_OWNER,saved.assetId(),"v2",second,null);assertThat(refs.garmentImage(saved.assetId(),changed.version()).orElseThrow()).containsExactly(second);assertThat(refs.garmentImage(saved.assetId(),1).orElseThrow()).containsExactly(first);
 }
 @Test void invalidImageBytesAreNeverCachedAsDeliverable(@TempDir Path directory){var store=new LocalImageAssetStore(directory);var saved=store.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,"broken",new byte[]{1,2},"image/png");var refs=new FashionReferenceService(mock(FashionReferenceRepository.class),store);assertThat(refs.garmentImage(saved.assetId(),1)).isEmpty();}
}
