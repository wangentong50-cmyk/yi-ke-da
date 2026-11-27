package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import java.util.List;

/** EXHAUSTED alone proves the structured source was fully examined under the hard criteria. */
public record FashionReferenceSearchPage(List<FashionReferenceLook> looks,Completion completion,int scanned,int pages,long elapsedMs){
    public enum Completion { EXHAUSTED, RESULT_LIMIT, SCAN_LIMIT, TIME_LIMIT, LEGACY_SNAPSHOT }
    public FashionReferenceSearchPage {looks=List.copyOf(looks);}
    public boolean exhausted(){return completion==Completion.EXHAUSTED;}
    public boolean budgetLimited(){return completion==Completion.SCAN_LIMIT||completion==Completion.TIME_LIMIT;}
}
