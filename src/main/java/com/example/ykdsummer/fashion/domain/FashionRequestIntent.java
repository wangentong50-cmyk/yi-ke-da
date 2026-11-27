package com.example.ykdsummer.fashion.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/** Structured action/entity signals shared by routing and deterministic wardrobe commands. */
public record FashionRequestIntent(Action action, Entity entity) {
    private static final Pattern EXTRACT = Pattern.compile(
            "(?is).*(提取|抠出|抠掉|抠图|分离|裁出|弄出来|取出来).*"
    );
    private static final Pattern SAVE = Pattern.compile(
            "(?is).*(保存|加入|添加|存到|存入|放进|放入).*(衣柜|衣橱|橱窗).*"
    );
    private static final Pattern PAIR = Pattern.compile(
            "(?is).*(搭配|穿搭|配一|配条|配件|配个|另一半|给.{0,6}配|搭一).*"
    );
    private static final Pattern VISUAL = Pattern.compile(
            "(?is).*(描述|识别|看看|分析|判断).{0,8}(图片|照片|图里|图中|画面|这张图).*"
                    + "|.*(图片|照片|图里|图中|画面|这张图).{0,8}(什么|描述|识别|看看|分析|判断).*"
                    + "|.*(描述|识别|看看|分析|判断).{0,8}(这件|这个|衣服|衣物|上衣|下装|裤子|裙子|外套|鞋子).*"
    );

    public static FashionRequestIntent parse(String value) {
        String text = safe(value);
        Entity entity = entity(text);
        if (SAVE.matcher(text).matches()) return new FashionRequestIntent(Action.SAVE, entity);
        if (EXTRACT.matcher(text).matches() && (entity != Entity.UNKNOWN || containsAny(text, "这件", "这个"))) {
            return new FashionRequestIntent(Action.EXTRACT, entity);
        }
        if (PAIR.matcher(text).matches()) return new FashionRequestIntent(Action.PAIR, entity);
        if (VISUAL.matcher(text).matches()) return new FashionRequestIntent(Action.INSPECT, entity);
        return new FashionRequestIntent(Action.UNKNOWN, entity);
    }

    public boolean wardrobeIntake() {
        return action == Action.SAVE || action == Action.EXTRACT;
    }

    public boolean pairing() {
        return action == Action.PAIR;
    }

    public boolean matchesCandidate(ClothingCandidate candidate) {
        if (candidate == null || entity == Entity.UNKNOWN || entity == Entity.GARMENT) return true;
        String category = safe(candidate.categoryCode());
        String name = safe(candidate.displayName());
        return switch (entity) {
            case TOP -> containsAny(category, "top", "t_shirt", "shirt", "knitwear", "hoodie", "sweatshirt")
                    || containsAny(name, "上衣", "衬衫", "polo", "t恤", "卫衣", "针织");
            case BOTTOM -> containsAny(category, "bottom", "jeans", "pants", "shorts", "skirt")
                    || containsAny(name, "裤", "下装", "半身裙");
            case OUTERWEAR -> containsAny(category, "outerwear", "jacket", "coat")
                    || containsAny(name, "外套", "夹克", "大衣");
            case SHOES -> containsAny(category, "shoes", "sneakers", "loafers", "boots")
                    || containsAny(name, "鞋", "靴");
            case GARMENT, UNKNOWN -> true;
        };
    }

    public String entityLabel() {
        return switch (entity) {
            case TOP -> "上衣";
            case BOTTOM -> "下装或裤子";
            case OUTERWEAR -> "外套";
            case SHOES -> "鞋子";
            case GARMENT -> "衣物";
            case UNKNOWN -> "目标衣物";
        };
    }

    private static Entity entity(String text) {
        Entity replacementTarget = replacementTarget(text);
        if (replacementTarget != Entity.UNKNOWN) return replacementTarget;
        if (containsAny(text, "牛仔裤", "裤子", "长裤", "短裤", "下装", "半身裙", "长裙", "裙子", "裤")) {
            return Entity.BOTTOM;
        }
        if (containsAny(text, "外套", "夹克", "大衣", "风衣")) return Entity.OUTERWEAR;
        if (containsAny(text, "鞋子", "鞋", "球鞋", "帆布鞋", "靴子", "靴")) return Entity.SHOES;
        if (containsAny(text, "上衣", "衬衫", "polo", "t恤", "卫衣", "针织衫")) return Entity.TOP;
        if (containsAny(text, "衣服", "衣物", "这件", "这个")) return Entity.GARMENT;
        return Entity.UNKNOWN;
    }

    /**
     * In a partial replacement sentence the preserved garment is often named
     * before the garment being replaced, for example “保留裤子，只把上衣换成…”.
     * Prefer the explicit replacement slot over the first garment noun so the
     * wardrobe search receives the intended target entity.
     */
    private static Entity replacementTarget(String text) {
        boolean replacement = containsAny(text, "换成", "替换", "换掉", "改成", "改为", "只换", "只把");
        if (!replacement) return Entity.UNKNOWN;
        boolean top = containsAny(text, "只把上衣", "只换上衣", "只替换上衣", "替换上衣", "更换上衣",
                "上衣换成", "上衣改成", "上衣改为", "保留裤子", "保留我的裤子", "保留现在的裤子")
                || (containsAny(text, "只修改", "修改上衣", "修改第")
                && containsAny(text, "上衣", "衬衫", "polo", "t恤", "针织"));
        boolean bottom = containsAny(text, "只把裤子", "只把下装", "只换裤子", "只换下装", "只替换裤子",
                "只替换下装", "替换裤子", "替换下装", "更换裤子", "下装换成", "裤子换成",
                "保留上衣", "保留我的上衣", "保留现在的上衣")
                || (containsAny(text, "只修改", "修改下装", "修改裤子", "修改第")
                && containsAny(text, "下装", "裤子", "半身裙", "长裙", "短裤"));
        // The preserved slot may appear in the same sentence. The explicit
        // replacement slot must win, e.g. “只修改上衣，裤子保持不变”.
        if (top) return Entity.TOP;
        if (bottom) return Entity.BOTTOM;
        return Entity.UNKNOWN;
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toLowerCase(Locale.ROOT);
    }

    public enum Action { EXTRACT, SAVE, PAIR, INSPECT, UNKNOWN }
    public enum Entity { TOP, BOTTOM, OUTERWEAR, SHOES, GARMENT, UNKNOWN }
}
