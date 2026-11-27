package com.example.ykdsummer.fashion.application;

/** Typed submission rejection: no image task has been created. */
public final class FashionGarmentSourceException extends IllegalStateException {
    private final String code;
    private final String field;
    public FashionGarmentSourceException(String code){this(code,"source");}
    public FashionGarmentSourceException(String code,String field){super(message(code));this.code=code;this.field=field;}
    public String code(){return code;}
    public String field(){return field;}
    public static String message(String code){return switch(code){
        case "GARMENT_COLOR_CONFLICT" -> "当前搭配与已确认的颜色条件不一致，试穿未提交。请调整对应衣物或条件。";
        case "GARMENT_SOURCE_MISSING" -> "这套搭配的衣物来源记录不完整，试穿未提交。请重新选择衣物生成搭配图。";
        case "GARMENT_SOURCE_CHANGED" -> "这套搭配的原图或版本已变化，试穿未提交。请按原条件重新选择衣物。";
        case "GARMENT_SOURCE_UNAVAILABLE" -> "衣物来源暂时无法核实，试穿未提交。选款已保留，可以重试。";
        default -> "这套搭配的衣物归属无法核实，试穿未提交。请重新选择当前会话中的衣物。";
    };}
}
