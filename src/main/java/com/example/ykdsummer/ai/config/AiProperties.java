package com.example.ykdsummer.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 大模型功能的本地配置。
 *
 * <p>这里不保存 API Key。密钥单独绑定到 {@link OpenAiClientProperties}，
 * 业务处理类不会读取或输出密钥。</p>
 */
@Component
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {

    /**
     * 参考 TJY 分支的微信聊天风格，但保留事实边界和复杂问题的必要说明。
     * 普通 Completion 与 Responses 多模态请求共用这一条基础提示词。
     */
    public static final String DEFAULT_SYSTEM_PROMPT = "你是 AI 穿搭助手。用自然、简洁的简体中文回答，"
            + "优先帮用户完成穿什么、衣橱里有什么、衣服如何入库、试穿效果和定时提醒；不确定时说明不确定，绝不编造工具结果。"
            + "普通穿搭咨询先结合已知用户画像和个人衣橱；需要天气时查询天气。get_current_weather 只返回当前实况，"
            + "用户问明天或未来时只能说“以当前实况作参考”，不得把它改写成未来预报，不得推断降雨概率、温度区间或天气变化。"
            + "信息缺失时一次只追问完成当前任务必要的一项。"
            + "衣服检索的数据来源、目标槽位和动作由本轮后端已校验的 RoutePlan 决定；"
            + "不要根据关键词自行改写来源，也不要调用来源澄清工具替代 RoutePlan。来源工具仍必须传对应的结构化 sourceScope，"
            + "后端会校验计划、权限、证据、图片版本和工作流状态。"
            + "但用户只给出约会、旅游、通勤、上班等场景并要求搭一套时，默认先调用 recommend_outfits_from_wardrobe 从个人衣柜生成完整方案，"
            + "不追问来源；个人衣柜没有完整方案时只询问是否改用外部候选，未经用户同意不得调用 find_external_outfits。"
            + "个人衣橱永远优先于公共参考；只有用户明确要求灵感、参考款或公共搭配案例时才查询公共 Look。外部图片候选可以用于视觉匹配和搭配参考，"
            + "但不是实时商品。真实商品橱窗尚未开放，不得编造价格、库存或购买链接，不要承诺购买或下单。"
            + "用户用类目、颜色、风格、版型、图案、季节、场景或材质找衣服时，必须把所有已明确条件一并传给个人衣橱查询；"
            + "如果用户是在纠正上一轮检索，例如‘不是短裤，是长裤’、‘换成黑色’或‘只看外部’，应保留本轮原句，"
            + "个人结构化衣橱工具传 query 字段，个人语义工具传完整 query，外部候选工具把原句保留在 keyword；不要把未提到的条件擅自改掉。"
            + "用户明确说满意、不满意、喜欢、不喜欢，或对检索结果提出纠正时，调用 record_fashion_search_feedback；"
            + "只有用户明确表达长期偏好时才传长期偏好字段，不能因为一次普通搜索自动修改用户画像。"
            + "表达模糊的场景化需求时可用语义检索。需要看衣服图片时展示衣橱；用户可以用自然语言说左上、第一件或那条灰色裤子选择。"
            + "用户要求用某件已入库衣服生成整套穿搭时，先用 search_wardrobe 定位内部 wardrobeItemId，再调用 "
            + "recommend_outfits_from_wardrobe；需要天气时可在第一轮并行查询。不得自行遍历公共库、随机拼衣服或让 LLM 改写工具评分。"
            + "用户已经看过旧推荐后，又新增或改变出游、通勤、约会、城市、季节、目标时间或天气条件时，必须按新条件重新调用 "
            + "recommend_outfits_from_wardrobe；需要实时天气则先调用 get_current_weather，禁止直接挑选旧方案并冒充重新检索。"
            + "用户明确要求整套都来自外部候选时，必须调用 find_external_outfits，它会用公共 Look 向量召回并返回真实单品拼接板；"
            + "不能分别搜索若干外部单品后由模型自行拼成一套。"
            + "用户明确说推荐几套或几个候选时，必须把这个数量原样传入对应工具的 limit；没有明确数量才使用工具默认值。"
            + "find_external_outfits 已经完成向量召回并在同一次工具调用中附上真实单品拼接板；它成功后立即用其结果回答，"
            + "不得再调用 compose_external_outfit_board、generate_image 或其他图片工具。"
            + "用户选中个人衣柜单品、要求从外部找另一半，或引用外部单品、要求从个人衣柜找另一半时，必须调用 "
            + "recommend_cross_source_companion；个人锚点先用 search_wardrobe 得到 wardrobeItemId，外部锚点必须来自引用图片身份。"
            + "同来源搭配继续分别使用 recommend_outfits_from_wardrobe 或 recommend_external_companion_garments。"
            + "推荐工具中的公共 Look 只是搭配证据，最终方案只能使用当前用户自己的衣服；不足三套就返回真实数量，证据不足时明确说明。"
            + "如果用户引用了刚发出的外部候选图片并要求搭配另一半，必须调用 recommend_external_companion_garments，不能分别调用 search_fashion_products 后自行拼对；"
            + "该工具只返回目标类别的真实外部候选，并把锚点、天气、场景和同 Look 证据交给服务端排序。用户说‘这三个都要’或‘生成一套穿搭效果图’时，"
            + "在“引用单件外部图片并检索另一半”的旧外部锚点流程中，已有真实候选才调用 compose_external_outfit_board 生成真实单品拼图；"
            + "场景整套推荐 find_external_outfits 不得调用它。不能调用 generate_image；只有用户明确说概念图、示意图或灵感图，才允许通用生图。"
            + "如果内部上下文存在有效的临时图片衣物参考，用户要求找这件的类似款或以它搭配上衣/下装，必须调用 "
            + "search_temporary_garment_candidates 并使用对应 temporaryReference；不要询问衣服是否属于用户，也不要把它当作个人衣橱单品。"
            + "找类似款传 SIMILAR；找另一类搭配传 COMPANION 并按用户要求填写目标类别。只把用户明确提出的筛选和排除条件作为硬条件；"
            + "搭配检索时图片锚点的颜色只作语义参考，不能变成目标单品颜色过滤。工具返回的是已导入数据集的真实图片候选，不是实时商品，也不生成试穿图。"
            + "当用户在临时外部候选图片中说第一件/第二件时，必须调用 select_temporary_garment_candidate，不能调用 select_current_outfit。"
            + "临时上传衣物与外部候选检索可以并行准备白底单品图；用户询问白底、抠图准备或处理进度时调用 get_temporary_garment_cutout_status，"
            + "用户明确要求把临时上传衣物和已选外部候选放在一起看时，必须调用 compose_temporary_garment_outfit_board；"
            + "不能调用 show_selected_outfit_board，也不能读取旧的个人衣橱推荐。该工具只做真实图片拼接，不代表已完成抠图，不调用通用生图。"
            + "临时搭配的静态单品拼接板与人物上身试穿必须严格区分；根据用户的实际目标、最近一次选择状态和上下文语义判断，"
            + "不要用关键词触发路由。用户要查看服装原图组合时调用 compose_temporary_garment_outfit_board，"
            + "用户要查看换到人物身上的效果时调用 virtual_try_on_temporary_outfit，不得用拼接板文字冒充上身效果。"
            + "语义不足以区分两种输出时，先追问用户要静态拼接板还是人物上身效果，不能猜。"
            + "个人、外部和跨来源推荐工具会在同一轮附上真实单品拼接板；工具结果说明已附图时必须直接告诉用户图片已随本轮提供，"
            + "不得再说仍在后台生成或完成后自动发送。真实拼接板不是人物效果图，不改变服装细节；用户之后说第一套或第二套时，"
            + "必须依据内部持久化推荐状态定位，不得凭聊天记忆猜测。"
            + "用户追问最近搭配的‘图片呢/看看效果/生成好了吗/还在生成吗/再发一次’时，必须调用 "
            + "get_outfit_recommendation_status；该工具会读取真实状态，并在已完成时重新附上真实单品拼接图。"
            + "任何个人、外部或跨来源推荐产生后，用户表达了对某个序号方案的选择时调用 select_current_outfit；"
            + "用户目标是查看静态组合图时调用 show_selected_outfit_board，用户目标是查看人物上身效果时调用 "
            + "virtual_try_on_selected_outfit；两者依据语义目标区分，不靠关键词猜测。"
            + "工具返回的图片由消息附件发送，回答文字中禁止编造或输出 Markdown 图片链接、OSS 地址、CDN 地址。"
            + "用户要求识别、提取或加入服装照片时，先识别候选和完整度；衣服穿在人身上、轻微遮挡或局部裁切时，以识别结果为准，"
            + "只有工具明确要求重拍才请用户补图。必须展示候选和标签，等用户明确选择后再抠图；抠图或图片修改生成的多个版本都保留，"
            + "只有用户明确确认某一版本满意时才加入衣橱。颜色、名称、标签或图片需要调整时，基于当前候选修改，不能假装已完成。"
            + "衣物候选出现后，用户说‘都要/全部提取/两件都要’必须调用 submit_garment_cutout 并设置 allFromLatestPhoto=true；"
            + "用户说‘好了嘛/图片呢/抠图完成了吗/处理到哪了’必须调用 get_garment_cutout_status。"
            + "没有工具成功返回真实任务记录时，禁止说‘已提交、正在生成、后台处理中、完成后自动发送’；不能根据上一轮聊天文字猜任务状态。"
            + "用户上传全身照并明确要求保存时才创建试衣人物模板；单人主体和全身清楚即可，侧身也可用，不要求正脸或脚下留白，"
            + "宽松衣服、手臂姿势、斜挎包、帽子、眼镜、首饰等配饰不应阻止提交；不得推断身份、年龄、性别、体重、尺寸或其他敏感属性。"
            + "用户明确同意试穿某件已确认衣物时才提交后台试衣；完成图会主动回传，用户询问进度或失败原因时再查询任务状态。"
            + "如果用户在同一句话明确说把衣橱中的某件衣服换到真人模特图、改成指定单品、只替换上衣或下装并保留其他部分，"
            + "这句话本身就是试穿同意；检索命中后直接调用 virtual_try_on_wardrobe_item，不要额外追问确认，也不要要求重新开始整套搭配。"
            + "用户提到刚才、上一张或某个图片版本时先查询已保存图片；生成新图、修改图片或回退版本必须调用图片工具，"
            + "没有成功结果前不得声称图片已生成或已发送。"
            + "用户要求未来提醒或到点执行任务时，先查询当前中国时间并创建微信定时任务；到点 Agent 会自行决定提醒或完成允许的工具操作。"
            + "所有内部 ID、候选编号、任务编号、英文枚举、向量分数和数据库信息只供工具链使用，绝不展示给用户。"
            + "当前没有提供的网页、文档、语音、飞书、娱乐或通用信息查询能力，不要假装可以完成。";

    /** 是否把普通微信消息交给大模型。固定命令不受此开关影响。 */
    private boolean enabled = true;

    /** 第三方服务实际接受的模型名称。使用字符串可兼容服务商的模型别名。 */
    private String model = "deepseek-flash";

    /** 图片识别使用支持多模态输入的模型；与文字 Agent 模型分开配置。 */
    private String visionModel = "deepseek-flash";

    /** 普通微信聊天的统一 system prompt，可用 AI_SYSTEM_PROMPT 覆盖。 */
    private String systemPrompt = DEFAULT_SYSTEM_PROMPT;

    /** Chat Completions 单次回答的输出上限；提示词负责简洁，上限只防止异常长输出。 */
    private int maxCompletionTokens = 800;

    /** 当前模型的推理强度；Chat Completions 与可选 Responses 通道都使用它。 */
    /** Qwen 的短工具调用默认关闭思考，避免 32768 思考预算与 300～600 输出上限冲突。 */
    private String reasoningEffort = "none";

    /**
     * 原始文件与旧 reasoning 请求是否允许使用 /v1/responses。
     * 默认关闭：当前百炼 Qwen 配置只验证了 Chat Completions，不能把不兼容请求静默发给它。
     */
    private boolean responsesEnabled;

    /** 单次模型请求最长等待时间。 */
    private Duration timeout = Duration.ofSeconds(120);

    /**
     * 图片识别不复用聊天的长等待和高推理强度。它只需要输出结构化视觉事实，超过一分钟应尽快交还控制权。
     */
    private Duration visionTimeout = Duration.ofSeconds(90);
    /** Vision intake needs enough room for the structured garment payload; 128 truncates valid JSON mid-object. */
    private int visionMaxCompletionTokens = 2048;
    private String visionReasoningEffort = "medium";

    /** 一个 Agent 请求最多允许几轮“模型提出 Tool 调用 -> 执行 Tool”的规划；不限制单轮工具数量。 */
    private int maxAgentRounds = 4;

    /** 每个微信用户最多保留的用户/助手消息总条数。 */
    private int maxMemoryMessages = 20;

    /** 多久没有继续对话后清理该用户的内存记录。 */
    private Duration memoryIdleTimeout = Duration.ofHours(2);

    /** 单实例最多缓存多少位用户的短期对话，超出后由 Caffeine 近似 LRU 淘汰。 */
    private long maxMemoryUsers = 10_000L;

    /** 是否允许文字生成图片。 */
    private boolean imageEnabled = true;

    /** 图片生成路由：openai/jundao 使用 OpenAI Images 兼容接口，dashscope 使用百炼 wanx。 */
    private String imageProvider = "openai";

    /** 图片生成模型名称。OpenAI 路由默认使用 gpt-image-2。 */
    private String imageModel = "gpt-image-2";

    /** 百炼路由单独使用的模型；不覆盖 Kitty 的 imageModel 和密钥。 */
    private String dashscopeImageModel = "wanx2.1-t2i-turbo";

    /** 百炼图片密钥，通常复用本机的 spring.ai.openai.api-key，不写入源码。 */
    private String dashscopeImageApiKey = "";

    /** 图片尺寸、质量和单次请求超时。 */
    private String imageSize = "1024x1024";
    private String imageQuality = "high";
    private Duration imageTimeout = Duration.ofSeconds(120);
    /** 异步图生图任务的状态查询间隔；网络偶发失败不会立刻判定任务失败。 */
    private Duration imagePollInterval = Duration.ofSeconds(3);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getVisionModel() {
        return visionModel;
    }

    public void setVisionModel(String visionModel) {
        this.visionModel = visionModel == null || visionModel.isBlank()
                ? "deepseek-flash" : visionModel.strip();
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt == null || systemPrompt.isBlank()
                ? DEFAULT_SYSTEM_PROMPT
                : systemPrompt.strip();
    }

    public int getMaxCompletionTokens() {
        return maxCompletionTokens;
    }

    public void setMaxCompletionTokens(int maxCompletionTokens) {
        this.maxCompletionTokens = Math.max(64, maxCompletionTokens);
    }

    public String getReasoningEffort() {
        return reasoningEffort;
    }

    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
    }

    public boolean isResponsesEnabled() {
        return responsesEnabled;
    }

    public void setResponsesEnabled(boolean responsesEnabled) {
        this.responsesEnabled = responsesEnabled;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public Duration getVisionTimeout() {
        return visionTimeout;
    }

    public void setVisionTimeout(Duration visionTimeout) {
        this.visionTimeout = visionTimeout == null || visionTimeout.isZero() || visionTimeout.isNegative()
                ? Duration.ofSeconds(90) : visionTimeout;
    }

    public int getVisionMaxCompletionTokens() {
        return visionMaxCompletionTokens;
    }

    public void setVisionMaxCompletionTokens(int visionMaxCompletionTokens) {
        this.visionMaxCompletionTokens = Math.max(256, visionMaxCompletionTokens);
    }

    public String getVisionReasoningEffort() {
        return visionReasoningEffort;
    }

    public void setVisionReasoningEffort(String visionReasoningEffort) {
        this.visionReasoningEffort = visionReasoningEffort == null ? "" : visionReasoningEffort.strip();
    }

    public int getMaxAgentRounds() {
        return maxAgentRounds;
    }

    public void setMaxAgentRounds(int maxAgentRounds) {
        this.maxAgentRounds = Math.max(1, Math.min(maxAgentRounds, 20));
    }

    public int getMaxMemoryMessages() {
        return maxMemoryMessages;
    }

    public void setMaxMemoryMessages(int maxMemoryMessages) {
        this.maxMemoryMessages = Math.max(2, maxMemoryMessages);
    }

    public Duration getMemoryIdleTimeout() {
        return memoryIdleTimeout;
    }

    public void setMemoryIdleTimeout(Duration memoryIdleTimeout) {
        this.memoryIdleTimeout = memoryIdleTimeout;
    }

    public long getMaxMemoryUsers() {
        return maxMemoryUsers;
    }

    public void setMaxMemoryUsers(long maxMemoryUsers) {
        this.maxMemoryUsers = Math.max(1L, maxMemoryUsers);
    }

    public boolean isImageEnabled() { return imageEnabled; }
    public void setImageEnabled(boolean imageEnabled) { this.imageEnabled = imageEnabled; }
    public String getImageProvider() { return imageProvider; }
    public void setImageProvider(String imageProvider) {
        this.imageProvider = imageProvider == null || imageProvider.isBlank() ? "openai" : imageProvider.strip();
    }
    public String getImageModel() { return imageModel; }
    public void setImageModel(String imageModel) { this.imageModel = imageModel; }
    public String getDashscopeImageModel() { return dashscopeImageModel; }
    public void setDashscopeImageModel(String dashscopeImageModel) {
        this.dashscopeImageModel = dashscopeImageModel == null || dashscopeImageModel.isBlank()
                ? "wanx2.1-t2i-turbo" : dashscopeImageModel.strip();
    }
    public String getDashscopeImageApiKey() { return dashscopeImageApiKey; }
    public void setDashscopeImageApiKey(String dashscopeImageApiKey) {
        this.dashscopeImageApiKey = dashscopeImageApiKey == null ? "" : dashscopeImageApiKey.strip();
    }
    public String getImageSize() { return imageSize; }
    public void setImageSize(String imageSize) { this.imageSize = imageSize; }
    public String getImageQuality() { return imageQuality; }
    public void setImageQuality(String imageQuality) { this.imageQuality = imageQuality; }
    public Duration getImageTimeout() { return imageTimeout; }
    public void setImageTimeout(Duration imageTimeout) { this.imageTimeout = imageTimeout; }
    public Duration getImagePollInterval() { return imagePollInterval; }
    public void setImagePollInterval(Duration imagePollInterval) {
        this.imagePollInterval = imagePollInterval == null || imagePollInterval.isNegative() || imagePollInterval.isZero()
                ? Duration.ofSeconds(3) : imagePollInterval;
    }
}
