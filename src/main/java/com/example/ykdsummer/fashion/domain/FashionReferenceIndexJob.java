package com.example.ykdsummer.fashion.domain;

public record FashionReferenceIndexJob(long id, long referenceLookId, String operation, int attempts,long generation) {
    public FashionReferenceIndexJob(long id,long referenceLookId,String operation,int attempts){this(id,referenceLookId,operation,attempts,0);}
}
