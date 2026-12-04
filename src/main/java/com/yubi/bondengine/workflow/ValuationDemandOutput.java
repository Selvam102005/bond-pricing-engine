package com.yubi.bondengine.workflow;

import java.math.BigDecimal;

/**
 * Combined valuation and demand result. Demand is modelled from clean price,
 * because clean price excludes accrued interest. This is a modelling
 * assumption for this workflow, not a universal market-demand rule.
 */
public record ValuationDemandOutput(
        BigDecimal dirtyPrice,
        BigDecimal cleanPrice,
        BigDecimal accruedInterest,
        double marketYield,
        BigDecimal referenceDemand,
        BigDecimal referencePrice,
        BigDecimal currentPriceUsedForDemand,
        BigDecimal elasticity,
        BigDecimal estimatedDemand
) {}
