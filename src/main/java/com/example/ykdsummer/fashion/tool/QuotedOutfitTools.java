package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.orchestration.AgentRecovery;
import com.example.ykdsummer.storefront.StorefrontQuotedOutfitService;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class QuotedOutfitTools implements AiTool {
    private final StorefrontQuotedOutfitService service;
    public QuotedOutfitTools(StorefrontQuotedOutfitService service){this.service=service;}
    @Tool(name="resolve_quoted_garments",description="读取本轮明确引用图片的原搭配衣物和可用本人衣物，返回确切来源及ID；不选款、不生图、不试穿。结果图只读取原任务快照，不重新当本人照片识别。")
    public String resolve(){return guarded(service::describe);}
    @Tool(name="search_quoted_companions",description="保留constraints.preserved中引用的准确衣物，仅按constraints.garments的一项目标查找另一部位并展示可选择的真实搭配。原件不重选、不改色，不依赖当前其他选款。无需重新描述衣物或生成效果图。")
    public String search(@ToolParam(required=false,description="展示数量，1至6，默认3") Integer limit,
            @ToolParam(required=false,description="仅用户明确同意包含之前看过的候选时为true，否则false") Boolean includeSeen){return guarded(()->service.searchCompanions(limit==null?3:limit,Boolean.TRUE.equals(includeSeen)));}
    @Tool(name="compose_quoted_outfit",description="用户明确引用图片并要求搭配、保留某件或换一件时，使用该图的原衣物加上本人衣物/已展示商品/个人衣橱建立新组合并展示真实单品拼图。QUOTED的id为resolve_quoted_garments返回的quoted:0等；OWN_PHOTO的id为精确tg_引用；CATALOG的id为已展示真实商品ID；WARDROBE的id为当前用户个人衣物数字ID。必须2到3件、部位不重复、包含上衣和下装且保留引用来源衣物。不会试穿或生成穿着效果。")
    public String compose(@ToolParam(description="确切衣物列表，每项origin=QUOTED/OWN_PHOTO/CATALOG/WARDROBE及其id，不能填当前候选序号或编造ID") List<StorefrontQuotedOutfitService.Item> items){return guarded(()->service.compose(items));}
    @Tool(name="try_on_quoted_outfit",description="仅用户本轮明确要求把引用搭配试穿到本人身上时使用，后台另核验原话授权，再固定衣物并提交整套试穿。普通搭配或询问能否做到不能触发。items为空时只复用本轮compose_quoted_outfit的确切组合，若尚未组合则保留引用原套装；不使用另一个当前选款。")
    public String tryOn(@ToolParam(required=false,description="需明确换件时传确切衣物来源列表；省略则使用本轮已组合的引用搭配或引用原套装") List<StorefrontQuotedOutfitService.Item> items){return guarded(()->service.tryOn(items));}
    private static String guarded(Supplier<String> operation){try{return operation.get();}
    catch(StorefrontQuotedOutfitService.OriginalGarmentPreparationUnavailable unavailable){return AgentRecovery.error("ORIGINAL_GARMENT_PREPARATION_UNAVAILABLE","originalGarment",unavailable.getMessage(),"STOP");}
    catch(IllegalArgumentException|IllegalStateException invalid){
        String message=java.util.Objects.toString(invalid.getMessage(),"引用衣物暂不可用");
        if(message.startsWith("PRESERVED_GARMENT_CHANGED")||message.startsWith("TARGET_GARMENT_MISMATCH"))return AgentRecovery.error(message.split(":",2)[0],"garmentTask",message,"REQUEST_REPLAN");
        return AgentRecovery.error("QUOTED_OUTFIT_INVALID","quotedOutfit",message,"读取resolve_quoted_garments后使用确切衣物ID；不要改用另一套当前选款，来源失效时提示重新选择");
    }catch(org.springframework.dao.DataAccessException unavailable){return AgentRecovery.error("TASK_STORAGE_UNAVAILABLE","garmentTask","候选暂未能保存，原衣物和上次结果已保留，请按原条件重试。","STOP");}}
}
