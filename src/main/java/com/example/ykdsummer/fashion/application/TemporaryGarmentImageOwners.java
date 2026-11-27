package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.common.security.OpaqueUserKey;

public final class TemporaryGarmentImageOwners {
    private TemporaryGarmentImageOwners() { }
    public static String cutout(String user,String reference){return "temporary-cutout:"+OpaqueUserKey.from(user+"\n"+reference);}
    static String candidate(String user,String session,String candidate,int version){
        return "temporary-external:"+OpaqueUserKey.from(user+"\n"+session+"\n"+candidate+"\n"+version);
    }
}
