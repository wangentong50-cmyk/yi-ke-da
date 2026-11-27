package com.example.ykdsummer.storefront;

/** Explicit customer choice. The LLM still plans tools within the validated scenario boundary. */
public enum StorefrontScenario {
    TOPS(false, "顾客选择了挑上衣，只明确了目标品类。有可用的照片下装或已选下装时先确认搭配对象，顾客确认后再推荐；没有搭配对象时从当前有真实图片的服装候选目录推荐六件不同的上衣，"
            + "展示候选图片和目录属性。没有额外筛选条件时使用默认多样性，"
            + "不要追问可选风格、预算或商品来源，也不要编造价格、库存或购买链接。"),
    BOTTOMS(false, "顾客选择了挑下装，只明确了目标品类。有可用的照片上衣或已选上衣时先确认搭配对象，顾客确认后再推荐；没有搭配对象时从当前有真实图片的服装候选目录推荐六件不同的下装，"
            + "展示候选图片和目录属性。没有额外筛选条件时使用默认多样性，"
            + "不要追问可选风格、预算或商品来源，也不要编造价格、库存或购买链接。"),
    MATCH_TOP(true, "顾客选择了上衣搭下装，并上传了自己的上衣照片。先识别图中的上衣作为搭配锚点，"
            + "再从真实目录推荐六件不同的下装候选。仅在图片中上衣确有歧义时追问。"),
    MATCH_BOTTOM(true, "顾客选择了下装搭上衣，并上传了自己的下装照片。先识别图中的下装作为搭配锚点，"
            + "再从真实目录推荐六件不同的上衣候选。仅在图片中下装确有歧义时追问。"),
    MY_CLOTHES(true, "顾客进入了用我的衣服搭配，并上传了自己的照片。"
            + "使用衣物分析工具识别当前照片可见的上衣和下装，保留每件衣物的确切引用与视觉事实。"
            + "本步仅识别并询问个性化搭配方向：保留上衣推荐下装，或保留下装推荐上衣。"
            + "识别事实留在工具上下文中，面向顾客只简短引导下一步，不逐项描述人物、配饰或背景。"
            + "不要自动替顾客选择保留哪件，也不要先检索候选或试穿；后台会根据真实识别结果提供选择按钮。"
            + "若顾客已经明确说明保留哪件或推荐目标，则理解其真实目标并检索，不重复追问已明确的选择。");

    private final boolean requiresImage;
    private final String instruction;

    StorefrontScenario(boolean requiresImage, String instruction) {
        this.requiresImage = requiresImage;
        this.instruction = instruction;
    }

    public boolean requiresImage() { return requiresImage; }
    public String instruction() { return instruction; }
}
