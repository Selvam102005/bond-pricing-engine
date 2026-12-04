package com.yubi.bondengine.controller;

import com.yubi.bondengine.engine.BondPricingEngine;
import com.yubi.bondengine.demand.DemandCalculator;
import com.yubi.bondengine.demand.DemandInput;
import com.yubi.bondengine.demand.DemandOutput;
import com.yubi.bondengine.model.BondModels.*;
import com.yubi.bondengine.workflow.BondValuationDemandService;
import com.yubi.bondengine.workflow.ValuationDemandInput;
import com.yubi.bondengine.workflow.ValuationDemandOutput;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MissingServletRequestParameterException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/api/v1/bonds")
public class BondPricingController {

    private final BondPricingEngine engine;
    private final DemandCalculator demandCalculator;
    private final BondValuationDemandService valuationDemandService;

    public BondPricingController(
            BondPricingEngine engine,
            DemandCalculator demandCalculator,
            BondValuationDemandService valuationDemandService) {
        this.engine = engine;
        this.demandCalculator = demandCalculator;
        this.valuationDemandService = valuationDemandService;
    }

    @PostMapping("/price")
    public ResponseEntity<BigDecimal> calculatePrice(
            @RequestBody BondInput bond,
            @RequestParam double yield) {
        if (bond == null) {
            throw new IllegalArgumentException("Bond request body is required");
        }
        List<CashFlow> flows = engine.generateCashFlows(bond);
        BigDecimal dirtyPrice = engine.calculateDirtyPrice(flows, yield, bond.frequency());
        return ResponseEntity.ok(dirtyPrice);
    }

    @PostMapping("/ytm")
    public ResponseEntity<Double> calculateYTM(
            @RequestBody BondInput bond,
            @RequestParam double targetPrice) {
        if (bond == null) {
            throw new IllegalArgumentException("Bond request body is required");
        }
        List<CashFlow> flows = engine.generateCashFlows(bond);
        double ytm = engine.calculateYTM(flows, targetPrice, bond.frequency());
        return ResponseEntity.ok(ytm);
    }

    @PostMapping("/valuation")
    public ResponseEntity<PricingOutput> calculateValuation(
            @RequestBody BondInput bond,
            @RequestParam double marketYield) {
        if (bond == null) {
            throw new IllegalArgumentException("Bond request body is required");
        }

        List<CashFlow> flows = engine.generateCashFlows(bond);
        BigDecimal dirtyPrice = engine.calculateDirtyPrice(flows, marketYield, bond.frequency());
        BigDecimal cleanPrice = engine.calculateCleanPrice(bond, marketYield);
        BigDecimal accruedInterest = engine.calculateAccruedInterest(bond);

        return ResponseEntity.ok(new PricingOutput(
                dirtyPrice,
                cleanPrice,
                accruedInterest,
                marketYield));
    }

    @PostMapping("/demand")
    public ResponseEntity<DemandOutput> calculateDemand(@RequestBody DemandInput demandInput) {
        if (demandInput == null) {
            throw new IllegalArgumentException("Demand request body is required");
        }
        return ResponseEntity.ok(demandCalculator.calculate(demandInput));
    }

    @PostMapping("/valuation-demand")
    public ResponseEntity<ValuationDemandOutput> calculateValuationDemand(
            @RequestBody ValuationDemandInput input) {
        if (input == null) {
            throw new IllegalArgumentException("Valuation-demand request body is required");
        }
        return ResponseEntity.ok(valuationDemandService.calculate(input));
    }

    @ExceptionHandler({
            IllegalArgumentException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<Map<String, String>> handleInvalidRequest(Exception exception) {
        String message = exception.getMessage() == null ? "Invalid request" : exception.getMessage();
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}
