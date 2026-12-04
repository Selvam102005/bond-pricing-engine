package com.yubi.bondengine.demand;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Calculates demand using the constant-elasticity model:
 * Q = Q0 * (P / P0)^(-e).
 *
 * Monetary and quantity inputs remain BigDecimal values. Java has no native
 * BigDecimal fractional-power operation, so the dimensionless power factor is
 * evaluated with Math.pow after a finite conversion. The factor is converted
 * back to BigDecimal before multiplication. Intermediate results use 20
 * significant digits and the returned demand uses 12 decimal places, both
 * with HALF_EVEN rounding.
 */
@Service
public class DemandCalculator {

    private static final int INTERMEDIATE_SCALE = 24;
    private static final int OUTPUT_SCALE = 12;
    private static final MathContext CALCULATION_CONTEXT = new MathContext(20, RoundingMode.HALF_EVEN);

    public DemandOutput calculate(DemandInput input) {
        if (input == null) {
            throw new IllegalArgumentException("Demand input is required");
        }

        BigDecimal priceRatio = input.currentPrice()
                .divide(input.referencePrice(), INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN);
        double ratioValue = priceRatio.doubleValue();
        double elasticityValue = input.elasticity().doubleValue();
        if (!Double.isFinite(ratioValue) || !Double.isFinite(elasticityValue)) {
            throw new IllegalArgumentException("Demand inputs must have finite numeric representations");
        }

        double powerFactor = Math.pow(ratioValue, -elasticityValue);
        if (!Double.isFinite(powerFactor)) {
            throw new IllegalArgumentException("Calculated demand factor is not finite");
        }

        BigDecimal estimatedDemand = input.referenceDemand()
                .multiply(BigDecimal.valueOf(powerFactor), CALCULATION_CONTEXT)
                .setScale(OUTPUT_SCALE, RoundingMode.HALF_EVEN);

        return new DemandOutput(
                input.referenceDemand(),
                input.referencePrice(),
                input.currentPrice(),
                input.elasticity(),
                estimatedDemand);
    }
}
