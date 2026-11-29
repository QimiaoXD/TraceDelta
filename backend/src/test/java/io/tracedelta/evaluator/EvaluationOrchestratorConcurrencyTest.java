package io.tracedelta.evaluator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalScoreConclusion;
import io.tracedelta.target.CaseSnapshot;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class EvaluationOrchestratorConcurrencyTest {

    private EvalScoreMapper scoreMapper;
    private TransactionTemplate transactionTemplate;
    private EvaluationOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        RuleEvaluatorRegistry registry = new RuleEvaluatorRegistry(List.of(
                new JsonValidEvaluator(objectMapper),
                new ContainsEvaluator()));
        scoreMapper = mock(EvalScoreMapper.class);
        transactionTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        orchestrator = new EvaluationOrchestrator(registry, scoreMapper, transactionTemplate, objectMapper);
    }

    @Test
    void avoidsGapLockDeleteWhenNoExistingScoresExist() {
        when(scoreMapper.findByResultIdOrdered(101L)).thenReturn(List.of());

        CaseScoreSummary summary = orchestrator.evaluateAndPersist(
                enabledRun(1L),
                result(101L, "k1"),
                snapshot("[{\"type\":\"json_valid\"},{\"type\":\"contains\",\"expected\":\"ok\"}]"),
                "{\"answer\":\"ok\"}");

        assertThat(summary.conclusion()).isEqualTo(EvalScoreConclusion.PASSED);
        assertThat(summary.totalAssertions()).isEqualTo(2);
        verify(scoreMapper, never()).deleteByResultId(any());
        verify(scoreMapper, never()).deleteById(any(Long.class));
        verify(scoreMapper, times(2)).insert(any(EvalScoreEntity.class));
    }

    @Test
    void deletesStaleScoresByPrimaryKeyInsteadOfSecondaryIndexRange() {
        EvalScoreEntity stale = new EvalScoreEntity();
        stale.setId(777L);
        stale.setEvalResultId(102L);
        when(scoreMapper.findByResultIdOrdered(102L)).thenReturn(List.of(stale));

        CaseScoreSummary summary = orchestrator.evaluateAndPersist(
                enabledRun(1L),
                result(102L, "k2"),
                snapshot("[{\"type\":\"json_valid\"}]"),
                "{\"ok\":true}");

        assertThat(summary.conclusion()).isEqualTo(EvalScoreConclusion.PASSED);
        verify(scoreMapper, never()).deleteByResultId(any());
        verify(scoreMapper, times(1)).deleteById(777L);
        verify(scoreMapper, times(1)).insert(any(EvalScoreEntity.class));
    }

    @Test
    void retriesTransientDeadlockAndSucceeds() {
        when(scoreMapper.findByResultIdOrdered(103L)).thenReturn(List.of());
        AtomicInteger attempts = new AtomicInteger();
        when(scoreMapper.insert(any(EvalScoreEntity.class))).thenAnswer(inv -> {
            if (attempts.incrementAndGet() == 1) {
                throw new DeadlockLoserDataAccessException("Simulated InnoDB deadlock", null);
            }
            return 1;
        });

        CaseScoreSummary summary = orchestrator.evaluateAndPersist(
                enabledRun(1L),
                result(103L, "k3"),
                snapshot("[{\"type\":\"json_valid\"}]"),
                "{\"ok\":true}");

        assertThat(summary.conclusion()).isEqualTo(EvalScoreConclusion.PASSED);
        assertThat(attempts.get()).isEqualTo(2);
    }

    private EvalRunEntity enabledRun(long id) {
        EvalRunEntity r = new EvalRunEntity();
        r.setId(id);
        r.setRuleEvalEnabled(true);
        return r;
    }

    private EvalResultEntity result(long id, String key) {
        EvalResultEntity r = new EvalResultEntity();
        r.setId(id);
        r.setCaseKey(key);
        return r;
    }

    private CaseSnapshot snapshot(String assertionsJson) {
        return new CaseSnapshot("k", "h", "{\"question\":\"q\"}", null, null, assertionsJson, null);
    }
}
