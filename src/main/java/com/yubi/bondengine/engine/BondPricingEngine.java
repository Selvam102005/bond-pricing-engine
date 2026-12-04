package com.yubi.bondengine.engine;

import com.yubi.bondengine.convention.DayCountStrategy;
import com.yubi.bondengine.model.BondModels.*;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

@Service
public class BondPricingEngine {

    private static final int PRICE_SCALE = 6;
    private static final int INTERMEDIATE_SCALE = 24;
    private static final MathContext CALCULATION_CONTEXT = new MathContext(20, RoundingMode.HALF_EVEN);

    public List<CashFlow> generateCashFlows(BondInput bond) {
        List<CashFlow> flows = new ArrayList<>();
        DayCountStrategy strategy = DayCountStrategy.getStrategy(bond.dayCountConvention());

        int monthsStep = 12 / bond.frequency().frequency;
        BigDecimal couponPayment = bond.faceValue()
                .multiply(bond.couponRate())
                .divide(BigDecimal.valueOf(bond.frequency().frequency), 8, RoundingMode.HALF_EVEN);

        LocalDate previousCouponDate = bond.issueDate();
        LocalDate current = addCouponMonths(bond.issueDate(), monthsStep, isEndOfMonth(bond.issueDate()));
        while (current.isBefore(bond.maturityDate())) {
            flows.add(new CashFlow(
                    current,
                    couponPayment,
                    strategy.calculateYearFraction(bond.settlementDate(), current)));
            previousCouponDate = current;
            current = addCouponMonths(current, monthsStep, isEndOfMonth(bond.issueDate()));
        }

        BigDecimal finalCoupon = current.isEqual(bond.maturityDate())
                ? couponPayment
                : bond.faceValue()
                        .multiply(bond.couponRate())
                        .multiply(BigDecimal.valueOf(
                                strategy.calculateYearFraction(previousCouponDate, bond.maturityDate())));
        flows.add(new CashFlow(
                bond.maturityDate(),
                finalCoupon.add(bond.faceValue()),
                strategy.calculateYearFraction(bond.settlementDate(), bond.maturityDate())));
        return flows;
    }

    private LocalDate addCouponMonths(LocalDate date, int months, boolean preserveEndOfMonth) {
        LocalDate next = date.plusMonths(months);
        if (preserveEndOfMonth) {
            YearMonth yearMonth = YearMonth.from(next);
            return yearMonth.atEndOfMonth();
        }
        return next;
    }

    private boolean isEndOfMonth(LocalDate date) {
        return date.getDayOfMonth() == date.lengthOfMonth();
    }

    public BigDecimal calculateDirtyPrice(List<CashFlow> flows, double yield) {
        validateYield(yield);
        return presentValue(flows, yield).setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
    }

