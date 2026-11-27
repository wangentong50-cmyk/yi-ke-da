package com.example.ykdsummer.fashion.domain;

import java.util.List;
import java.util.Locale;

/** Shared natural-language source boundary used before exposing or executing retrieval tools. */
public final class FashionSourceBoundary {
    private static final List<String> PERSONAL = List.of(
            "我的衣柜", "我衣柜", "个人衣柜", "我的衣橱", "我衣橱", "衣柜里的", "衣橱里的",
            "衣柜", "衣橱",
            "我的衣服", "我的上衣", "我的裤子", "我的下装", "我的外套", "我的裙子", "我的牛仔裤",
            "我自己的衣服", "我自己的上衣", "我自己的裤子", "我自己的下装", "我自己的外套",
            "自己已有", "我已有", "已有衣服", "我有的", "我这件", "我这条"
    );
    private static final List<String> PERSONAL_NEGATION = List.of(
            "不要我的衣柜", "不要我衣柜", "不要个人衣柜", "不是我的衣柜", "不是我衣柜",
            "不是个人衣柜", "不从我的衣柜", "不使用我的衣柜", "不用我的衣柜",
            "不要用我的衣柜", "不要用我衣柜", "不要使用我的衣柜", "不要使用我衣柜",
            "不要个人衣橱", "不要用我的衣橱", "不要使用我的衣橱",
            "不是我的衣服", "不是我的上衣", "不是我的裤子", "不是我的下装",
            "不要当作我的衣服", "不当作我的衣服", "不要算我的衣服", "不要作为我的衣服",
            "不要写入我的衣柜", "不写入我的衣柜", "不要存入我的衣柜", "不存入我的衣柜",
            "不要加入我的衣柜", "不加入我的衣柜", "不要放进我的衣柜", "不放进我的衣柜",
            "不要衣柜里的", "不用衣柜里的", "不想用衣柜里的", "不想用我的衣柜",
            "不用我有的", "不要把参考图当成我的衣物", "不要将参考图当成我的衣物",
            "参考图不是我的衣物", "参考图不算我的衣物", "不要把参考款当成我的衣物"
    );
    private static final List<String> EXTERNAL = List.of(
            "外部候选", "外部衣服", "外部", "外面的衣服", "外面找", "外面", "外面的", "网上", "电商",
            "商品库", "公开候选", "公共候选", "网上的衣服", "平台"
    );
    private static final List<String> EXTERNAL_NEGATION = List.of(
            "不要外部", "不用外部", "不找外部", "不要使用外部", "不用外部候选",
            "不要外面的", "不用外面的", "不要网上", "不用网上", "不要商品", "不用商品",
            "不是外部"
    );

    private FashionSourceBoundary() { }

    public static FashionSearchScope explicitScope(String request) {
        boolean personal = hasPersonalSignal(request);
        boolean external = hasExternalSignal(request);
        boolean publicReference = hasPublicReferenceSignal(request);
        int matches = (personal ? 1 : 0) + (external ? 1 : 0) + (publicReference ? 1 : 0);
        if (matches != 1) return FashionSearchScope.AMBIGUOUS;
        if (personal) return FashionSearchScope.PERSONAL_WARDROBE;
        if (external) return FashionSearchScope.EXTERNAL_CANDIDATE;
        return FashionSearchScope.PUBLIC_REFERENCE;
    }

    public static boolean hasPersonalSignal(String request) {
        String value = normalized(request);
        String sourceText = removeNegatedWardrobeMentions(value);
        boolean ownsGarment = (sourceText.contains("我的") || sourceText.contains("我自己的"))
                && containsAny(sourceText, List.of("衣服", "衣物", "t恤", "t-shirt", "裤", "上衣", "下装",
                "外套", "裙", "鞋"));
        return (containsAny(sourceText, PERSONAL) || ownsGarment)
                && !containsAny(value, PERSONAL_NEGATION);
    }

    public static boolean hasExternalSignal(String request) {
        String value = normalized(request);
        return containsAny(value, EXTERNAL) && !containsAny(value, EXTERNAL_NEGATION);
    }

    /**
     * Public material/reference requests are a distinct source from both the
     * user's wardrobe and external shopping candidates.  Users commonly call
     * this source “公共服装库” or “公共素材库”, so keep those phrases in the
     * same boundary contract as “公共穿搭/参考款”.
     */
    public static boolean hasPublicReferenceSignal(String request) {
        String value = normalized(request);
        if (containsAny(value, List.of("不要公共", "不用公共", "不看公共", "不使用公共",
                "不要把公共参考", "不要将公共参考", "公共参考不算", "不算公共参考",
                "不要把参考图", "不要将参考图", "参考图不算", "参考图不计入"))) {
            return false;
        }
        return containsAny(value, List.of(
                "公共服装库", "公共服装素材库", "公共素材库", "公共衣服库", "公共衣橱",
                "公共搭配", "公共穿搭", "公共参考", "公共参考库", "参考穿搭", "参考款",
                "参考图", "搭配案例", "灵感"
        ));
    }

    private static boolean containsAny(String value, List<String> tokens) {
        return tokens.stream().anyMatch(value::contains);
    }

    private static String normalized(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').toLowerCase(Locale.ROOT);
    }

    private static String removeNegatedWardrobeMentions(String value) {
        return value.replace("不要修改衣橱", "")
                .replace("不用修改衣橱", "")
                .replace("不修改衣橱", "")
                .replace("不要修改衣柜", "")
                .replace("不用修改衣柜", "")
                .replace("不修改衣柜", "")
                .replace("不要添加衣橱", "")
                .replace("不添加衣橱", "")
                .replace("不要添加衣柜", "")
                .replace("不添加衣柜", "")
                .replace("不删除衣橱", "")
                .replace("不删除衣柜", "");
    }
}
