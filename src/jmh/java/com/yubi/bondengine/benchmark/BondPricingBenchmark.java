package com.yubi.bondengine.benchmark;

import com.yubi.bondengine.demand.DemandCalculator;
import com.yubi.bondengine.demand.DemandInput;
import com.yubi.bondengine.demand.DemandOutput;
import com.yubi.bondengine.engine.BondPricingEngine;
import com.yubi.bondengine.model.BondModels.BondInput;
import com.yubi.bondengine.model.BondModels.CashFlow;
import com.yubi.bondengine.model.BondModels.DayCountConvention;
import com.yubi.bondengine.model.BondModels.PaymentFrequency;
import com.yubi.bondengine.workflow.BondValuationDemandService;
import com.yubi.bondengine.workflow.ValuationDemandInput;
import com.yubi.bondengine.workflow.ValuationDemandOutput;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Microbenchmarks for the existing pricing and demand services.
 * Setup is performed once per trial and is not part of the measured methods.
 */
@BenchmarkMode({Mode.AverageTime, Mode.Throughput})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 2, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2)
@State(Scope.Benchmark)
public class BondPricingBenchmark {

    private static final LocalDate ISSUE_DATE = LocalDate.of(2025, 1, 31);
    private static final BigDecimal COUPON_RATE = new BigDecimal("0.05");
    private static final BigDecimal FACE_VALUE = new BigDecimal("1000000");
    private static final double MARKET_YIELD = 0.05;

    @Param({"SHORT", "MEDIUM", "LONG"})
    private String maturityScenario;

    @Param({"ANNUAL", "SEMI_ANNUAL", "QUARTERLY"})
    private String frequencyName;

    private BondPricingEngine pricingEngine;
    private DemandCalculator demandCalculator;
    private BondValuationDemandService valuationDemandService;
    private BondInput bond;
    private List<CashFlow> cashFlows;
    private double targetDirtyPrice;
    private DemandInput demandInput;
    private ValuationDemandInput valuationDemandInput;

    @Setup(Level.Trial)
    public void setUp() {
        pricingEngine = new BondPricingEngine();
        demandCalculator = new DemandCalculator();
        valuationDemandService = new BondValuationDemandService(pricingEngine, demandCalculator);

        LocalDate maturityDate = switch (maturityScenario) {
            case "SHORT" -> ISSUE_DATE.plusYears(1);
            case "MEDIUM" -> ISSUE_DATE.plusYears(10);
            case "LONG" -> ISSUE_DATE.plusYears(30);
            default -> throw new IllegalArgumentException("Unknown maturity scenario: " + maturityScenario);
        };
        PaymentFrequency frequency = PaymentFrequency.valueOf(frequencyName);
        bond = new BondInput(
                FACE_VALUE,
                COUPON_RATE,
                ISSUE_DATE,
                maturityDate,
                ISSUE_DATE,
                frequency,
                DayCountConvention.ACT_365);
        cashFlows = pricingEngine.generateCashFlows(bond);
        targetDirtyPrice = pricingEngine.calculateDirtyPrice(cashFlows, MARKET_YIELD, frequency).doubleValue();
        demandInput = new DemandInput(
                new BigDecimal("100000"),
                new BigDecimal("100"),
                new BigDecimal("98"),
                BigDecimal.ONE);
        valuationDemandInput = new ValuationDemandInput(
                bond,
                MARKET_YIELD,
                new BigDecimal("100000"),
                new BigDecimal("100"),
                BigDecimal.ONE);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        pricingEngine = null;
        demandCalculator = null;
        valuationDemandService = null;
        bond = null;
        cashFlows = null;
        demandInput = null;
        valuationDemandInput = null;
    }

    @Benchmark
    public BigDecimal bondPrice() {
        return pricingEngine.calculateDirtyPrice(cashFlows, MARKET_YIELD, bond.frequency());
    }

    @Benchmark
    public double ytm() {
        return pricingEngine.calculateYTM(cashFlows, targetDirtyPrice, bond.frequency());
    }

    @Benchmark
    public ValuationDemandOutput completeValuation() {
        return valuationDemandService.calculate(valuationDemandInput);
    }

    @Benchmark
    public DemandOutput demand() {
        return demandCalculator.calculate(demandInput);
    }
}
