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
        BigDecimal dirtyPrice = engine.calculateDirtyPrice(flows, 0.05);

        assertEquals(100.0, dirtyPrice.doubleValue(), 1e-4, "Price at coupon yield must be PAR!");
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
        double priceLowYield = engine.calculateDirtyPrice(flows, 0.04).doubleValue();
        double priceHighYield = engine.calculateDirtyPrice(flows, 0.07).doubleValue();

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
    void thirty360UsesUsMonthEndRules() {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(DayCountConvention.THIRTY_360);

        assertEquals(31.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 31), LocalDate.of(2023, 3, 1)), 1e-12);
        assertEquals(33.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 31)), 1e-12);
        assertEquals(28.0 / 360.0, strategy.calculateYearFraction(
                LocalDate.of(2023, 1, 31), LocalDate.of(2023, 2, 28)), 1e-12);
    }

    @Test
    void zeroCouponPriceAndYtmRoundTripSupportsHighYield() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        BigDecimal price = engine.calculateDirtyPrice(flows, 1.5);
        assertEquals(40.0, price.doubleValue(), 1e-6);
        assertEquals(1.5, engine.calculateYTM(flows, price.doubleValue()), 1e-8);
    }

    @Test
    void ytmSupportsNegativeYieldAndPriceMonotonicity() {
        BondInput bond = new BondInput(
                BigDecimal.valueOf(100), BigDecimal.ZERO,
                LocalDate.of(2023, 1, 1), LocalDate.of(2024, 1, 1),
                LocalDate.of(2023, 1, 1), PaymentFrequency.ANNUAL,
                DayCountConvention.ACT_365);
        List<CashFlow> flows = engine.generateCashFlows(bond);

        BigDecimal premiumPrice = engine.calculateDirtyPrice(flows, -0.1);
        assertEquals(-0.1, engine.calculateYTM(flows, premiumPrice.doubleValue()), 1e-8);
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
        assertThrows(IllegalArgumentException.class, () -> engine.calculateDirtyPrice(flows, -1.0));
        assertThrows(IllegalArgumentException.class, () -> engine.calculateDirtyPrice(flows, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> engine.calculateYTM(flows, 1e20));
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
                engine.generateCashFlows(betweenCoupons), 0.06);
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

        BigDecimal first = engine.calculateDirtyPrice(engine.generateCashFlows(quarterly), 0.04);
        BigDecimal second = engine.calculateDirtyPrice(engine.generateCashFlows(quarterly), 0.04);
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

        assertTrue(engine.calculateDirtyPrice(flows, 0.04).compareTo(BigDecimal.valueOf(100)) > 0);
        assertTrue(engine.calculateDirtyPrice(flows, 0.08).compareTo(BigDecimal.valueOf(100)) < 0);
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
                engine.generateCashFlows(bond), 0.05).doubleValue(), 1e-6);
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
                engine.generateCashFlows(bond), 0.05).doubleValue(), 1e-4);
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
        assertEquals(100.0, engine.calculateDirtyPrice(flows, 0.05).doubleValue(), 1e-4);
    }
}