    /**
     * Coupon payments on the settlement date are included in dirty price.
     * Accrued interest is zero on a coupon date and is prorated between the
     * surrounding coupon dates using the bond's selected day-count convention.
     */
    public BigDecimal calculateAccruedInterest(BondInput bond) {
        DayCountStrategy strategy = DayCountStrategy.getStrategy(bond.dayCountConvention());
        List<CashFlow> flows = generateCashFlows(bond);
        CashFlow nextCoupon = flows.stream()
                .filter(flow -> !flow.paymentDate().isBefore(bond.settlementDate()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No coupon follows settlementDate"));

        if (nextCoupon.paymentDate().isEqual(bond.settlementDate())) {
            return BigDecimal.ZERO.setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
        }

        LocalDate previousCouponDate = bond.issueDate();
        for (CashFlow flow : flows) {
            if (flow.paymentDate().isBefore(nextCoupon.paymentDate())) {
                previousCouponDate = flow.paymentDate();
            } else {
                break;
            }
        }

        double periodFraction = strategy.calculateYearFraction(previousCouponDate, nextCoupon.paymentDate());
        double elapsedFraction = strategy.calculateYearFraction(previousCouponDate, bond.settlementDate());
        BigDecimal couponAmount = nextCoupon.paymentDate().isEqual(bond.maturityDate())
                ? nextCoupon.amount().subtract(bond.faceValue())
                : nextCoupon.amount();
        BigDecimal accrued = couponAmount.multiply(BigDecimal.valueOf(elapsedFraction / periodFraction));
        return accrued.setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
    }

    public BigDecimal calculateCleanPrice(BondInput bond, double yield) {
        BigDecimal dirtyPrice = calculateDirtyPrice(generateCashFlows(bond), yield);
        return dirtyPrice.subtract(calculateAccruedInterest(bond))
                .setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
    }

    /**
     * Newton-Raphson solver with Bisection Fallback for Yield To Maturity (YTM)
     */
    public double calculateYTM(List<CashFlow> flows, double targetDirtyPrice) {
        if (!Double.isFinite(targetDirtyPrice) || targetDirtyPrice <= 0) {
            throw new IllegalArgumentException("targetPrice must be finite and greater than zero");
        }
        if (flows == null || flows.stream().anyMatch(flow -> flow == null)
                || flows.stream().noneMatch(flow -> flow.yearFraction() >= 0)) {
            throw new IllegalArgumentException("At least one future cash flow is required");
        }

        final double tolerance = Math.max(1e-9, targetDirtyPrice * 1e-10);
        final double lowLimit = -0.999999999;
        double low = lowLimit;
        double high = 0.05;
        double lowPrice = priceAtYield(flows, low);
        if (!Double.isFinite(lowPrice) || lowPrice < targetDirtyPrice) {
            throw new IllegalArgumentException("targetPrice is outside the solvable YTM range");
        }

        double highPrice = priceAtYield(flows, high);
        while (highPrice > targetDirtyPrice && high < 1_000_000.0) {
            high = high * 2.0 + 0.05;
            highPrice = priceAtYield(flows, high);
        }
        if (!Double.isFinite(highPrice) || highPrice > targetDirtyPrice) {
            throw new IllegalArgumentException("targetPrice is outside the solvable YTM range");
        }

        double y = Math.max(low, Math.min(high, 0.05));
        for (int i = 0; i < 100; i++) {
            double price = priceAtYield(flows, y);
            double difference = price - targetDirtyPrice;
            if (Math.abs(difference) <= tolerance) {
                return y;
            }

            if (difference > 0) {
                low = y;
            } else {
                high = y;
            }

            double derivative = derivativeAtYield(flows, y);
            double newton = y - difference / derivative;
            y = Double.isFinite(newton) && newton > low && newton < high
                    ? newton
                    : low + (high - low) / 2.0;
        }

        double result = low + (high - low) / 2.0;
        if (Math.abs(priceAtYield(flows, result) - targetDirtyPrice) <= tolerance * 10) {
            return result;
        }
        throw new IllegalArgumentException("YTM solver did not converge");
    }

    private BigDecimal presentValue(List<CashFlow> flows, double yield) {
        if (flows == null || flows.isEmpty()) {
            throw new IllegalArgumentException("At least one cash flow is required");
        }
        BigDecimal pv = BigDecimal.ZERO;
        for (CashFlow flow : flows) {
            if (flow == null || flow.amount() == null || !Double.isFinite(flow.yearFraction())) {
                throw new IllegalArgumentException("Cash flows must contain finite values");
            }
            if (flow.yearFraction() >= 0) {
                double discountValue = Math.pow(1 + yield, flow.yearFraction());
                if (!Double.isFinite(discountValue) || discountValue <= 0) {
                    throw new IllegalArgumentException("Discount factor must be finite and positive");
                }
                BigDecimal discount = BigDecimal.valueOf(discountValue);
                pv = pv.add(flow.amount().divide(discount, INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN),
                        CALCULATION_CONTEXT);
            }
        }
        return pv;
    }

    private double priceAtYield(List<CashFlow> flows, double yield) {
        return presentValue(flows, yield).doubleValue();
    }

    private double derivativeAtYield(List<CashFlow> flows, double yield) {
        double derivative = 0.0;
        for (CashFlow flow : flows) {
            if (flow.yearFraction() >= 0) {
                double discount = Math.pow(1 + yield, flow.yearFraction());
                derivative -= flow.yearFraction() * flow.amount().doubleValue()
                        / (discount * (1 + yield));
            }
        }
        return derivative;
    }

    private void validateYield(double yield) {
        if (!Double.isFinite(yield) || yield <= -1.0) {
            throw new IllegalArgumentException("yield must be finite and greater than -1");
        }
    }
}
