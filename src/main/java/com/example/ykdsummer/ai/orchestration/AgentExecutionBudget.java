package com.example.ykdsummer.ai.orchestration;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared guard for one user request that may enter the gateway more than once.
 *
 * <p>{@link com.example.ykdsummer.ai.orchestration.BoundedToolCallingManager}
 * still protects each Spring AI gateway execution. This object adds the parent
 * request boundary, so an evidence repair or retry cannot silently reset the
 * overall tool-round budget.</p>
 */
public final class AgentExecutionBudget {
    private volatile int maxModelRequests;
    private final int modelRequestCeiling;
    private volatile int maxToolRounds;
    private final int toolRoundCeiling;
    private final AtomicInteger modelRequests = new AtomicInteger();
    private final AtomicInteger toolRounds = new AtomicInteger();
    private int corrections,replans;
    private final java.util.Set<String> correctionFingerprints=new java.util.HashSet<>();
    private java.util.function.BiPredicate<String,String> recoveryReservation=(kind,fingerprint)->true;
    public synchronized AgentExecutionBudget onRecoveryReservation(java.util.function.BiPredicate<String,String> reservation){recoveryReservation=java.util.Objects.requireNonNull(reservation);return this;}
    /** Corrections share the parent request, including nested gateways and visual workers. */
    public synchronized boolean tryReserveCorrection(String layer,String code,String detail,boolean replan){
        String fingerprint=PipelineDiagnostics.hash(layer+"|"+code+"|"+detail);
        if(remainingTimeMillis()<=0||remainingModelRequests()<1||corrections>=3||replan&&replans>=1||correctionFingerprints.contains(fingerprint))return false;
        if(!recoveryReservation.test(replan?"REPLAN":"REPAIR",fingerprint))return false;
        correctionFingerprints.add(fingerprint);corrections++;if(replan)replans++;
        PipelineDiagnostics.record("RECOVERY_RESERVED",java.util.Map.of("layer",layer,"code",code,"fingerprint",fingerprint,"corrections",corrections,"replans",replans,"remainingModelCalls",remainingModelRequests()));
        return true;
    }
    public synchronized int correctionsUsed(){return corrections;}
    public synchronized int replansUsed(){return replans;}
    public synchronized void restoreRecovery(int models,int tools,int repairs,int replans,java.util.Set<String> fingerprints){
        modelRequests.set(Math.max(modelRequests.get(),models));toolRounds.set(Math.max(toolRounds.get(),tools));
        corrections=Math.max(corrections,repairs);this.replans=Math.max(this.replans,replans);correctionFingerprints.addAll(fingerprints);
    }
    private volatile java.time.Instant deadline;
    private volatile java.util.function.Predicate<String> durableReservation = ignored -> true;
    /** Persist before calling a model/tool; a crash cannot refund already submitted work. */
    public AgentExecutionBudget onReservation(java.util.function.Predicate<String> reservation) {
        durableReservation = java.util.Objects.requireNonNull(reservation);
        return this;
    }
    /** A nested workflow can tighten this deadline, never refresh the parent's clock. */
    public synchronized AgentExecutionBudget limitDeadline(java.time.Instant value){
        if(value!=null&&(deadline==null||value.isBefore(deadline)))deadline=value;return this;
    }
    public java.time.Instant deadline(){return deadline;}
    public long remainingTimeMillis(){return deadline==null?Long.MAX_VALUE:Math.max(0,java.time.Duration.between(java.time.Instant.now(),deadline).toMillis());}

    public AgentExecutionBudget(int maxModelRequests, int maxToolRounds) {
        this(maxModelRequests, maxToolRounds, maxModelRequests);
    }

    private AgentExecutionBudget(int maxModelRequests, int maxToolRounds, int modelRequestCeiling) {
        this.maxModelRequests = positive(maxModelRequests, "maxModelRequests");
        this.modelRequestCeiling = Math.max(this.maxModelRequests,
                positive(modelRequestCeiling, "modelRequestCeiling"));
        this.maxToolRounds = nonNegative(maxToolRounds, "maxToolRounds");
        this.toolRoundCeiling = Math.max(maxToolRounds, modelRequestCeiling);
    }

    public static AgentExecutionBudget forRequest(String prompt, List<?> images, List<?> files) {
        String safePrompt = prompt == null ? "" : prompt;
        boolean complex = (images != null && !images.isEmpty())
                || (files != null && !files.isEmpty())
                || safePrompt.length() > 600;
        return (complex ? new AgentExecutionBudget(8, 8, 8) : new AgentExecutionBudget(4, 4, 8))
            .limitDeadline(java.time.Instant.now().plusSeconds(150));
    }

    /**
     * Expands the current route budget after deterministic intent analysis has
     * established that a recommendation actually needs more child calls. The
     * ceiling keeps the generic request cap bounded; this is not an unlimited
     * retry path.
     */
    public synchronized boolean ensureModelRequestCapacity(int requiredTotal) {
        if (requiredTotal <= maxModelRequests) return true;
        if (requiredTotal > modelRequestCeiling) return false;
        maxModelRequests = requiredTotal;
        return true;
    }

    /** Promote an identified workflow atomically; never reset already consumed work. */
    public synchronized boolean ensureWorkflowCapacity(int modelTotal, int toolTotal) {
        if (modelTotal > modelRequestCeiling || toolTotal > toolRoundCeiling) return false;
        maxModelRequests = Math.max(maxModelRequests, modelTotal);
        maxToolRounds = Math.max(maxToolRounds, toolTotal);
        return true;
    }

    public boolean tryReserveModelRequest() {
        return reserveDurably(modelRequests, maxModelRequests, "MODEL");
    }

    public boolean tryReserveToolRound() {
        return reserveDurably(toolRounds, maxToolRounds, "TOOL");
    }

    private boolean reserveDurably(AtomicInteger counter,int limit,String kind) {
        if(remainingTimeMillis()<=0||!reserve(counter,limit))return false;
        try { if(durableReservation.test(kind))return true; }
        catch(RuntimeException failure) {counter.decrementAndGet();throw failure;}
        counter.decrementAndGet();return false;
    }

    public int maxModelRequests() {
        return maxModelRequests;
    }

    public int maxToolRounds() {
        return maxToolRounds;
    }

    public int modelRequestsUsed() {
        return modelRequests.get();
    }

    public int toolRoundsUsed() {
        return toolRounds.get();
    }

    public int remainingModelRequests() {
        return Math.max(0, maxModelRequests - modelRequests.get());
    }

    public int remainingToolRounds() {
        return Math.max(0, maxToolRounds - toolRounds.get());
    }

    private static boolean reserve(AtomicInteger counter, int limit) {
        while (true) {
            int current = counter.get();
            if (current >= limit) return false;
            if (counter.compareAndSet(current, current + 1)) return true;
        }
    }

    private static int positive(int value, String name) {
        if (value < 1) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    private static int nonNegative(int value, String name) {
        if (value < 0) throw new IllegalArgumentException(name + " must not be negative");
        return value;
    }
}
