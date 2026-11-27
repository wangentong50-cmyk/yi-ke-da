package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;

/** Carries the validated semantic action back to a channel state machine, without parsing reply text. */
public final class AgentGuideTurnOutcome {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private AgentGuideTurnOutcome() { }
    public static Scope open() {
        var scope = new Scope(CURRENT.get());
        CURRENT.set(scope);
        return scope;
    }
    public static void complete(LlmToolRoutePlanner.Plan plan) { complete(plan, java.util.List.of()); }
    public static void planningFailed(){var scope=CURRENT.get();if(scope!=null)scope.planningFailed=true;}
    public static void requireQuoteSelection(java.util.List<QuotedImageContext.SelectionChoice> choices){
        var scope=CURRENT.get();if(scope!=null&&choices!=null&&choices.size()>1){scope.quoteChoices=java.util.List.copyOf(choices);scope.planningFailed=false;scope.action="CLARIFY_QUOTE_SELECTION";}
    }
    public static void complete(LlmToolRoutePlanner.Plan plan,
            java.util.List<com.example.ykdsummer.ai.model.ToolExecutionEvidence> evidence) {
        var scope = CURRENT.get();
        if (scope != null && plan != null) { scope.action = plan.action(); scope.tools = plan.selectedTools();
            scope.selectionSucceeded = evidence != null&&evidence.stream().anyMatch(e->e!=null&&e.provesStateChange()
                &&java.util.Set.of("select_current_outfit","select_temporary_garment_candidate","select_recommended_outfit").contains(e.toolName()));
            scope.requestsTryOn=java.util.Set.of("TRY_ON","TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT","VIRTUAL_TRY_ON").contains(plan.action())
                ||java.util.Set.of("TRY_ON","TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT","VIRTUAL_TRY_ON").contains(plan.intent());
            scope.tryOnSubmitted = evidence != null && evidence.stream().anyMatch(e ->
                    "TASK_CREATED".equals(e.kind()) && e.count() > 0
                    && java.util.Set.of("try_on_quoted_outfit","virtual_try_on_selected_outfit", "virtual_try_on_temporary_outfit")
                        .contains(e.toolName())); }
    }
    public static final class Scope implements AutoCloseable {
        private final Scope previous;
        private String action = "";
        private boolean tryOnSubmitted,selectionSucceeded,requestsTryOn,planningFailed;
        private java.util.List<String> tools = java.util.List.of();
        private java.util.List<QuotedImageContext.SelectionChoice> quoteChoices = java.util.List.of();
        private Scope(Scope previous) { this.previous = previous; }
        public boolean plannedBoard() {
            return tools.stream().anyMatch(java.util.Set.of("show_selected_outfit_board",
                    "compose_quoted_outfit", "compose_retained_outfit",
                    "compose_temporary_garment_outfit_board", "compose_external_outfit_board")::contains);
        }
        public boolean tryOnSubmitted() { return tryOnSubmitted; }
        public boolean planningFailed(){return planningFailed;}
        public java.util.List<QuotedImageContext.SelectionChoice> quoteChoices(){return quoteChoices;}
        public boolean readOnly(){return !tryOnSubmitted&&tools.stream().allMatch(n->AgentToolCatalog.find(n).map(t->t.risk()==AgentToolCatalog.Risk.READ_ONLY).orElse(false));}
        public boolean selectionSucceeded(){return selectionSucceeded;}
        public boolean requestsTryOn(){return requestsTryOn;}
        public String action() { return action; }
        public boolean declinesTryOn() { return "DECLINE_TRY_ON".equals(action) || "CANCEL_TRY_ON".equals(action); }
        @Override public void close() {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
