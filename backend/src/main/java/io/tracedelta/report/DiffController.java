package io.tracedelta.report;

import io.tracedelta.common.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/diffs")
public class DiffController {

    private final DiffService diffService;

    public DiffController(DiffService diffService) {
        this.diffService = diffService;
    }

    @PostMapping
    public ApiResponse<DiffReportDetailView> create(@Valid @RequestBody CreateDiffRequest request) {
        return ApiResponse.ok(diffService.createDiff(request));
    }

    @GetMapping
    public ApiResponse<List<DiffReportSummaryView>> list() {
        return ApiResponse.ok(diffService.listDiffs());
    }

    @GetMapping("/{id}")
    public ApiResponse<DiffReportDetailView> get(@PathVariable Long id) {
        return ApiResponse.ok(diffService.getDiffDetail(id));
    }

    @GetMapping("/{id}/cases")
    public ApiResponse<List<DiffCaseView>> listCases(
            @PathVariable Long id,
            @RequestParam(required = false) RegressionDimension dimension,
            @RequestParam(required = false) Boolean onlyRegressed,
            @RequestParam(required = false) DiffAlignmentStatus alignment,
            @RequestParam(required = false) Boolean fairOnly,
            @RequestParam(required = false) String q) {
        return ApiResponse.ok(diffService.listCases(id, dimension, onlyRegressed, alignment, fairOnly, q));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        diffService.deleteDiff(id);
        return ApiResponse.ok(null);
    }
}
