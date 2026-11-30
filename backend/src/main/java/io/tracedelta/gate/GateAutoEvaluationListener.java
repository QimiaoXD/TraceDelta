package io.tracedelta.gate;

import io.tracedelta.report.EvalDiffCreatedEvent;
import io.tracedelta.runner.EvalRunFinalizedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class GateAutoEvaluationListener {

    private static final Logger log = LoggerFactory.getLogger(GateAutoEvaluationListener.class);

    private final GateService gateService;

    public GateAutoEvaluationListener(GateService gateService) {
        this.gateService = gateService;
    }

    @EventListener
    public void onRunFinalized(EvalRunFinalizedEvent event) {
        if (event == null || event.runId() == null || event.gateRuleId() == null) {
            return;
        }
        try {
            gateService.evaluateGate(new EvaluateGateRequest(event.gateRuleId(), GateScope.RUN, event.runId()));
        } catch (Exception ex) {
            log.warn("Auto RUN gate evaluation failed for run={} rule={}: {}",
                    event.runId(), event.gateRuleId(), ex.getMessage());
        }
    }

    @EventListener
    public void onDiffCreated(EvalDiffCreatedEvent event) {
        if (event == null || event.diffId() == null || event.gateRuleId() == null) {
            return;
        }
        try {
            gateService.evaluateGate(new EvaluateGateRequest(event.gateRuleId(), GateScope.DIFF, event.diffId()));
        } catch (Exception ex) {
            log.warn("Auto DIFF gate evaluation failed for diff={} rule={}: {}",
                    event.diffId(), event.gateRuleId(), ex.getMessage());
        }
    }
}
