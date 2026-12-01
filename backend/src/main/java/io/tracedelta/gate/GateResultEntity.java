package io.tracedelta.gate;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("gate_result")
public class GateResultEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long gateRuleId;
    private String gateRuleNameSnapshot;
    private String scope;
    private Long targetId;
    private String targetNameSnapshot;
    private String status;
    private Integer totalChecks;
    private Integer passedChecks;
    private Integer failedChecks;
    private String ruleSnapshotJson;
    private String triggersJson;
    private LocalDateTime evaluatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getGateRuleId() { return gateRuleId; }
    public void setGateRuleId(Long gateRuleId) { this.gateRuleId = gateRuleId; }
    public String getGateRuleNameSnapshot() { return gateRuleNameSnapshot; }
    public void setGateRuleNameSnapshot(String gateRuleNameSnapshot) { this.gateRuleNameSnapshot = gateRuleNameSnapshot; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }
    public Long getTargetId() { return targetId; }
    public void setTargetId(Long targetId) { this.targetId = targetId; }
    public String getTargetNameSnapshot() { return targetNameSnapshot; }
    public void setTargetNameSnapshot(String targetNameSnapshot) { this.targetNameSnapshot = targetNameSnapshot; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getTotalChecks() { return totalChecks; }
    public void setTotalChecks(Integer totalChecks) { this.totalChecks = totalChecks; }
    public Integer getPassedChecks() { return passedChecks; }
    public void setPassedChecks(Integer passedChecks) { this.passedChecks = passedChecks; }
    public Integer getFailedChecks() { return failedChecks; }
    public void setFailedChecks(Integer failedChecks) { this.failedChecks = failedChecks; }
    public String getRuleSnapshotJson() { return ruleSnapshotJson; }
    public void setRuleSnapshotJson(String ruleSnapshotJson) { this.ruleSnapshotJson = ruleSnapshotJson; }
    public String getTriggersJson() { return triggersJson; }
    public void setTriggersJson(String triggersJson) { this.triggersJson = triggersJson; }
    public LocalDateTime getEvaluatedAt() { return evaluatedAt; }
    public void setEvaluatedAt(LocalDateTime evaluatedAt) { this.evaluatedAt = evaluatedAt; }
}
