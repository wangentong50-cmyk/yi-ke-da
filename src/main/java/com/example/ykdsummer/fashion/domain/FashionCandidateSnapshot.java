package com.example.ykdsummer.fashion.domain;

/** Query-relative facts persisted beside an actually displayed, versioned catalog image. */
public record FashionCandidateSnapshot(String candidateCode,String imageAssetId,int imageAssetVersion,
        String imageSha256,String queryVersion,FashionColorMatch colorMatch) {
    public FashionCandidateSnapshot {
        colorMatch=colorMatch==null?FashionColorMatch.unspecified():colorMatch;
    }
    public static FashionCandidateSnapshot of(FashionExternalCandidate c,String version) {
        return new FashionCandidateSnapshot(c.candidateCode(),c.imageAssetId(),c.imageAssetVersion(),c.imageSha256(),version,c.colorMatch());
    }
    public boolean matches(FashionExternalCandidate c) {
        return c!=null&&java.util.Objects.equals(candidateCode,c.candidateCode())
            &&java.util.Objects.equals(imageAssetId,c.imageAssetId())&&imageAssetVersion==c.imageAssetVersion()
            &&java.util.Objects.equals(imageSha256,c.imageSha256())
            &&("UNSPECIFIED".equals(colorMatch.mode())||FashionColorTaxonomy.code(colorMatch.actualColor()).equals(FashionColorTaxonomy.code(c.colorPrimary())));
    }
}
