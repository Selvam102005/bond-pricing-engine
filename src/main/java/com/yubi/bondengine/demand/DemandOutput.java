package com.yubi.bondengine.demand;

import java.math.BigDecimal;

/** Demand estimate together with the assumptions used to produce it. */
public record DemandOutput(
        BigDecimal referenceDemand,
        BigDecimal referencePrice,
        BigDecimal currentPrice,
        BigDecimal elasticity,
        BigDecimal estimatedDemand
) {}
