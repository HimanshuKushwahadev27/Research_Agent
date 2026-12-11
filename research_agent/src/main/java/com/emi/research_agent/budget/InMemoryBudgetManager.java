package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class InMemoryBudgetManager implements BudgetManager {
    private static final BigDecimal TOKENS_PER_MILLION = new BigDecimal("1000000");

    private final ToolClientProperties properties;
    private final Clock clock;
    private final RunBudgetProperties budgetProperties;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<UsageCharge>> charges = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RunBudget> runs = new ConcurrentHashMap<>();
    private final java.util.Set<String> exhaustedModels = ConcurrentHashMap.newKeySet();

    public InMemoryBudgetManager(
            ToolClientProperties properties,
            Clock clock,
            RunBudgetProperties budgetProperties
    ) {
        this.properties = properties;
        this.clock = clock;
        this.budgetProperties = budgetProperties;
    }

    @Override
    public void beginRun(UUID runId, Brief.Limits limits) {
        runs.computeIfAbsent(runId, ignored -> new RunBudget(limits, clock.instant(), Phase.IDENTIFY));
    }

    @Override
    public void setPhase(UUID runId, Phase phase) {
        RunBudget run = runs.get(runId);
        if (run != null) {
            run.phase = phase;
        }
    }

    @Override
    public void checkBeforeCall(
            UUID runId,
            String tool,
            String model,
            long estimatedInputTokens,
            long maxOutputTokens
    ) {
        if (estimatedInputTokens < 0 || maxOutputTokens < 0) {
            throw new IllegalArgumentException("token estimates cannot be negative");
        }
        Optional<RunBudgetLimitException.Limit> limit = reachedLimit(runId);
        if (limit.isPresent()) {
            throw new RunBudgetLimitException(limit.get());
        }
        RunBudget run = runs.get(runId);
        if (run == null || (estimatedInputTokens == 0 && maxOutputTokens == 0)) {
            return;
        }
        long reserved = reservedTokens(run);
        long allowedTokens = run.limits.maxTokens() - reserved;
        long usedTokens = totalTokens(runId);
        long availableTokens = Math.max(0, allowedTokens - usedTokens);
        if (estimatedInputTokens > availableTokens
                || maxOutputTokens > availableTokens - estimatedInputTokens) {
            throw new RunBudgetLimitException(RunBudgetLimitException.Limit.TOKENS);
        }
        BigDecimal reservedCost = run.limits.maxCostUsd().multiply(reservedShare(run));
        BigDecimal allowedCost = run.limits.maxCostUsd().subtract(reservedCost);
        BigDecimal estimatedCost = estimateCost(model, estimatedInputTokens, maxOutputTokens);
        if (totalCostUsd(runId).add(estimatedCost).compareTo(allowedCost) > 0) {
            throw new RunBudgetLimitException(RunBudgetLimitException.Limit.COST);
        }
    }

    @Override
    public void reserveCall(
            UUID runId,
            String tool,
            String model,
            long estimatedInputTokens,
            long maxOutputTokens
    ) {
        if (estimatedInputTokens < 0 || maxOutputTokens < 0) {
            throw new IllegalArgumentException("token estimates cannot be negative");
        }
        RunBudget run = runs.get(runId);
        if (run == null || (estimatedInputTokens == 0 && maxOutputTokens == 0)) {
            checkBeforeCall(runId, tool, model, estimatedInputTokens, maxOutputTokens);
            return;
        }
        synchronized (run) {
            Optional<RunBudgetLimitException.Limit> limit = reachedLimit(runId, run);
            if (limit.isPresent()) {
                throw new RunBudgetLimitException(limit.get());
            }
            Thread caller = Thread.currentThread();
            CallReservation previous = run.reservations.get(caller);
            long pendingTokens = pendingTokens(run);
            BigDecimal pendingCost = pendingCost(run);
            if (previous != null) {
                pendingTokens -= previous.tokens();
                pendingCost = pendingCost.subtract(previous.cost());
            }
            int pendingCalls = pendingCalls(run);
            if (previous != null && !previous.committed()) {
                pendingCalls--;
            }
            int phaseCalls = run.usedCalls.getOrDefault(run.phase, 0)
                    + pendingCalls(run, run.phase)
                    - (previous != null && !previous.committed() && previous.phase() == run.phase ? 1 : 0);
            int stageLimit = stageCallLimit(run.phase);
            if (stageLimit >= 0 && phaseCalls >= stageLimit) {
                throw callLimit(run, run.phase);
            }
            int totalCalls = totalCalls(run) + pendingCalls;
            if (totalCalls + 1 + reservedForLaterStages(run, run.phase) > budgetProperties.getMaxLlmCallsPerRun()) {
                throw callLimit(run, run.phase);
            }

            long allowedTokens = run.limits.maxTokens() - reservedTokens(run);
            long availableTokens = Math.max(
                    0, allowedTokens - totalTokens(runId) - pendingTokens);
            long estimatedTokens = saturatedAdd(estimatedInputTokens, maxOutputTokens);
            if (estimatedTokens > availableTokens) {
                throw new RunBudgetLimitException(RunBudgetLimitException.Limit.TOKENS);
            }

            BigDecimal reservedCost = run.limits.maxCostUsd().multiply(reservedShare(run));
            BigDecimal allowedCost = run.limits.maxCostUsd().subtract(reservedCost);
            BigDecimal estimatedCost = estimateCost(model, estimatedInputTokens, maxOutputTokens);
            if (totalCostUsd(runId).add(pendingCost).add(estimatedCost).compareTo(allowedCost) > 0) {
                throw new RunBudgetLimitException(RunBudgetLimitException.Limit.COST);
            }

            run.reservations.put(
                    caller, new CallReservation(estimatedTokens, estimatedCost, run.phase, false));
        }
    }

    @Override
    public void releaseCallReservation(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run != null) {
            synchronized (run) {
                run.reservations.remove(Thread.currentThread());
            }
        }
    }

    @Override
    public void commitCallReservation(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return;
        }
        synchronized (run) {
            Thread caller = Thread.currentThread();
            CallReservation reservation = run.reservations.get(caller);
            if (reservation == null || reservation.committed()) {
                return;
            }
            run.usedCalls.merge(reservation.phase(), 1, Integer::sum);
            run.reservations.put(caller, new CallReservation(
                    reservation.tokens(), reservation.cost(), reservation.phase(), true));
        }
    }

    @Override
    public CallUsage callUsage(UUID runId, Phase phase) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return new CallUsage(0, 0);
        }
        synchronized (run) {
            int used = run.usedCalls.getOrDefault(phase, 0);
            return new CallUsage(used, availableCalls(run, phase));
        }
    }

    @Override
    public Optional<Phase> callBudgetExceededStage(UUID runId) {
        RunBudget run = runs.get(runId);
        return run == null ? Optional.empty() : Optional.ofNullable(run.callBudgetExceededStage);
    }

    @Override
    public void latchDailyQuotaExhausted(String model) {
        String key = normalizeModel(model);
        if (!key.isBlank()) {
            exhaustedModels.add(key);
        }
    }

    @Override
    public boolean isDailyQuotaExhausted(String model) {
        return exhaustedModels.contains(normalizeModel(model));
    }

    @Override
    public boolean isAnyDailyQuotaExhausted() {
        return !exhaustedModels.isEmpty();
    }

    @Override
    public Optional<RunBudgetLimitException.Limit> reachedLimit(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return Optional.empty();
        }
        synchronized (run) {
            return reachedLimit(runId, run);
        }
    }

    private Optional<RunBudgetLimitException.Limit> reachedLimit(UUID runId, RunBudget run) {
        if (!clock.instant().isBefore(run.startedAt.plusSeconds(run.limits.maxSeconds()))) {
            return Optional.of(RunBudgetLimitException.Limit.TIME);
        }
        if (saturatedAdd(totalTokens(runId), pendingTokens(run))
                >= run.limits.maxTokens() - reservedTokens(run)) {
            return Optional.of(RunBudgetLimitException.Limit.TOKENS);
        }
        BigDecimal reservedCost = run.limits.maxCostUsd().multiply(reservedShare(run));
        if (totalCostUsd(runId).add(pendingCost(run))
                .compareTo(run.limits.maxCostUsd().subtract(reservedCost)) >= 0) {
            return Optional.of(RunBudgetLimitException.Limit.COST);
        }
        return Optional.empty();
    }

    @Override
    public boolean researchTimeReserveReached(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return false;
        }
        BigDecimal researchFraction = BigDecimal.ONE.subtract(budgetProperties.getTimeReserve());
        long researchSeconds = BigDecimal.valueOf(run.limits.maxSeconds())
                .multiply(researchFraction)
                .longValue();
        return !clock.instant().isBefore(run.startedAt.plusSeconds(researchSeconds));
    }

    @Override
    public Optional<java.time.Duration> remainingTime(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return Optional.empty();
        }
        java.time.Duration maxTime = java.time.Duration.ofSeconds(run.limits.maxSeconds());
        java.time.Duration elapsed = java.time.Duration.between(run.startedAt, clock.instant());
        if (elapsed.isNegative()) {
            elapsed = java.time.Duration.ZERO;
        }
        return Optional.of(elapsed.compareTo(maxTime) >= 0
                ? java.time.Duration.ZERO
                : maxTime.minus(elapsed));
    }

    @Override
    public void restoreCharges(UUID runId, List<UsageCharge> restoredCharges) {
        charges.put(runId, new CopyOnWriteArrayList<>(restoredCharges.stream()
                .map(charge -> new UsageCharge(
                        runId,
                        charge.tool(),
                        charge.model(),
                        charge.inputTokens(),
                        charge.outputTokens(),
                        estimateCost(charge.model(), charge.inputTokens(), charge.outputTokens()),
                        charge.chargedAt()))
                .toList()));
    }

    @Override
    public UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
        var charge = new UsageCharge(
                runId, tool, model, inputTokens, outputTokens, estimateCost(model, inputTokens, outputTokens),
                clock.instant());
        RunBudget run = runs.get(runId);
        if (run == null) {
            charges.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>()).add(charge);
        } else {
            synchronized (run) {
                run.reservations.remove(Thread.currentThread());
                charges.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>()).add(charge);
            }
        }
        return charge;
    }

    @Override
    public List<UsageCharge> charges(UUID runId) {
        return List.copyOf(charges.getOrDefault(runId, new CopyOnWriteArrayList<>()));
    }

    @Override
    public BigDecimal totalCostUsd(UUID runId) {
        return charges(runId).stream()
                .map(UsageCharge::estimatedCostUsd)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    public RunBudgetReport report(UUID runId, long elapsedMillis, int searches, int pagesFetched, int pagesFailed) {
        Map<String, List<UsageCharge>> byModel = new HashMap<>();
        charges(runId).forEach(charge ->
                byModel.computeIfAbsent(charge.model(), ignored -> new ArrayList<>()).add(charge));
        List<RunBudgetReport.ModelUsage> modelUsages = byModel.entrySet().stream()
                .map(entry -> new RunBudgetReport.ModelUsage(
                        entry.getKey(),
                        sumTokens(entry.getValue(), true),
                        sumTokens(entry.getValue(), false),
                        entry.getValue().stream().map(UsageCharge::estimatedCostUsd)
                                .reduce(BigDecimal.ZERO, BigDecimal::add)))
                .sorted(Comparator.comparing(RunBudgetReport.ModelUsage::model))
                .toList();
        return new RunBudgetReport(
                sumTokens(charges(runId), true),
                sumTokens(charges(runId), false),
                totalCostUsd(runId),
                elapsedMillis,
                searches,
                pagesFetched,
                pagesFailed,
                modelUsages);
    }

    private long totalTokens(UUID runId) {
        return charges(runId).stream()
                .mapToLong(charge -> saturatedAdd(charge.inputTokens(), charge.outputTokens()))
                .reduce(0, InMemoryBudgetManager::saturatedAdd);
    }

    private long sumTokens(List<UsageCharge> items, boolean input) {
        return items.stream()
                .mapToLong(charge -> input ? charge.inputTokens() : charge.outputTokens())
                .reduce(0, InMemoryBudgetManager::saturatedAdd);
    }

    private long reservedTokens(RunBudget run) {
        return BigDecimal.valueOf(run.limits.maxTokens())
                .multiply(reservedShare(run))
                .setScale(0, RoundingMode.CEILING)
                .longValueExact();
    }

    private BigDecimal reservedShare(RunBudget run) {
        return switch (run.phase) {
            case IDENTIFY, RESEARCH -> budgetProperties.getVerificationAssemblyReserve()
                    .add(budgetProperties.getExtractionReserve());
            case EXTRACTION -> budgetProperties.getVerificationAssemblyReserve();
            case FINALIZATION, ASSEMBLY, JUDGE -> BigDecimal.ZERO;
        };
    }

    private int availableCalls(RunBudget run, Phase phase) {
        int used = run.usedCalls.getOrDefault(phase, 0);
        int pending = pendingCalls(run, phase);
        int stageLimit = stageCallLimit(phase);
        int stageRemaining = stageLimit < 0 ? Integer.MAX_VALUE : Math.max(0, stageLimit - used - pending);
        int totalRemaining = Math.max(0,
                budgetProperties.getMaxLlmCallsPerRun()
                        - totalCalls(run)
                        - pendingCalls(run)
                        - reservedForLaterStages(run, phase));
        return Math.min(stageRemaining, totalRemaining);
    }

    private int stageCallLimit(Phase phase) {
        return switch (phase) {
            case IDENTIFY -> budgetProperties.getIdentifyLlmCalls();
            case RESEARCH -> budgetProperties.getResearchLlmCalls();
            case EXTRACTION -> budgetProperties.getExtractLlmCalls();
            case JUDGE -> budgetProperties.getJudgeLlmCalls();
            case FINALIZATION, ASSEMBLY -> -1;
        };
    }

    private int reservedForLaterStages(RunBudget run, Phase phase) {
        int reserved = 0;
        for (Phase future : CALL_ORDER.subList(CALL_ORDER.indexOf(phase) + 1, CALL_ORDER.size())) {
            int limit = stageCallLimit(future);
            if (limit >= 0) {
                reserved += Math.max(0,
                        limit - run.usedCalls.getOrDefault(future, 0) - pendingCalls(run, future));
            }
        }
        return reserved;
    }

    private RunBudgetLimitException callLimit(RunBudget run, Phase phase) {
        if (run.callBudgetExceededStage == null) {
            run.callBudgetExceededStage = phase;
        }
        return new RunBudgetLimitException(RunBudgetLimitException.Limit.CALLS, stageName(phase));
    }

    private String stageName(Phase phase) {
        return switch (phase) {
            case IDENTIFY -> "identify";
            case RESEARCH -> "research";
            case EXTRACTION -> "extract";
            case FINALIZATION -> "verification";
            case ASSEMBLY -> "assembly";
            case JUDGE -> "judge";
        };
    }

    private int totalCalls(RunBudget run) {
        return run.usedCalls.values().stream().mapToInt(Integer::intValue).sum();
    }

    private int pendingCalls(RunBudget run) {
        return (int) run.reservations.values().stream().filter(reservation -> !reservation.committed()).count();
    }

    private int pendingCalls(RunBudget run, Phase phase) {
        return (int) run.reservations.values().stream()
                .filter(reservation -> !reservation.committed() && reservation.phase() == phase)
                .count();
    }

    private String normalizeModel(String model) {
        String normalized = model == null ? "" : model.trim();
        if (normalized.equalsIgnoreCase("gemini") && properties.gemini() != null) {
            normalized = properties.gemini().model();
        } else if (normalized.equalsIgnoreCase("groq") && properties.groq() != null) {
            normalized = properties.groq().model();
        }
        return normalized == null ? "" : normalized.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private long pendingTokens(RunBudget run) {
        return run.reservations.values().stream()
                .mapToLong(CallReservation::tokens)
                .reduce(0, InMemoryBudgetManager::saturatedAdd);
    }

    private BigDecimal pendingCost(RunBudget run) {
        return run.reservations.values().stream()
                .map(CallReservation::cost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static long saturatedAdd(long left, long right) {
        if (Long.MAX_VALUE - left < right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private BigDecimal estimateCost(String model, long inputTokens, long outputTokens) {
        var pricing = model == null ? null : properties.pricing().models().get(model);
        return pricing == null
                ? BigDecimal.ZERO
                : pricing.inputUsdPerMillion().multiply(BigDecimal.valueOf(inputTokens))
                        .add(pricing.outputUsdPerMillion().multiply(BigDecimal.valueOf(outputTokens)))
                        .divide(TOKENS_PER_MILLION, 12, RoundingMode.HALF_UP);
    }

    private static final class RunBudget {
        private final Brief.Limits limits;
        private final Instant startedAt;
        private final Map<Thread, CallReservation> reservations = new IdentityHashMap<>();
        private final Map<Phase, Integer> usedCalls = new EnumMap<>(Phase.class);
        private volatile Phase phase;
        private Phase callBudgetExceededStage;

        private RunBudget(Brief.Limits limits, Instant startedAt, Phase phase) {
            this.limits = limits;
            this.startedAt = startedAt;
            this.phase = phase;
        }
    }

    private record CallReservation(long tokens, BigDecimal cost, Phase phase, boolean committed) {
    }

    private static final List<Phase> CALL_ORDER = List.of(
            Phase.IDENTIFY, Phase.RESEARCH, Phase.EXTRACTION,
            Phase.FINALIZATION, Phase.ASSEMBLY, Phase.JUDGE);
}
