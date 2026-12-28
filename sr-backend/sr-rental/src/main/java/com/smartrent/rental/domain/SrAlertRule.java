package com.smartrent.rental.domain;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;
import com.fasterxml.jackson.annotation.JsonFormat;

/** 告警阈值规则实体 */
public class SrAlertRule implements Serializable {
    private static final long serialVersionUID = 1L;
    private Long ruleId;
    private String ruleName;
    private String deviceType;
    private String metricName;
    private String compareOp;
    private BigDecimal thresholdVal;
    private String unit;
    private String severity;
    private String enabled;
    private String description;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Date createTime;

    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }
    public String getDeviceType() { return deviceType; }
    public void setDeviceType(String deviceType) { this.deviceType = deviceType; }
    public String getMetricName() { return metricName; }
    public void setMetricName(String metricName) { this.metricName = metricName; }
    public String getCompareOp() { return compareOp; }
    public void setCompareOp(String compareOp) { this.compareOp = compareOp; }
    public BigDecimal getThresholdVal() { return thresholdVal; }
    public void setThresholdVal(BigDecimal thresholdVal) { this.thresholdVal = thresholdVal; }
    public String getUnit() { return unit; }
    public void setUnit(String unit) { this.unit = unit; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getEnabled() { return enabled; }
    public void setEnabled(String enabled) { this.enabled = enabled; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Date getCreateTime() { return createTime; }
    public void setCreateTime(Date createTime) { this.createTime = createTime; }
}
