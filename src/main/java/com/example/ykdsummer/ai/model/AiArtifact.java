package com.example.ykdsummer.ai.model;

/** Agent 工具在一轮请求中产出的非文字结果，例如可直接回传微信的图片。 */
public record AiArtifact(
        Type type, byte[] bytes, String fileName, String description, String assetId, int version,
        int selectionRank, SelectionAction selectionAction
) {
    /** Keeps existing artifact producers source-compatible; regular images are not selectable by default. */
    public AiArtifact(Type type, byte[] bytes, String fileName, String description, String assetId, int version) {
        this(type, bytes, fileName, description, assetId, version, 0, null);
    }

    public AiArtifact(Type type, byte[] bytes, String fileName, String description, String assetId, int version,
                      int selectionRank) {
        this(type, bytes, fileName, description, assetId, version, selectionRank, null);
    }

    public AiArtifact {
        bytes = bytes == null ? null : bytes.clone();
        selectionRank = type == Type.IMAGE ? Math.max(0, selectionRank) : 0;
        if (selectionRank == 0 || type != Type.IMAGE) selectionAction = null;
    }

    public static AiArtifact image(byte[] bytes, String description, String assetId, int version) {
        return new AiArtifact(Type.IMAGE, bytes, "image.png", description, assetId, version);
    }

    /** Marks a displayed image as a real, selectable option with its server-side rank. */
    public static AiArtifact selectableImage(
            byte[] bytes, String description, String assetId, int version, int selectionRank
    ) {
        return selectableImage(bytes, description, assetId, version, selectionRank, null);
    }

    /** Marks a displayed image as a selectable option with a server-verifiable action reference. */
    public static AiArtifact selectableImage(
            byte[] bytes, String description, String assetId, int version, int selectionRank,
            SelectionAction selectionAction
    ) {
        if (selectionRank < 1) throw new IllegalArgumentException("selectionRank must be positive");
        return new AiArtifact(Type.IMAGE, bytes, "image.png", description, assetId, version,
                selectionRank, selectionAction);
    }

    /** 图片已经生成，但资产仓库不可用时，仍允许本轮把原始字节发送给用户。 */
    public static AiArtifact transientImage(byte[] bytes, String description) {
        return image(bytes, description, null, 0);
    }

    public static AiArtifact audio(byte[] bytes, String fileName, String description) {
        return new AiArtifact(Type.AUDIO, bytes, fileName, description, null, 0);
    }

    public static AiArtifact document(byte[] bytes, String fileName, String description, String assetId, int version) {
        return new AiArtifact(Type.DOCUMENT, bytes, fileName, description, assetId, version);
    }

    @Override
    public byte[] bytes() {
        return bytes == null ? null : bytes.clone();
    }

    /** The current actionable recommendation page; recognition cards and ordinary media are separate. */
    public String recommendationPageKey() {
        if (type != Type.IMAGE || selectionRank < 1 || selectionAction == null) return "";
        String page = switch (selectionAction.type()) {
            case "TEMPORARY_EXTERNAL_CANDIDATE" -> selectionAction.selectionSessionId();
            case "CATALOG_CANDIDATE", "EXTERNAL_COMPANION", "PERSONAL_OUTFIT", "EXTERNAL_OUTFIT" -> selectionAction.recommendationId();
            default -> "";
        };
        return page.isBlank() ? "" : selectionAction.type() + ":" + page;
    }

    public enum Type { IMAGE, AUDIO, DOCUMENT }

    /** Public UI action descriptor. Every field is revalidated against user-scoped backend state. */
    public record SelectionAction(
            String type,
            String recommendationId,
            String optionId,
            String selectionSessionId,
            String candidateId,
            int ordinal
    ) {
        public SelectionAction {
            type = safe(type);
            recommendationId = safe(recommendationId);
            optionId = safe(optionId);
            selectionSessionId = safe(selectionSessionId);
            candidateId = safe(candidateId);
            ordinal = Math.max(0, ordinal);
        }

        public static SelectionAction personalOutfit(String recommendationId, String optionId) {
            return new SelectionAction("PERSONAL_OUTFIT", recommendationId, optionId, "", "", 0);
        }

        public static SelectionAction externalOutfit(String recommendationId, String optionId, int ordinal) {
            return new SelectionAction("EXTERNAL_OUTFIT", recommendationId, optionId, "", "", ordinal);
        }

        public static SelectionAction externalCompanion(String recommendationId, String candidateId, int ordinal) {
            return new SelectionAction("EXTERNAL_COMPANION", recommendationId, "", "", candidateId, ordinal);
        }

        public static SelectionAction catalogCandidate(String recommendationId, String candidateId, int ordinal) {
            return new SelectionAction("CATALOG_CANDIDATE", recommendationId, "", "", candidateId, ordinal);
        }

        public static SelectionAction temporaryExternalCandidate(String sessionId, String candidateId, int ordinal) {
            return new SelectionAction("TEMPORARY_EXTERNAL_CANDIDATE", "", "", sessionId, candidateId, ordinal);
        }

        public static SelectionAction temporaryImageCandidate(String sessionId, String referenceId, int ordinal) {
            return new SelectionAction("TEMPORARY_IMAGE_CANDIDATE", "", "", sessionId, referenceId, ordinal);
        }

        private static String safe(String value) {
            return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
        }
    }
}
