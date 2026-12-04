package com.yubi.bondengine.demand;

import java.math.BigDecimal;

/**
 * Inputs for the constant-elasticity demand model:
 * Q = Q0 * (P / P0)^(-e).
 */
public record DemandInput(
        BigDecimal referenceDemand,
        BigDecimal referencePrice,
        BigDecimal currentPrice,
        BigDecimal elasticity
) {
    public DemandInput {
        if (referenceDemand == null || referencePrice == null
                || currentPrice == null || elasticity == null) {
            throw new IllegalArgumentException("All demand inputs are required");
        }
        if (referenceDemand.signum() <= 0) {
            throw new IllegalArgumentException("referenceDemand must be greater than zero");
        }
        if (referencePrice.signum() <= 0) {
            throw new IllegalArgumentException("referencePrice must be greater than zero");
        }
        if (currentPrice.signum() <= 0) {
            throw new IllegalArgumentException("currentPrice must be greater than zero");
        }
        if (elasticity.signum() < 0) {
            throw new IllegalArgumentException("elasticity must be greater than or equal to zero");
        }
    }
}
