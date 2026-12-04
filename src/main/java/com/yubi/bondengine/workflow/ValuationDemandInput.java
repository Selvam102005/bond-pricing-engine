package com.yubi.bondengine.workflow;

import com.yubi.bondengine.model.BondModels.BondInput;

import java.math.BigDecimal;

/** Request for the combined valuation and demand workflow. */
public record ValuationDemandInput(
        BondInput bond,
        double marketYield,
        BigDecimal referenceDemand,
        BigDecimal referencePrice,
        BigDecimal elasticity
) {
    public ValuationDemandInput {
        if (bond == null) {
            throw new IllegalArgumentException("bond is required");
        }
        if (!Double.isFinite(marketYield) || marketYield <= -1.0) {
            throw new IllegalArgumentException("marketYield must be finite and greater than -1");
        }
    }
}
