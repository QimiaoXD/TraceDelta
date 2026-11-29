package io.tracedelta.evaluator;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class RuleEvaluatorRegistry {

    private final Map<String, RuleAssertionEvaluator> evaluators;

    public RuleEvaluatorRegistry(List<RuleAssertionEvaluator> evaluatorList) {
        Map<String, RuleAssertionEvaluator> map = new LinkedHashMap<>();
        if (evaluatorList != null) {
            for (RuleAssertionEvaluator evaluator : evaluatorList) {
                String canonical = normalize(evaluator.type());
                if (canonical != null) {
                    map.put(canonical, evaluator);
                }
            }
        }
        this.evaluators = Collections.unmodifiableMap(map);
    }

    public Optional<RuleAssertionEvaluator> find(String type) {
        String canonical = normalize(type);
        if (canonical == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(evaluators.get(canonical));
    }

    public Set<String> supportedTypes() {
        return evaluators.keySet();
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }
}
