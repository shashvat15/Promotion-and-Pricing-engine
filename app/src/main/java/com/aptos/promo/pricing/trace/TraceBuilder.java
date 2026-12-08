package com.aptos.promo.pricing.trace;

import com.aptos.promo.pricing.model.Rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Collects applied and rejected rules during a pricing run and produces a {@link Trace}
 * with both lists sorted by rule id.
 */
public final class TraceBuilder {

    private final long version;
    private final String engineVersion;
    private final SortedMap<String, List<String>> unitsByApplied = new TreeMap<>();
    private final SortedMap<String, Long> savingByApplied = new TreeMap<>();
    private final SortedMap<String, String> groupOfApplied = new TreeMap<>();
    private final SortedMap<String, String> rejected = new TreeMap<>();

    public TraceBuilder(long version, String engineVersion) {
        this.version = version;
        this.engineVersion = engineVersion;
    }

    /** Record units and saving for an applied rule; repeated calls for one rule add up. */
    public void applied(Rule rule, List<String> units, long saving) {
        unitsByApplied.computeIfAbsent(rule.id(), id -> new ArrayList<>()).addAll(units);
        savingByApplied.merge(rule.id(), saving, Long::sum);
        if (rule.exclusivityGroup() != null) {
            groupOfApplied.put(rule.exclusivityGroup(), rule.id());
        }
    }

    public void rejected(Rule rule, String reason) {
        rejected.put(rule.id(), reason);
    }

    /**
     * Every eligible rule that was neither applied nor already rejected lost out:
     * to a rule in its own exclusivity group if one was applied, otherwise on total (D16).
     */
    public void rejectUnapplied(List<Rule> eligible) {
        for (Rule r : eligible) {
            if (savingByApplied.containsKey(r.id()) || rejected.containsKey(r.id())) {
                continue;
            }
            String winner = r.exclusivityGroup() == null ? null : groupOfApplied.get(r.exclusivityGroup());
            rejected.put(r.id(), winner != null ? RejectionReason.exclusiveWith(winner) : RejectionReason.WORSE_TOTAL);
        }
    }

    public Trace build(boolean searchTruncated) {
        List<AppliedRule> applied = new ArrayList<>();
        for (Map.Entry<String, Long> e : savingByApplied.entrySet()) {
            applied.add(new AppliedRule(e.getKey(), unitsByApplied.get(e.getKey()), e.getValue()));
        }
        List<RejectedRule> rejectedList = new ArrayList<>();
        rejected.forEach((id, reason) -> rejectedList.add(new RejectedRule(id, reason)));
        return new Trace(applied, rejectedList, version, engineVersion, searchTruncated);
    }
}
