package com.yubi.bondengine;

import com.yubi.bondengine.engine.BondPricingEngine;
import com.yubi.bondengine.convention.DayCountStrategy;
import com.yubi.bondengine.model.BondModels.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BondPricingEngineTest {

    private final BondPricingEngine engine = new BondPricingEngine();

    @Test
    void testParBondInvariant() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100.0),
                BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1),
                LocalDate.of(2028, 1, 1),
                LocalDate.of(2023, 1, 1),
                PaymentFrequency.ANNUAL,
                DayCountConvention.THIRTY_360
        );

        List<CashFlow> flows = engine.generateCashFlows(bond);
        BigDecimal dirtyPrice = engine.calculateDirtyPrice(flows, 0.05, bond.frequency());

        assertEquals(100.0, dirtyPrice.doubleValue(), 1e-4, "Price at coupon yield must be PAR!");
    }

    @Test
    void frequencyAwarePricesMatchIndependentFormulaAndParForAllFrequencies() {
        for (PaymentFrequency frequency : PaymentFrequency.values()) {
            BondInput bond = new BondInput(
                    new BigDecimal("100"), new BigDecimal("0.05"),
                    LocalDate.of(2023, 1, 1), LocalDate.of(2028, 1, 1),
                    LocalDate.of(2023, 1, 1), frequency, DayCountConvention.THIRTY_360);
            List<CashFlow> flows = engine.generateCashFlows(bond);

            BigDecimal expected = independentPrice(flows, 0.05, frequency.frequency);
            BigDecimal actual = engine.calculateDirtyPrice(flows, 0.05, frequency);

            assertTrue(expected.subtract(actual).abs().compareTo(new BigDecimal("0.000001")) <= 0,
                    frequency + " price must match the independent frequency-compounding formula");
            assertEquals(100.0, actual.doubleValue(), 1e-6,
                    frequency + " coupon-yield bond should price at par on regular 30/360 periods");
        }
    }

    @Test
    void ytmRepricesAtCouponFrequencyForAllFrequencies() {
        for (PaymentFrequency frequency : PaymentFrequency.values()) {
            BondInput bond = new BondInput(
                    new BigDecimal("100"), new BigDecimal("0.0475"),
                    LocalDate.of(2023, 1, 1), LocalDate.of(2033, 1, 1),
                    LocalDate.of(2023, 1, 1), frequency, DayCountConvention.THIRTY_360);
            List<CashFlow> flows = engine.generateCashFlows(bond);
            double expectedYield = 0.06375;
            BigDecimal target = engine.calculateDirtyPrice(flows, expectedYield, frequency);

            double solvedYield = engine.calculateYTM(flows, target.doubleValue(), frequency);
            BigDecimal repriced = engine.calculateDirtyPrice(flows, solvedYield, frequency);

            assertEquals(expectedYield, solvedYield, 1e-8, frequency + " YTM round trip");
            assertTrue(target.subtract(repriced).abs().compareTo(new BigDecimal("0.000001")) <= 0,
                    frequency + " YTM must reproduce the dirty price");
        }
    }

    @Test
    void irregularFinalCouponsUseDayCountAccrualAndFrequencyAwareDiscounting() {
        for (PaymentFrequency frequency : PaymentFrequency.values()) {
            for (DayCountConvention convention : DayCountConvention.values()) {
                BondInput bond = new BondInput(
                        new BigDecimal("1000"), new BigDecimal("0.06"),
                        LocalDate.of(2023, 1, 31), LocalDate.of(2024, 8, 15),
                        LocalDate.of(2023, 1, 31), frequency, convention);
                List<CashFlow> flows = engine.generateCashFlows(bond);
                CashFlow finalFlow = flows.get(flows.size() - 1);
                LocalDate previousCouponDate = flows.get(flows.size() - 2).paymentDate();
                double stubFraction = DayCountStrategy.getStrategy(convention)
                        .calculateYearFraction(previousCouponDate, bond.maturityDate());
                BigDecimal expectedFinalAmount = bond.faceValue().add(
                        bond.faceValue().multiply(bond.couponRate()).multiply(BigDecimal.valueOf(stubFraction)));
                double yield = 0.04125;
                BigDecimal expectedPrice = independentPrice(flows, yield, frequency.frequency);

                assertTrue(expectedFinalAmount.subtract(finalFlow.amount()).abs()
                                .compareTo(new BigDecimal("0.0000001")) <= 0,
                        frequency + " " + convention + " final stub amount");
                assertTrue(expectedPrice.subtract(
                                engine.calculateDirtyPrice(flows, yield, frequency)).abs()
                                .compareTo(new BigDecimal("0.000001")) <= 0,
                        frequency + " " + convention + " stub price");

                double solvedYield = engine.calculateYTM(flows, expectedPrice.doubleValue(), frequency);
                assertEquals(yield, solvedYield, 1e-8,
                        frequency + " " + convention + " stub YTM repricing");
            }
        }
    }

    @Test
    void ytmRejectsCashFlowsWithoutPositiveTimeValue() {
        List<CashFlow> settlementDateFlow = List.of(new CashFlow(
                LocalDate.of(2024, 1, 1), new BigDecimal("105"), 0.0));

        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateYTM(settlementDateFlow, 105.0, PaymentFrequency.ANNUAL));
    }

    @Test
    void finiteExtremeYieldsDoNotLeakNonFinitePrices() {
        BondInput bond = new BondInput(
                new BigDecimal("100"), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2123, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.QUARTERLY,
                DayCountConvention.THIRTY_360);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        assertEquals(BigDecimal.ZERO.setScale(6), engine.calculateDirtyPrice(
                flows, Double.MAX_VALUE, bond.frequency()));
        List<CashFlow> centuryCashFlow = List.of(new CashFlow(
                LocalDate.of(2123, 1, 1), new BigDecimal("100"), 100.0));
        assertTrue(engine.calculateDirtyPrice(
                centuryCashFlow, Math.nextUp(-1.0), PaymentFrequency.ANNUAL).signum() > 0);
    }

    @Test
    void scaleAwarePricingKeepsTinyCashFlowPresentValueFiniteAfterDiscountUnderflow() {
        BigDecimal amount = new BigDecimal("1E-903");
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(3023, 1, 1), amount, 1000.0));
        BigDecimal expected = amount.multiply(BigDecimal.valueOf(8).pow(1000))
                .setScale(6, java.math.RoundingMode.HALF_EVEN);

        BigDecimal actual = engine.calculateDirtyPrice(flows, -0.875, PaymentFrequency.ANNUAL);

        assertEquals(expected, actual);
        assertEquals(1.23, actual.doubleValue(), 0.01);
        assertEquals(-0.875, engine.calculateYTM(flows, actual.doubleValue(), PaymentFrequency.ANNUAL), 1e-10,
                "YTM must round trip a supported cash flow whose undiscounted value is far below double range");
    }

    @Test
    void zeroAmountCashFlowDoesNotTriggerDiscountUnderflow() {
        List<CashFlow> flows = List.of(
                new CashFlow(LocalDate.of(3023, 1, 1), BigDecimal.ZERO, 1000.0),
                new CashFlow(LocalDate.of(2024, 1, 1), BigDecimal.ONE, 1.0));

        assertEquals(new BigDecimal("8.000000"), engine.calculateDirtyPrice(
                flows, -0.875, PaymentFrequency.ANNUAL));
        assertEquals(-0.875, engine.calculateYTM(flows, 8.0, PaymentFrequency.ANNUAL), 1e-10);
    }

    @Test
    void largeCashFlowAndOverflowedDiscountFactorProduceRepresentableBigDecimalPrice() {
        BigDecimal amount = new BigDecimal("1E1000");
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(2025, 1, 1), amount, 2.0));
        BigDecimal expected = amount.divide(BigDecimal.valueOf(Double.MAX_VALUE).pow(2), 24,
                java.math.RoundingMode.HALF_EVEN).setScale(6, java.math.RoundingMode.HALF_EVEN);

        BigDecimal actual = engine.calculateDirtyPrice(flows, Double.MAX_VALUE, PaymentFrequency.ANNUAL);
        BigDecimal relativeError = actual.subtract(expected).abs()
                .divide(expected, 18, java.math.RoundingMode.HALF_EVEN);

        assertTrue(actual.signum() > 0);
        assertTrue(relativeError.compareTo(new BigDecimal("1E-12")) < 0,
                "Overflowing the double discount factor must not erase a representable contribution");
    }

    @Test
    void rejectsPresentValueOutsideBigDecimalRangeWithClearMessage() {
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(999_999_999, 1, 1), BigDecimal.ONE, Double.MAX_VALUE));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(flows, -0.5, PaymentFrequency.ANNUAL));
        assertTrue(error.getMessage().contains("representable BigDecimal range"));
    }

    @Test
    void presentValueAccumulationRetainsSmallTermsAcrossCancellationRegardlessOfOrder() {
        CashFlow largePositive = new CashFlow(
                LocalDate.of(2025, 1, 1), new BigDecimal("1E100"), 1.0);
        CashFlow small = new CashFlow(
                LocalDate.of(2025, 1, 1), BigDecimal.ONE, 1.0);
        CashFlow largeNegative = new CashFlow(
                LocalDate.of(2025, 1, 1), new BigDecimal("-1E100"), 1.0);
        List<List<CashFlow>> orderings = List.of(
                List.of(largePositive, small, largeNegative),
                List.of(largePositive, largeNegative, small),
                List.of(small, largeNegative, largePositive),
                List.of(largeNegative, small, largePositive));

        for (List<CashFlow> flows : orderings) {
            assertEquals(new BigDecimal("1.000000"), engine.calculateDirtyPrice(
                    flows, 0.0, PaymentFrequency.ANNUAL));
        }
    }

    @Test
    void zeroYieldPricesRoundCorrectlyAroundSixDecimalHalfBoundaries() {
        List<BigDecimal> amounts = List.of(
                new BigDecimal("1.2345674999999999"),
                new BigDecimal("1.2345675"),
                new BigDecimal("1.2345675000000001"));
        List<BigDecimal> expected = List.of(
                new BigDecimal("1.234567"),
                new BigDecimal("1.234568"),
                new BigDecimal("1.234568"));

        for (int i = 0; i < amounts.size(); i++) {
            List<CashFlow> flows = List.of(new CashFlow(
                    LocalDate.of(2025, 1, 1), amounts.get(i), 1.0));
            assertEquals(expected.get(i), engine.calculateDirtyPrice(
                    flows, 0.0, PaymentFrequency.ANNUAL));
        }

        List<CashFlow> aggregateAtBoundary = List.of(
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("0.6"), 1.0),
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("0.6345675000000001"), 1.0));
        assertEquals(new BigDecimal("1.234568"), engine.calculateDirtyPrice(
                aggregateAtBoundary, 0.0, PaymentFrequency.ANNUAL));
    }

    @Test
    void certifiedRoundingResolvesReviewerTailExampleAndProgressivelySmallerTails() {
        for (int tailPosition : List.of(100, 200, 400)) {
            BigDecimal truePresentValue = new BigDecimal("1.2345665")
                    .add(BigDecimal.ONE.scaleByPowerOfTen(-tailPosition));
            BigDecimal amount = truePresentValue.multiply(BigDecimal.valueOf(2));
            List<CashFlow> flows = List.of(new CashFlow(
                    LocalDate.of(2025, 1, 1), amount, 1.0));

            assertEquals(new BigDecimal("1.234567"), engine.calculateDirtyPrice(
                    flows, 1.0, PaymentFrequency.ANNUAL), "tail at 1E-" + tailPosition);
        }
    }

    @Test
    void tinyYieldDiscountsHugeAmountUsingDecimalYieldRepresentation() {
        List<CashFlow> flows = List.of(new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("1E1000"), 1.0));
        BigDecimal result = engine.calculateDirtyPrice(flows, Double.MIN_VALUE, PaymentFrequency.ANNUAL);
        // Independent expansion: 1E1000 / (1 + Double.MIN_VALUE), rounded to six places.
        BigDecimal reference = new BigDecimal("1E1000").divide(
                BigDecimal.ONE.add(new BigDecimal("4.9E-324")), 6, java.math.RoundingMode.HALF_EVEN);
        assertEquals(reference, result);
        assertTrue(result.compareTo(new BigDecimal("1E1000")) < 0);
    }

    @Test
    void fractionalExponentExercisesAdaptiveCertificationAtHalfMicroBoundaries() {
        for (int tailPosition : List.of(12, 40, 100)) {
            for (String center : List.of("1.2345665", "1.2345675")) {
                BigDecimal pv = new BigDecimal(center).add(BigDecimal.ONE.scaleByPowerOfTen(-tailPosition));
                BigDecimal amount = pv.multiply(BigDecimal.valueOf(2)); // base 4, exponent 0.5
                assertEquals(new BigDecimal(center.equals("1.2345665") ? "1.234567" : "1.234568"),
                        engine.calculateDirtyPrice(List.of(new CashFlow(LocalDate.of(2025, 1, 1), amount, 0.5)),
                                3.0, PaymentFrequency.ANNUAL));
            }
        }
    }

    @Test
    void rejectsUnsupportedAbsoluteOutputMagnitudesBeforeScaling() {
        for (String amount : List.of("1E+1000000000", "1E-1000000000")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> engine.calculateDirtyPrice(List.of(new CashFlow(LocalDate.of(2025, 1, 1),
                            new BigDecimal(amount), 1.0)), 0.0, PaymentFrequency.ANNUAL));
            assertTrue(error.getMessage().contains("supported output magnitude"));
        }
        IllegalArgumentException multiple = assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(List.of(
                        new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("1E+1000000000"), 1.0),
                        new CashFlow(LocalDate.of(2026, 1, 1), new BigDecimal("2E+1000000000"), 2.0)),
                        0.0, PaymentFrequency.ANNUAL));
        assertTrue(multiple.getMessage().contains("supported output magnitude"));
        BigDecimal normalLargeAmount = new BigDecimal("1.2345675E+500");
        assertEquals(normalLargeAmount.setScale(6), engine.calculateDirtyPrice(
                List.of(new CashFlow(LocalDate.of(2025, 1, 1), normalLargeAmount, 1.0)),
                0.0, PaymentFrequency.ANNUAL));
    }

    @Test
    void exactSingleFlowFastPathRejectsMagnitudeAndCoefficientLimitViolations() {
        CashFlow maximumExponentAmount = new CashFlow(
                LocalDate.of(2024, 1, 1), new BigDecimal("1E10000"), 1.0);
        CashFlow discountedBeyondMagnitude = new CashFlow(
                LocalDate.of(2024, 1, 1), new BigDecimal("9E10000"), 1.0);

        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(
                        List.of(maximumExponentAmount), 0.0, PaymentFrequency.ANNUAL));
        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(
                        List.of(discountedBeyondMagnitude), -0.5, PaymentFrequency.ANNUAL));
    }

    @Test
    void exactHalfMicroTiesUseHalfEvenRounding() {
        List<CashFlow> lowerEvenTie = List.of(new CashFlow(
                LocalDate.of(2025, 1, 1), new BigDecimal("1.2345665"), 1.0));
        List<CashFlow> upperOddTie = List.of(new CashFlow(
                LocalDate.of(2025, 1, 1), new BigDecimal("1.2345675"), 1.0));

        assertEquals(new BigDecimal("1.234566"), engine.calculateDirtyPrice(
                lowerEvenTie, 0.0, PaymentFrequency.ANNUAL));
        assertEquals(new BigDecimal("1.234568"), engine.calculateDirtyPrice(
                upperOddTie, 0.0, PaymentFrequency.ANNUAL));
    }

    @Test
    void rejectsCashFlowsWhoseScaleSpanCouldCauseExcessiveExactAdditionAllocation() {
        List<CashFlow> flows = List.of(
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("1E+1000000000"), 1.0),
                new CashFlow(LocalDate.of(2025, 1, 1), BigDecimal.ONE, 1.0),
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-1E+1000000000"), 1.0));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(flows, 0.0, PaymentFrequency.ANNUAL));
        assertTrue(error.getMessage().contains("scale span exceeds the supported 10000 decimal places"));
    }

    @Test
    void ytmBracketRecoversYieldNearAcceptedLowerBoundary() {
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(2024, 1, 1), BigDecimal.ONE, 1.0));
        double expectedYield = -0.9999999995;
        double target = engine.calculateDirtyPrice(flows, expectedYield, PaymentFrequency.ANNUAL).doubleValue();

        assertEquals(expectedYield,
                engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL), 1e-9);
        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(flows, -1.0, PaymentFrequency.ANNUAL));
    }

    @Test
    void ytmDynamicallyBracketsYieldAboveFormerSearchCap() {
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(2024, 1, 1), BigDecimal.ONE, 1.0));
        double expectedYield = 2_000_000.0;
        double target = 1.0 / (1.0 + expectedYield);

        assertEquals(expectedYield,
                engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL), 0.001);
    }

    @Test
    void ytmFindsTinyCashFlowRootDespiteUnderflowAtInitialBracketEndpoint() {
        BigDecimal amount = new BigDecimal("1E-903");
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(3023, 1, 1), amount, 1000.0));
        double target = amount.multiply(BigDecimal.valueOf(8).pow(1000)).doubleValue();

        assertEquals(-0.875,
                engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL), 1e-9);
    }

    @Test
    void ytmRejectsTargetsAtOrBelowPositiveSettlementDateCashFlowFloor() {
        List<CashFlow> flows = List.of(
                new CashFlow(LocalDate.of(2024, 1, 1), new BigDecimal("100"), 0.0),
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("10"), 1.0));

        for (double target : new double[] {100.0, Math.nextDown(100.0), 99.0}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL));
            assertTrue(error.getMessage().contains("settlement-date cash-flow floor"));
        }
    }

    @Test
    void ytmAcceptsTargetJustAboveSettlementDateFloorWithinPriceTolerance() {
        List<CashFlow> flows = List.of(
                new CashFlow(LocalDate.of(2024, 1, 1), new BigDecimal("100"), 0.0),
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("10"), 1.0));
        double target = Math.nextUp(100.0);

        double yield = engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL);
        BigDecimal certifiedPrice = engine.calculateDirtyPrice(flows, yield, PaymentFrequency.ANNUAL);
        BigDecimal tolerance = BigDecimal.valueOf(target * 1e-10);

        assertTrue(Double.isFinite(yield) && yield > -1.0);
        assertTrue(certifiedPrice.subtract(BigDecimal.valueOf(target)).abs().compareTo(tolerance) <= 0);
    }

    @Test
    void ytmStillSolvesForTargetAboveSettlementDateFloorOutsideToleranceBand() {
        List<CashFlow> flows = List.of(
                new CashFlow(LocalDate.of(2024, 1, 1), new BigDecimal("100"), 0.0),
                new CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("10"), 1.0));
        double target = 100.01;

        double yield = engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL);
        BigDecimal certifiedPrice = engine.calculateDirtyPrice(flows, yield, PaymentFrequency.ANNUAL);

        assertEquals(999.0, yield, 0.001);
        assertTrue(certifiedPrice.subtract(BigDecimal.valueOf(target)).abs()
                .compareTo(new BigDecimal("0.00000001")) <= 0);
    }

    @Test
    void ytmRejectsUnattainableTargetBetweenAdjacentRepresentableYieldBounds() {
        List<CashFlow> flows = List.of(new CashFlow(
                LocalDate.of(2024, 1, 1), BigDecimal.ONE, 1.0));
        double target = 7.5e15;

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.calculateYTM(flows, target, PaymentFrequency.ANNUAL));

        assertTrue(error.getMessage().contains("adjacent representable yields"));
    }

    private BigDecimal independentPrice(List<CashFlow> flows, double yield, int periodsPerYear) {
        BigDecimal price = BigDecimal.ZERO;
        for (CashFlow flow : flows) {
            if (flow.yearFraction() >= 0.0) {
                double denominator = Math.pow(
                        1.0 + yield / periodsPerYear,
                        periodsPerYear * flow.yearFraction());
                price = price.add(flow.amount().divide(BigDecimal.valueOf(denominator), 24,
                        java.math.RoundingMode.HALF_EVEN));
            }
        }
        return price.setScale(6, java.math.RoundingMode.HALF_EVEN);
    }

    @Test
    void testMonotonicityInvariant() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(1000.0),
                BigDecimal.valueOf(0.06),
                LocalDate.of(2023, 1, 1),
                LocalDate.of(2033, 1, 1),
                LocalDate.of(2023, 1, 1),
                PaymentFrequency.SEMI_ANNUAL,
                DayCountConvention.ACT_365
        );

        List<CashFlow> flows = engine.generateCashFlows(bond);
        double priceLowYield = engine.calculateDirtyPrice(flows, 0.04, bond.frequency()).doubleValue();
        double priceHighYield = engine.calculateDirtyPrice(flows, 0.07, bond.frequency()).doubleValue();

        assertTrue(priceLowYield > priceHighYield, "Higher yields must result in lower bond prices");
    }

    @Test
    void includesPrincipalAndFinalStubForIrregularMaturity() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(1000), BigDecimal.valueOf(0.06),
                LocalDate.of(2023, 1, 31), LocalDate.of(2024, 8, 15),
                LocalDate.of(2023, 1, 31), PaymentFrequency.SEMI_ANNUAL,
                DayCountConvention.ACT_365);

        List<CashFlow> flows = engine.generateCashFlows(bond);

        assertEquals(List.of(
                LocalDate.of(2023, 7, 31),
                LocalDate.of(2024, 1, 31),
                LocalDate.of(2024, 7, 31),
                LocalDate.of(2024, 8, 15)),
                flows.stream().map(CashFlow::paymentDate).toList());
        assertEquals(1000.0 + 60.0 * 15.0 / 365.0,
                flows.get(flows.size() - 1).amount().doubleValue(), 1e-8,
                "Final cash flow must contain principal plus the final stub coupon");
    }

    @Test
    void preservesEndOfMonthCouponSchedule() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 31), LocalDate.of(2024, 1, 31),
                LocalDate.of(2023, 1, 31), PaymentFrequency.QUARTERLY,
                DayCountConvention.THIRTY_360);

        assertEquals(List.of(
                LocalDate.of(2023, 4, 30),
                LocalDate.of(2023, 7, 31),
                LocalDate.of(2023, 10, 31),
                LocalDate.of(2024, 1, 31)),
                engine.generateCashFlows(bond).stream().map(CashFlow::paymentDate).toList());
    }

    @Test
    void schedulesAtMaximumSupportedTermForEveryFrequency() {
        for (PaymentFrequency frequency : PaymentFrequency.values()) {
            BondInput bond = new BondInput(
                    new BigDecimal("100"), BigDecimal.ZERO,
                    LocalDate.of(2000, 1, 1), LocalDate.of(2300, 1, 1),
                    LocalDate.of(2000, 1, 1), frequency, DayCountConvention.ACT_365);

            assertEquals(300 * frequency.frequency, engine.generateCashFlows(bond).size(),
                    frequency + " schedule at the 300-year limit");
        }
    }

    @Test
    void rejectsBondTermsBeyondMaximumBeforeGeneratingCashFlows() {
        BondInput beyondLimit = new BondInput(
                new BigDecimal("100"), BigDecimal.ZERO,
                LocalDate.of(2000, 1, 1), LocalDate.of(2300, 1, 2),
                LocalDate.of(2000, 1, 1), PaymentFrequency.QUARTERLY, DayCountConvention.ACT_365);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.generateCashFlows(beyondLimit));

        assertTrue(error.getMessage().contains("supported maximum of 300 years"));
    }

    @Test
    void rejectsExtremelyDistantValidLocalDateRange() {
        BondInput distant = new BondInput(
                new BigDecimal("100"), BigDecimal.ZERO,
                LocalDate.MIN, LocalDate.MAX, LocalDate.MIN,
                PaymentFrequency.QUARTERLY, DayCountConvention.ACT_365);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.generateCashFlows(distant));

        assertTrue(error.getMessage().contains("supported maximum of 300 years"));
    }

    @Test
    void shortAndLongNormalSchedulesRemainSupportedAtEveryFrequency() {
        for (PaymentFrequency frequency : PaymentFrequency.values()) {
            for (int termYears : new int[] {1, 30}) {
                LocalDate issueDate = LocalDate.of(2000, 1, 1);
                BondInput bond = new BondInput(
                        new BigDecimal("100"), BigDecimal.ZERO,
                        issueDate, issueDate.plusYears(termYears), issueDate,
                        frequency, DayCountConvention.ACT_365);

                assertEquals(termYears * frequency.frequency, engine.generateCashFlows(bond).size(),
                        frequency + " schedule for " + termYears + " years");
            }
        }
    }

    @Test
    void actualActualSplitsLeapAndNonLeapYears() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.ACT_ACT);

        double fraction = strategy.calculateYearFraction(
                LocalDate.of(2019, 7, 1), LocalDate.of(2020, 7, 1));

        assertEquals(184.0 / 365.0 + 182.0 / 366.0, fraction, 1e-12);
    }

    @Test
    void actual365UsesFixed365DayBasisAtBoundaries() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.ACT_365);

        assertEquals(0.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 1)), 1e-12);
        assertEquals(1.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1)), 1e-12);
        assertEquals(366.0 / 365.0, strategy.calculateYearFraction(
                LocalDate.of(2020, 1, 1), LocalDate.of(2021, 1, 1)), 1e-12);
    }

    @Test
    void actualActualUsesLeapAndNonLeapYearDenominators() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.ACT_ACT);

        assertEquals(1.0 / 366.0, strategy.calculateYearFraction(
                LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 2)), 1e-12);
        assertEquals(1.0 / 365.0, strategy.calculateYearFraction(
                LocalDate.of(2021, 1, 1), LocalDate.of(2021, 1, 2)), 1e-12);
    }

    @Test
    void actualActualSupportsFinalCalendarYearWithoutConstructingNextYear() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.ACT_ACT);

        assertEquals(1.0 / 365.0, strategy.calculateYearFraction(
                LocalDate.of(999_999_999, 1, 1), LocalDate.of(999_999_999, 1, 2)), 1e-12);
    }

    @Test
    void generatesShortActActBondAtMaximumCalendarYear() {
        BondInput bond = new BondInput(
                new BigDecimal("100"), BigDecimal.ZERO,
                LocalDate.of(999_999_999, 1, 1), LocalDate.of(999_999_999, 1, 2),
                LocalDate.of(999_999_999, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_ACT);

        assertEquals(new BigDecimal("100.000000"), engine.calculateDirtyPrice(
                engine.generateCashFlows(bond), 0.0, bond.frequency()));
    }

    @Test
    void thirty360UsesUsMonthEndRules() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.THIRTY_360);

        assertEquals(31.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 31), LocalDate.of(2023, 3, 1)), 1e-12);
        assertEquals(30.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 31)), 1e-12);
        assertEquals(28.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 31), LocalDate.of(2023, 2, 28)), 1e-12);
    }

    @Test
    void thirty360FebruaryAndDay31AdjustmentsMatchIndependentUsNasdFractions() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.THIRTY_360);

        // February month-end start becomes day 30; end day 31 then becomes day 30.
        assertEquals(30.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 31)), 1e-12);
        assertEquals(30.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 31)), 1e-12);

        // A February month-end start to a mid-March date counts 15 conventional days.
        assertEquals(15.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 15)), 1e-12);

        // When both endpoints are February month ends, both are adjusted to day 30.
        assertEquals(360.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 2, 28), LocalDate.of(2024, 2, 29)), 1e-12);

        // A day-31 start and day-31 end are both adjusted to day 30.
        assertEquals(60.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 31), LocalDate.of(2023, 3, 31)), 1e-12);
        assertEquals(30.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 4, 30), LocalDate.of(2023, 5, 31)), 1e-12);

        // Ordinary dates retain the unadjusted 30/360 day difference.
        assertEquals(30.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 15), LocalDate.of(2023, 2, 15)), 1e-12);
        assertEquals(76.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 15), LocalDate.of(2023, 3, 31)), 1e-12);
    }

    @Test
    void zeroCouponPriceAndYtmRoundTripSupportsHighYield() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        BigDecimal price = engine.calculateDirtyPrice(flows, 1.5, bond.frequency());
        assertEquals(40.0, price.doubleValue(), 1e-6);
        assertEquals(1.5, engine.calculateYTM(flows, price.doubleValue(), bond.frequency()), 1e-8);
    }

    @Test
    void ytmSupportsNegativeYieldAndPriceMonotonicity() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        BigDecimal premiumPrice = engine.calculateDirtyPrice(flows, -0.1, bond.frequency());
        assertEquals(-0.1, engine.calculateYTM(flows, premiumPrice.doubleValue(), bond.frequency()), 1e-8);
    }

    @Test
    void rejectsInvalidBondAndYieldInputs() {
        assertThrows(IllegalArgumentException.class, () -> new BondInput(
                BigDecimal.ZERO, BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365));
        assertThrows(IllegalArgumentException.class, () -> new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(1.01),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365));

        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);
        List<CashFlow> flows = engine.generateCashFlows(bond);
        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(flows, -1.0, bond.frequency()));
        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateDirtyPrice(flows, Double.NaN, bond.frequency()));
        assertThrows(IllegalArgumentException.class,
                () -> engine.calculateYTM(flows, 1e20, bond.frequency()));
    }

    @Test
    void accruedInterestIsZeroOnCouponDateAndCleanPlusAccruedEqualsDirty() {
        BondInput onCouponDate = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.06),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 7, 1), PaymentFrequency.SEMI_ANNUAL,
                DayCountConvention.ACT_365);
        assertEquals(BigDecimal.ZERO.setScale(6), engine.calculateAccruedInterest(onCouponDate));

        BondInput betweenCoupons = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.06),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 4, 1), PaymentFrequency.SEMI_ANNUAL,
                DayCountConvention.ACT_365);
        BigDecimal dirty = engine.calculateDirtyPrice(
                engine.generateCashFlows(betweenCoupons), 0.06, betweenCoupons.frequency());
        BigDecimal accrued = engine.calculateAccruedInterest(betweenCoupons);
        BigDecimal clean = engine.calculateCleanPrice(betweenCoupons, 0.06);

        assertTrue(accrued.signum() > 0);
        assertEquals(dirty, clean.add(accrued).setScale(6));
    }

    @Test
    void supportsEveryPaymentFrequencyAndProducesDeterministicResults() {
        BondInput base = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);

        assertEquals(1, engine.generateCashFlows(base).size());
        BondInput semiAnnual = new BondInput(base.faceValue(), base.couponRate(), base.issueDate(),
                base.maturityDate(), base.settlementDate(), PaymentFrequency.SEMI_ANNUAL,
                base.dayCountConvention());
        BondInput quarterly = new BondInput(base.faceValue(), base.couponRate(), base.issueDate(),
                base.maturityDate(), base.settlementDate(), PaymentFrequency.QUARTERLY,
                base.dayCountConvention());
        assertEquals(2, engine.generateCashFlows(semiAnnual).size());
        assertEquals(4, engine.generateCashFlows(quarterly).size());

        BigDecimal first = engine.calculateDirtyPrice(
                engine.generateCashFlows(quarterly), 0.04, quarterly.frequency());
        BigDecimal second = engine.calculateDirtyPrice(
                engine.generateCashFlows(quarterly), 0.04, quarterly.frequency());
        assertEquals(first, second);
    }

    @Test
    void premiumAndDiscountPricesFollowYieldDirection() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.06),
                LocalDate.of(2023, 1, 1), LocalDate.of(2028, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.THIRTY_360);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        assertTrue(engine.calculateDirtyPrice(flows, 0.04, bond.frequency()).compareTo(BigDecimal.valueOf(100)) > 0);
        assertTrue(engine.calculateDirtyPrice(flows, 0.08, bond.frequency()).compareTo(BigDecimal.valueOf(100)) < 0);
    }

    @Test
    void rejectsNullAndInvalidDateRelationships() {
        assertThrows(IllegalArgumentException.class, () -> new BondInput(
                null, BigDecimal.ZERO, LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL, DayCountConvention.ACT_365));
        assertThrows(IllegalArgumentException.class, () -> new BondInput(
                BigDecimal.ONE, BigDecimal.ZERO, LocalDate.of(2024, 1, 1), LocalDate.of(2023, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL, DayCountConvention.ACT_365));
        assertThrows(IllegalArgumentException.class, () -> new BondInput(
                BigDecimal.ONE, BigDecimal.ZERO, LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2022, 12, 31), PaymentFrequency.ANNUAL, DayCountConvention.ACT_365));
    }

    @Test
    void settlementAtMaturityIncludesFinalCashFlowAndHasNoAccruedInterest() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2024, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.THIRTY_360);

        assertEquals(105.0, engine.calculateDirtyPrice(
                engine.generateCashFlows(bond), 0.05, bond.frequency()).doubleValue(), 1e-6);
        assertEquals(BigDecimal.ZERO.setScale(6), engine.calculateAccruedInterest(bond));
    }

    @Test
    void supportsVeryShortBondMaturity() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 2),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);

        List<CashFlow> flows = engine.generateCashFlows(bond);

        assertEquals(1, flows.size());
        assertEquals(100.0 + 5.0 / 365.0, flows.get(0).amount().doubleValue(), 1e-12);
    }

    @Test
    void supportsLargeFaceValue() {
        BondInput bond = new BondInput(
                new BigDecimal("1000000000"), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2028, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.THIRTY_360);

        assertEquals(1_000_000_000.0, engine.calculateDirtyPrice(
                engine.generateCashFlows(bond), 0.05, bond.frequency()).doubleValue(), 1e-4);
    }

    @Test
    void supportsLongMaturity() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.valueOf(0.05),
                LocalDate.of(2023, 1, 1), LocalDate.of(2123, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.THIRTY_360);

        List<CashFlow> flows = engine.generateCashFlows(bond);

        assertEquals(100, flows.size());
        assertEquals(100.0, engine.calculateDirtyPrice(flows, 0.05, bond.frequency()).doubleValue(), 1e-4);
    }
}
