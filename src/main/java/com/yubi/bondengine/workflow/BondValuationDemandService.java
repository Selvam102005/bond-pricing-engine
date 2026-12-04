package com.yubi.bondengine.workflow;

import com.yubi.bondengine.demand.DemandCalculator;
import com.yubi.bondengine.demand.DemandInput;
import com.yubi.bondengine.demand.DemandOutput;
import com.yubi.bondengine.engine.BondPricingEngine;
import com.yubi.bondengine.model.BondModels.CashFlow;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/** Coordinates existing valuation and demand calculations without reimplementing either formula. */
@Service
public class BondValuationDemandService {

    private final BondPricingEngine pricingEngine;
    private final DemandCalculator demandCalculator;

    public BondValuationDemandService(
            BondPricingEngine pricingEngine,
            DemandCalculator demandCalculator) {
        this.pricingEngine = pricingEngine;
        this.demandCalculator = demandCalculator;
    }

    public ValuationDemandOutput calculate(ValuationDemandInput input) {
        List<CashFlow> flows = pricingEngine.generateCashFlows(input.bond());
        BigDecimal dirtyPrice = pricingEngine.calculateDirtyPrice(
                flows, input.marketYield(), input.bond().frequency());
        BigDecimal cleanPrice = pricingEngine.calculateCleanPrice(input.bond(), input.marketYield());
        BigDecimal accruedInterest = pricingEngine.calculateAccruedInterest(input.bond());

        // Clean price is used here because it excludes accrued interest. This
        // is a workflow modelling assumption, not a universal market rule.
        DemandOutput demand = demandCalculator.calculate(new DemandInput(
                input.referenceDemand(),
                input.referencePrice(),
                cleanPrice,
                input.elasticity()));

        return new ValuationDemandOutput(
                dirtyPrice,
                cleanPrice,
                accruedInterest,
                input.marketYield(),
                demand.referenceDemand(),
                demand.referencePrice(),
                demand.currentPrice(),
                demand.elasticity(),
                demand.estimatedDemand());
    }
}
