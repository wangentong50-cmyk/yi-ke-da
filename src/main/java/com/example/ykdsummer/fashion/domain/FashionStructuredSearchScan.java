package com.example.ykdsummer.fashion.domain;

/** A bounded structured search observation; result exhaustion and budget exhaustion are different facts. */
public record FashionStructuredSearchScan(String completion,int scanned,int pages,long elapsedMs) { }
