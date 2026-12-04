package com.yubi.bondengine;

import com.yubi.bondengine.demand.DemandCalculator;
import com.yubi.bondengine.demand.DemandInput;
import com.yubi.bondengine.demand.DemandOutput;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DemandCalculatorTest {

    private final DemandCalculator calculator = new DemandCalculator();

    @Test
    void referencePriceProducesReferenceDemand() {
        DemandInput input = new DemandInput(
                bd("100"), bd("100"), bd("100"), bd("1.5"));

        DemandOutput output = calculator.calculate(input);

        assertEquals(bd("100.000000000000"), output.estimatedDemand());
        assertEquals(input.referenceDemand(), output.referenceDemand());
        assertEquals(input.referencePrice(), output.referencePrice());
        assertEquals(input.currentPrice(), output.currentPrice());
        assertEquals(input.elasticity(), output.elasticity());
    }

    @Test
    void positiveElasticityMakesDemandDecreaseWhenPriceIncreases() {
        DemandOutput output = calculator.calculate(new DemandInput(
                bd("100"), bd("100"), bd("120"), bd("1")));

        assertEquals(83.333333333333, output.estimatedDemand().doubleValue(), 1e-12);
    }

    @Test
    void positiveElasticityMakesDemandIncreaseWhenPriceDecreases() {
        DemandOutput output = calculator.calculate(new DemandInput(
                bd("100"), bd("100"), bd("80"), bd("1")));

        assertEquals(125.0, output.estimatedDemand().doubleValue(), 1e-12);
    }

    @Test
    void zeroElasticityKeepsDemandConstant() {
        DemandOutput output = calculator.calculate(new DemandInput(
                bd("100"), bd("100"), bd("250"), bd("0")));

        assertEquals(bd("100.000000000000"), output.estimatedDemand());
    }

    @Test
    void rejectsInvalidDemandInputs() {
        assertThrows(IllegalArgumentException.class, () -> new DemandInput(
                null, bd("100"), bd("100"), bd("1")));
        assertThrows(IllegalArgumentException.class, () -> new DemandInput(
                bd("0"), bd("100"), bd("100"), bd("1")));
        assertThrows(IllegalArgumentException.class, () -> new DemandInput(
                bd("100"), bd("0"), bd("100"), bd("1")));
        assertThrows(IllegalArgumentException.class, () -> new DemandInput(
                bd("100"), bd("100"), bd("-1"), bd("1")));
        assertThrows(IllegalArgumentException.class, () -> new DemandInput(
                bd("100"), bd("100"), bd("100"), bd("-0.1")));
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(null));
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
