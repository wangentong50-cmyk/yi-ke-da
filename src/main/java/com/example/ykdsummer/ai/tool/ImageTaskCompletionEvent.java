package com.example.ykdsummer.ai.tool;

/** 后台图片任务结束后触发的事件，供消息渠道推送最终图片或失败说明。 */
public record ImageTaskCompletionEvent(
        String userId,
        String taskId,
        byte[] imageBytes,
        String assetId,
        int assetVersion,
        String failureSummary,
        boolean pending
) {
    public ImageTaskCompletionEvent(String userId,String taskId,byte[] bytes,String asset,int version,String failure){this(userId,taskId,bytes,asset,version,failure,false);}
    public ImageTaskCompletionEvent(String userId, String taskId, byte[] imageBytes,
                                    String assetId, int assetVersion) {
        this(userId, taskId, imageBytes, assetId, assetVersion, "");
    }

    public ImageTaskCompletionEvent {
        userId = safe(userId);
        taskId = safe(taskId);
        imageBytes = imageBytes == null ? new byte[0] : imageBytes.clone();
        assetId = safe(assetId);
        assetVersion = Math.max(0, assetVersion);
        failureSummary = limit(failureSummary);
    }

    @Override
    public byte[] imageBytes() {
        return imageBytes.clone();
    }

    public boolean failed() {
        return !pending && imageBytes.length == 0 && !failureSummary.isBlank();
    }
    public static ImageTaskCompletionEvent pending(String user,String task,String message){return new ImageTaskCompletionEvent(user,task,new byte[0],"",0,message,true);}

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static String limit(String value) {
        String safe = safe(value).replace('\n', ' ');
        return safe.length() <= 240 ? safe : safe.substring(0, 240);
    }
}
