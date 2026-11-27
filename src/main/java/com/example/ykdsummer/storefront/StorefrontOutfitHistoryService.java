package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.localchat.LocalChatController;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Immutable, journey-owned outfit versions. Restore reads exact images, without searching or generating. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontOutfitHistoryService {
    private FashionExternalSelectionStore external;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setExternalSelections(FashionExternalSelectionStore value){external=value;}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final FashionSelectedOutfitStore selections;
    private final TemporaryGarmentReferenceStore temporary;
    private final LocalImageAssetStore images;
    private final TemporaryGarmentSelectedOutfitCoordinator coordinator;
    public StorefrontOutfitHistoryService(JdbcTemplate jdbc,ObjectMapper json,FashionSelectedOutfitStore selections,
            TemporaryGarmentReferenceStore temporary,LocalImageAssetStore images,TemporaryGarmentSelectedOutfitCoordinator coordinator){
        this.jdbc=jdbc;this.json=json;this.selections=selections;this.temporary=temporary;this.images=images;this.coordinator=coordinator;
    }
    public void capture(StorefrontTurnStore.Operation operation,String timelineJson){
        try {
            if("WORKFLOW".equals(operation.kind())&&json.readTree(operation.payloadJson()).path("actionId").asText().startsWith("RESTORE_OUTFIT|"))return;
            var node=json.readTree(timelineJson);
            if(!node.path("attachments").isArray()||node.path("attachments").isEmpty())return;
            var board=node.path("attachments").get(0);
            if(board.path("selectionRank").asInt()>0||node.path("attachments").size()!=1)return;
            boolean own=temporary.boardReadyForCurrentSelection(operation.scopedUserId(),images);
            if(own) {
                coordinator.prepare(operation.scopedUserId());
                selections.selected(operation.scopedUserId()).ifPresent(option->selections.markBoardsComposed(operation.scopedUserId(),List.of(option)));
            }
            if(!selections.boardReadyForCurrentSelection(operation.scopedUserId()))return;
            var option=selections.selected(operation.scopedUserId()).orElseThrow();
            jdbc.update("""
                INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json)
                VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE source_request_id=source_request_id
                """,operation.journeyId(),operation.requestId(),operation.scopedUserId(),json.writeValueAsString(option),board.toString());
        }catch(java.io.IOException invalid){throw new IllegalStateException("Outfit history encoding failed",invalid);}
    }
    public List<Version> list(String journey,String user){
        return jdbc.query("SELECT source_request_id,option_json,board_json FROM storefront_outfit_versions WHERE journey_id=? AND scoped_user_id=? ORDER BY created_at DESC LIMIT 20",
            (rs,n)->{
                try {
                    var option=json.readValue(rs.getString(2),FashionSelectedOutfitStore.Option.class);
                    var board=json.readValue(rs.getString(3),LocalChatController.AttachmentView.class);
                    return new Version(rs.getString(1),option.summary(),board.dataUrl());
                }catch(Exception e){throw new IllegalStateException("Stored outfit invalid",e);}
            },journey,user);
    }
    public LocalChatController.MessageView restore(String journey,String user,String source){
        var rows=jdbc.query("SELECT option_json,board_json FROM storefront_outfit_versions WHERE journey_id=? AND scoped_user_id=? AND source_request_id=?",
            (rs,n)->List.of(rs.getString(1),rs.getString(2)),journey,user,source);
        if(rows.isEmpty())throw new IllegalArgumentException("这套搭配不属于当前体验");
        try {
            var option=json.readValue(rows.getFirst().get(0),FashionSelectedOutfitStore.Option.class);
            var board=json.readValue(rows.getFirst().get(1),LocalChatController.AttachmentView.class);
            for(var garment:option.garments())if(images.find(garment.assetOwner(),garment.assetId(),garment.assetVersion()).isEmpty())
                throw new IllegalArgumentException("这套搭配的原图已过期，请重新选款");
            String[] parts=board.dataUrl().split("/");
            var asset=images.find("storefront-timeline:"+journey,parts[parts.length-2],Integer.parseInt(parts[parts.length-1])).orElseThrow(()->new IllegalArgumentException("历史搭配图已失效"));
            byte[] bytes=images.readBytes(asset);if(bytes==null||bytes.length==0)throw new IllegalArgumentException("历史搭配图暂时不可用");
            temporary.clearUser(user);
            // An immutable board restore cannot retain an unrelated newer catalog feedback target.
            if(external!=null)external.clear(user);
            selections.open(user,UUID.randomUUID().toString(),"RESTORED_OUTFIT",List.of(option));
            selections.select(user,option.rank());selections.markBoardsComposed(user,List.of(option));
            var restored=new LocalChatController.AttachmentView(board.name(),board.mediaType(),"data:"+board.mediaType()+";base64,"+Base64.getEncoder().encodeToString(bytes),0,null);
            return new LocalChatController.MessageView("MIXED","已恢复这套搭配，衣服与原来的图片保持一致。你可以继续试穿或重新选款。",List.of(restored));
        }catch(java.io.IOException malformed){throw new IllegalStateException("Stored outfit invalid",malformed);}
    }
    public record Version(String sourceRequestId,String summary,String imageUrl) { }
}
