package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract;

/** Pinned, owned references for recovery and review. Never contains credentials or inline pixels. */
public final class ImageRenderScope implements AutoCloseable {
    private static final ThreadLocal<References> CURRENT=new ThreadLocal<>();
    private final References previous;
    private ImageRenderScope(References references){previous=CURRENT.get();CURRENT.set(references);}
    public static ImageRenderScope open(String user,StoredImage person,StoredImage garment,String category){
        return open(user,person,garment,category,FashionTryOnContract.empty());
    }
    public static ImageRenderScope open(String user,StoredImage person,StoredImage garment,String category,FashionTryOnContract contract){
        return new ImageRenderScope(new References(user,person.assetId(),person.version(),garment.assetId(),garment.version(),category,contract));
    }
    public static References current(){return CURRENT.get();}
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
    public record References(String user,String personAsset,int personVersion,String garmentAsset,int garmentVersion,String category,FashionTryOnContract tryOnContract) {
        public References(String user,String personAsset,int personVersion,String garmentAsset,int garmentVersion,String category){
            this(user,personAsset,personVersion,garmentAsset,garmentVersion,category,FashionTryOnContract.empty());
        }
        public References { tryOnContract=tryOnContract==null?FashionTryOnContract.empty():tryOnContract; }
    }
}
