package com.example.ykdsummer.ai.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 连接 Spring AI 工具和微信回复层的“一轮请求收件箱”。
 * 同一条模型调用在同一个执行线程中完成；结束时立即清空，避免不同微信用户串图。
 */
@Component
public class ToolArtifactCollector {
    private final ThreadLocal<Context> current = new ThreadLocal<>();

    public void begin(String userId) {
        current.set(new Context(userId, new ArrayList<>(), new ArrayList<>()));
    }

    public String userId() {
        Context context = current.get();
        return context == null ? "unknown" : context.userId();
    }

    public void add(AiArtifact artifact) {
        Context context = current.get();
        if (context != null && artifact != null) {
            String page = artifact.recommendationPageKey();
            if (!page.isBlank() && context.artifacts().stream().anyMatch(existing ->
                    !existing.recommendationPageKey().isBlank() && !page.equals(existing.recommendationPageKey()))) {
                context.artifacts().removeIf(existing -> !existing.recommendationPageKey().isBlank()
                        && !page.equals(existing.recommendationPageKey()));
                context.evidence().removeIf(ToolExecutionEvidence::provesRetrieval);
            }
            boolean duplicatePayload = artifact.type() == AiArtifact.Type.IMAGE
                    && context.artifacts().stream()
                    .anyMatch(existing -> existing.type() == artifact.type()
                            && existing.bytes() != null
                            && artifact.bytes() != null
                            && Arrays.equals(existing.bytes(), artifact.bytes()));
            if (!duplicatePayload) {
                context.artifacts().add(artifact);
            }
        }
    }

    public void recordEvidence(ToolExecutionEvidence evidence) {
        Context context = current.get();
        if (context != null && evidence != null) {
            context.evidence().add(evidence);
        }
    }
    public List<ToolExecutionEvidence> evidenceSnapshot(){var c=current.get();return c==null?List.of():List.copyOf(c.evidence());}
    public List<AiArtifact> artifactSnapshot(){var c=current.get();return c==null?List.of():List.copyOf(c.artifacts());}

    public List<AiArtifact> finish() {
        return finishSnapshot().artifacts();
    }

    public Snapshot finishSnapshot() {
        Context context = current.get();
        current.remove();
        return context == null
                ? Snapshot.empty()
                : new Snapshot(context.artifacts(), context.evidence());
    }

    public void discard() {
        current.remove();
    }

    public boolean hasArtifacts() {
        Context context=current.get();
        return context!=null&&!context.artifacts().isEmpty();
    }

    private record Context(
            String userId,
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> evidence
    ) { }

    public record Snapshot(List<AiArtifact> artifacts, List<ToolExecutionEvidence> evidence) {
        public Snapshot {
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public static Snapshot empty() {
            return new Snapshot(List.of(), List.of());
        }
    }
}
