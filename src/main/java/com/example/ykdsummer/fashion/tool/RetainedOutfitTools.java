package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.orchestration.AgentRecovery;
import com.example.ykdsummer.storefront.StorefrontRetainedOutfitService;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class RetainedOutfitTools implements AiTool {
    private final StorefrontRetainedOutfitService service;
    public RetainedOutfitTools(StorefrontRetainedOutfitService service){this.service=service;}
    @Tool(name="list_retained_garments",description="读取同一账号本次体验已选择的具体目录衣物，返回每件candidateId、imageAssetId和imageAssetVersion；保留更早上衣和新选裤子，不受当前候选页序号影响。只读，不检索新衣服、不试穿。")
    public String list(){return guard(service::describe);}
    @Tool(name="compose_retained_outfit",description="用户已明确要求把本次体验选过的上衣和裤子组合时，按两件确切商品ID和图片版本生成本地真实单品拼图；可以使用更早的上衣和后来新选的裤子。不重新检索，不使用第N套，不调用付费生图或试穿。2到3件、每个部位最多一件，必须有上衣或外套及下装。先从已选衣物上下文或list_retained_garments读取确切字段；仅被展示但尚未选过的衣物不能使用。引用图片改搭配使用compose_quoted_outfit。")
    public String compose(@ToolParam(description="2到3件已选单品，每项必须复制candidateId、imageAssetId和imageAssetVersion，不能填写候选序号") List<StorefrontRetainedOutfitService.Item> items){return guard(()->service.compose(items));}
    private static String guard(Supplier<String> call){try{return call.get();}catch(IllegalArgumentException|IllegalStateException invalid){return AgentRecovery.error("RETAINED_OUTFIT_INVALID","items",invalid.getMessage(),"调用list_retained_garments核对原两件的确切ID和版本；不要换衣物、放宽条件或重新搜索");}}
}
