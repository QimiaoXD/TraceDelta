package io.tracedelta.gate;

import io.tracedelta.common.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/gates")
public class GateController {

    private final GateService gateService;

    public GateController(GateService gateService) {
        this.gateService = gateService;
    }

    @PostMapping("/rules")
    public ApiResponse<GateRuleView> createRule(@Valid @RequestBody GateRuleUpsertRequest request) {
        return ApiResponse.ok(gateService.createRule(request));
    }

    @GetMapping("/rules")
    public ApiResponse<List<GateRuleView>> listRules(@RequestParam(required = false) GateScope scope) {
        return ApiResponse.ok(gateService.listRules(scope));
    }

    @GetMapping("/rules/{id}")
    public ApiResponse<GateRuleView> getRule(@PathVariable Long id) {
        return ApiResponse.ok(gateService.getRule(id));
    }

    @PutMapping("/rules/{id}")
    public ApiResponse<GateRuleView> updateRule(
            @PathVariable Long id,
            @Valid @RequestBody GateRuleUpsertRequest request) {
        return ApiResponse.ok(gateService.updateRule(id, request));
    }

    @DeleteMapping("/rules/{id}")
    public ApiResponse<Void> deleteRule(@PathVariable Long id) {
        gateService.deleteRule(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/evaluate")
    public ApiResponse<GateResultView> evaluate(@Valid @RequestBody EvaluateGateRequest request) {
        return ApiResponse.ok(gateService.evaluateGate(request));
    }

    @GetMapping("/results")
    public ApiResponse<List<GateResultView>> listResults(
            @RequestParam(required = false) GateScope scope,
            @RequestParam(required = false) Long targetId) {
        return ApiResponse.ok(gateService.listResults(scope, targetId));
    }

    @GetMapping("/results/{id}")
    public ApiResponse<GateResultView> getResult(@PathVariable Long id) {
        return ApiResponse.ok(gateService.getResult(id));
    }
}
