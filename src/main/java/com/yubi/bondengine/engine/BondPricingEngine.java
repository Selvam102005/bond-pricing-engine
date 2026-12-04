package com.yubi.bondengine.engine;

import com.yubi.bondengine.convention.DayCountStrategy;
import com.yubi.bondengine.model.BondModels.*;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

@Service
public class BondPricingEngine {

    private static final int PRICE_SCALE = 6;
    private static final int INITIAL_CERTIFICATION_PRECISION = 32;
    private static final int MAX_CERTIFICATION_PRECISION = 512;
    private static final long MAX_SCALE_SPAN = 10_000L;
    private static final int MAX_OUTPUT_MAGNITUDE = 10_000;
    private static final int MAX_OUTPUT_COEFFICIENT_DIGITS = 10_000;
    /** Limits quarterly schedules to approximately 1,200 coupon payments. */
    private static final int MAX_SUPPORTED_BOND_TERM_YEARS = 300;
    private static final MathContext CALCULATION_CONTEXT = new MathContext(20, RoundingMode.HALF_EVEN);

    public List<CashFlow> generateCashFlows(BondInput bond) {
        if (bond == null) {
            throw new IllegalArgumentException("Bond input is required");
        }
        Period term = Period.between(bond.issueDate(), bond.maturityDate());
        if (term.getYears() > MAX_SUPPORTED_BOND_TERM_YEARS
                || (term.getYears() == MAX_SUPPORTED_BOND_TERM_YEARS
                && (term.getMonths() > 0 || term.getDays() > 0))) {
            throw new IllegalArgumentException("Bond term exceeds the supported maximum of "
                    + MAX_SUPPORTED_BOND_TERM_YEARS + " years");
        }

        List<CashFlow> flows = new ArrayList<>();
        DayCountStrategy strategy = DayCountStrategy.getStrategy(bond.dayCountConvention());

        int monthsStep = 12 / bond.frequency().frequency;
        BigDecimal couponPayment = bond.faceValue()
                .multiply(bond.couponRate())
                .divide(BigDecimal.valueOf(bond.frequency().frequency), 8, RoundingMode.HALF_EVEN);

        LocalDate previousCouponDate = bond.issueDate();
        LocalDate current = addCouponMonthsOrNull(
                bond.issueDate(), monthsStep, isEndOfMonth(bond.issueDate()));
        while (current != null && current.isBefore(bond.maturityDate())) {
            flows.add(new CashFlow(
                    current,
                    couponPayment,
                    strategy.calculateYearFraction(bond.settlementDate(), current)));
            previousCouponDate = current;
            current = addCouponMonthsOrNull(current, monthsStep, isEndOfMonth(bond.issueDate()));
        }

        BigDecimal finalCoupon = current != null && current.isEqual(bond.maturityDate())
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

    private LocalDate addCouponMonthsOrNull(LocalDate date, int months, boolean preserveEndOfMonth) {
        try {
            LocalDate next = date.plusMonths(months);
            if (preserveEndOfMonth) {
                YearMonth yearMonth = YearMonth.from(next);
                return yearMonth.atEndOfMonth();
            }
            return next;
        } catch (DateTimeException beyondSupportedCalendar) {
            // No representable scheduled coupon can follow this date; the final
            // maturity payment is handled as an irregular stub.
            return null;
        }
    }

    private boolean isEndOfMonth(LocalDate date) {
        return date.getDayOfMonth() == date.lengthOfMonth();
    }

    public BigDecimal calculateDirtyPrice(List<CashFlow> flows, double yield, PaymentFrequency frequency) {
        int periodsPerYear = periodsPerYear(frequency);
        validateYield(yield);
        return certifiedPresentValue(flows, yield, periodsPerYear, PRICE_SCALE);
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
        BigDecimal dirtyPrice = calculateDirtyPrice(generateCashFlows(bond), yield, bond.frequency());
        return dirtyPrice.subtract(calculateAccruedInterest(bond))
                .setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
    }

    /**
     * Newton-Raphson solver with Bisection Fallback for Yield To Maturity (YTM)
     */
    public double calculateYTM(List<CashFlow> flows, double targetDirtyPrice, PaymentFrequency frequency) {
        int periodsPerYear = periodsPerYear(frequency);
        if (!Double.isFinite(targetDirtyPrice) || targetDirtyPrice <= 0) {
            throw new IllegalArgumentException("targetPrice must be finite and greater than zero");
        }
        if (flows == null || flows.isEmpty()) {
            throw new IllegalArgumentException("At least one future cash flow is required");
        }
        boolean positiveTimeCashFlow = false;
        BigDecimal settlementDateCashFlowFloor = BigDecimal.ZERO;
        for (CashFlow flow : flows) {
            if (flow == null || flow.amount() == null || !Double.isFinite(flow.yearFraction())) {
                throw new IllegalArgumentException("Cash flows must contain finite values");
            }
            if (flow.amount().signum() < 0) {
                throw new IllegalArgumentException("YTM requires non-negative cash flows");
            }
            positiveTimeCashFlow |= flow.yearFraction() > 0 && flow.amount().signum() > 0;
            if (flow.yearFraction() == 0.0 && flow.amount().signum() > 0) {
                settlementDateCashFlowFloor = settlementDateCashFlowFloor.add(flow.amount());
            }
        }
        if (!positiveTimeCashFlow) {
            throw new IllegalArgumentException("YTM requires a positive-time cash flow");
        }

        final BigDecimal target = BigDecimal.valueOf(targetDirtyPrice);
        if (settlementDateCashFlowFloor.signum() > 0
                && target.compareTo(settlementDateCashFlowFloor) <= 0) {
            throw new IllegalArgumentException(
                    "targetPrice must be above settlement-date cash-flow floor for a finite YTM");
        }
        final BigDecimal tolerance = BigDecimal.valueOf(
                Math.max(Double.MIN_VALUE, targetDirtyPrice * 1e-10));
        double low = Math.nextUp(-1.0);
        double high = 0.05;
        DecimalInterval lowPrice = certifiedPresentValueInterval(flows, low, periodsPerYear);
        if (isWithinPriceTolerance(lowPrice, target, tolerance)) return low;
        if (compareCertifiedPriceToTarget(flows, low, periodsPerYear, target, lowPrice) < 0) {
            throw new IllegalArgumentException("targetPrice is outside the solvable YTM range");
        }

        DecimalInterval highPrice = certifiedPresentValueInterval(flows, high, periodsPerYear);
        while (!isWithinPriceTolerance(highPrice, target, tolerance)
                && compareCertifiedPriceToTarget(flows, high, periodsPerYear, target, highPrice) > 0) {
            if (high == Double.MAX_VALUE) {
                throw new IllegalArgumentException("targetPrice is outside the finite YTM range");
            }
            double next = high * 2.0 + 0.05;
            high = Double.isFinite(next) ? next : Double.MAX_VALUE;
            highPrice = certifiedPresentValueInterval(flows, high, periodsPerYear);
        }
        if (isWithinPriceTolerance(highPrice, target, tolerance)) return high;

        double y = Math.max(low, Math.min(high, 0.05));
        for (int i = 0; i < 100; i++) {
            DecimalInterval price = certifiedPresentValueInterval(flows, y, periodsPerYear);
            if (isWithinPriceTolerance(price, target, tolerance)) return y;
            int comparison = compareCertifiedPriceToTarget(flows, y, periodsPerYear, target, price);
            BigDecimal difference = price.lower().add(price.upper()).divide(BigDecimal.valueOf(2)).subtract(target);

            if (comparison > 0) {
                low = y;
            } else {
                high = y;
            }

            if (Math.nextUp(low) >= high) {
                DecimalInterval lowerBoundPrice = certifiedPresentValueInterval(flows, low, periodsPerYear);
                if (isWithinPriceTolerance(lowerBoundPrice, target, tolerance)) return low;
                DecimalInterval upperBoundPrice = certifiedPresentValueInterval(flows, high, periodsPerYear);
                if (isWithinPriceTolerance(upperBoundPrice, target, tolerance)) return high;
                throw new IllegalArgumentException(
                        "YTM cannot meet price tolerance between adjacent representable yields");
            }

            double newton = Double.NaN;
            try {
                BigDecimal derivative = derivativeAtYield(flows, y, periodsPerYear);
                if (derivative.signum() != 0) {
                    double step = difference.divide(derivative, CALCULATION_CONTEXT).doubleValue();
                    newton = y - step;
                }
            } catch (UnrepresentableContributionException ignored) {
                // The bracket remains reliable; fall back to bisection for this iteration.
            }
            double bracketWidth = high - low;
            double safeguardMargin = bracketWidth * 0.1;
            double nextYield = Double.isFinite(newton)
                    && newton > low + safeguardMargin && newton < high - safeguardMargin
                    ? newton
                    : low + (high - low) / 2.0;
            if (!(nextYield > low && nextYield < high)) {
                throw new IllegalArgumentException(
                        "YTM cannot refine bracket between adjacent representable yields");
            }
            y = nextYield;
        }

        double result = low + (high - low) / 2.0;
        DecimalInterval finalPrice = certifiedPresentValueInterval(flows, result, periodsPerYear);
        if (isWithinPriceTolerance(finalPrice, target, tolerance)) return result;
        throw new IllegalArgumentException("YTM solver did not converge");
    }

    private BigDecimal certifiedPresentValue(
            List<CashFlow> flows, double yield, int periodsPerYear, int outputScale) {
        if (flows == null || flows.isEmpty()) {
            throw new IllegalArgumentException("At least one cash flow is required");
        }
        List<CashFlow> included = new ArrayList<>();
        int minInputScale = Integer.MAX_VALUE;
        int maxInputScale = Integer.MIN_VALUE;
        for (CashFlow flow : flows) {
            validateCashFlow(flow);
            if (flow.yearFraction() >= 0.0 && flow.amount().signum() != 0) {
                included.add(flow);
                minInputScale = Math.min(minInputScale, flow.amount().scale());
                maxInputScale = Math.max(maxInputScale, flow.amount().scale());
            }
        }
        enforceScaleSpan(minInputScale, maxInputScale, "cash-flow amount");
        for (CashFlow flow : included) validateOutputMagnitude(flow.amount());
        if (included.size() == 1) {
            BigDecimal exact = exactRoundedSingleFlow(included.get(0), yield, periodsPerYear, outputScale);
            if (exact != null) {
                validateContributionUpperBound(exact);
                return exact;
            }
        }

        for (int precision = INITIAL_CERTIFICATION_PRECISION;
                precision <= MAX_CERTIFICATION_PRECISION; precision *= 2) {
            List<DecimalInterval> contributions = new ArrayList<>(included.size());
            boolean retry = false;
            for (CashFlow flow : included) {
                DecimalInterval interval = contributionInterval(flow, yield, periodsPerYear, precision);
                if (interval == null) {
                    retry = true;
                    break;
                }
                contributions.add(interval);
            }
            if (retry) continue;

            int minContributionScale = Integer.MAX_VALUE;
            int maxContributionScale = Integer.MIN_VALUE;
            for (DecimalInterval interval : contributions) {
                minContributionScale = Math.min(minContributionScale,
                        Math.min(interval.lower().scale(), interval.upper().scale()));
                maxContributionScale = Math.max(maxContributionScale,
                        Math.max(interval.lower().scale(), interval.upper().scale()));
            }
            enforceScaleSpan(minContributionScale, maxContributionScale, "present-value contribution");

            BigDecimal lower = BigDecimal.ZERO;
            BigDecimal upper = BigDecimal.ZERO;
            for (DecimalInterval interval : contributions) {
                lower = lower.add(interval.lower());
                upper = upper.add(interval.upper());
            }
            validateContributionUpperBound(lower);
            validateContributionUpperBound(upper);
            BigDecimal roundedLower = lower.setScale(outputScale, RoundingMode.HALF_EVEN);
            BigDecimal roundedUpper = upper.setScale(outputScale, RoundingMode.HALF_EVEN);
            if (roundedLower.compareTo(roundedUpper) == 0) return roundedLower;
        }
        throw new IllegalArgumentException("Unable to certify six-decimal HALF_EVEN price within "
                + MAX_CERTIFICATION_PRECISION + " decimal digits");
    }

    private BigDecimal exactRoundedSingleFlow(
            CashFlow flow, double yield, int periodsPerYear, int outputScale) {
        double exponent = periodsPerYear * flow.yearFraction();
        if (!Double.isFinite(exponent) || exponent != Math.rint(exponent) || Math.abs(exponent) > 10_000.0) {
            return null;
        }
        BigDecimal baseValue = exactDiscountBase(yield, periodsPerYear);
        BigDecimal amount = flow.amount();
        if (exactDiscountBaseOrNull(yield, periodsPerYear) == null) return null;
        if (baseValue.compareTo(BigDecimal.ONE) == 0 || exponent == 0.0) return amount.setScale(outputScale, RoundingMode.HALF_EVEN);
        BigDecimal base = baseValue;
        int power = (int) Math.abs(exponent);
        if ((long) base.precision() * power > 100_000L) return null;
        BigDecimal factor = base.pow(power);
        if (exponent > 0.0) return amount.divide(factor, outputScale, RoundingMode.HALF_EVEN);
        return amount.multiply(factor).setScale(outputScale, RoundingMode.HALF_EVEN);
    }

    private DecimalInterval contributionInterval(
            CashFlow flow, double yield, int periodsPerYear, int precision) {
        BigDecimal yieldDecimal = BigDecimal.valueOf(yield);
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        MathContext up = new MathContext(precision, RoundingMode.CEILING);
        DecimalInterval base = new DecimalInterval(
                BigDecimal.ONE.add(yieldDecimal.divide(BigDecimal.valueOf(periodsPerYear), down), down),
                BigDecimal.ONE.add(yieldDecimal.divide(BigDecimal.valueOf(periodsPerYear), up), up));
        double exponentValue = periodsPerYear * flow.yearFraction();
        if (!Double.isFinite(exponentValue)) {
            throw new IllegalArgumentException("Cash-flow discount exponent is outside the supported range");
        }
        BigDecimal amount = flow.amount().abs();
        if (yield == 0.0 || exponentValue == 0.0) {
            return DecimalInterval.exact(flow.amount());
        }

        // Preserve exact rational cases, including exact monetary ties.
        BigDecimal exactBase = exactDiscountBaseOrNull(yield, periodsPerYear);
        if (exactBase != null && exponentValue == Math.rint(exponentValue)
                && Math.abs(exponentValue) <= 10_000.0
                && exactBase.precision() * Math.abs(exponentValue) <= MAX_SCALE_SPAN) {
            int power = (int) Math.abs(exponentValue);
            BigDecimal factor = exactBase.pow(power);
            try {
                BigDecimal exact = exponentValue >= 0.0
                        ? amount.divide(factor)
                        : amount.multiply(factor);
                return DecimalInterval.exact(flow.amount().signum() < 0 ? exact.negate() : exact);
            } catch (ArithmeticException nonTerminatingDecimal) {
                // Continue with interval arithmetic for a non-terminating rational result.
            }
        }

        DecimalInterval lnTen = lnMantissa(BigDecimal.TEN, precision);
        DecimalInterval lnAmount = lnBigDecimal(amount, precision, lnTen);
        DecimalInterval lnBase = new DecimalInterval(
                lnPositive(base.lower(), precision, lnTen).lower(),
                lnPositive(base.upper(), precision, lnTen).upper());
        BigDecimal exponent = BigDecimal.valueOf(exponentValue);
        DecimalInterval exponentLnBase = multiply(lnBase, exponent, down, up);
        DecimalInterval lnPv = subtract(lnAmount, exponentLnBase, down, up);
        DecimalInterval log10Pv = divide(lnPv, lnTen, down, up);
        BigInteger floorLower = log10Pv.lower().setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        BigInteger floorUpper = log10Pv.upper().setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        if (floorUpper.subtract(floorLower).compareTo(BigInteger.ONE) > 0) return null;
        BigInteger decimalExponent = floorLower.subtract(BigInteger.ONE);
        if (decimalExponent.compareTo(BigInteger.valueOf(Integer.MIN_VALUE)) < 0
                || decimalExponent.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("Present-value contribution is outside the representable BigDecimal range");
        }
        DecimalInterval exponentLnTen = multiply(lnTen, new BigDecimal(decimalExponent), down, up);
        DecimalInterval remainder = subtract(lnPv, exponentLnTen, down, up);
        DecimalInterval mantissa = expPositive(remainder, precision);
        int scalePower = decimalExponent.intValueExact();
        DecimalInterval magnitude;
        try {
            magnitude = new DecimalInterval(
                    mantissa.lower().scaleByPowerOfTen(scalePower),
                    mantissa.upper().scaleByPowerOfTen(scalePower));
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Present-value contribution is outside the representable BigDecimal range", exception);
        }
        if (flow.amount().signum() < 0) {
            return new DecimalInterval(magnitude.upper().negate(), magnitude.lower().negate());
        }
        return magnitude;
    }

    private DecimalInterval lnBigDecimal(BigDecimal value, int precision, DecimalInterval lnTen) {
        String digits = value.unscaledValue().abs().toString();
        long decimalExponent = (long) digits.length() - 1L - value.scale();
        int retainedDigits = Math.min(digits.length(), precision + 8);
        BigDecimal leading = new BigDecimal(new BigInteger(digits.substring(0, retainedDigits)), retainedDigits - 1);
        BigDecimal upperLeading = leading;
        if (retainedDigits < digits.length()
                && digits.substring(retainedDigits).chars().anyMatch(character -> character != '0')) {
            upperLeading = leading.add(BigDecimal.ONE.scaleByPowerOfTen(1 - retainedDigits));
        }
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        MathContext up = new MathContext(precision, RoundingMode.CEILING);
        DecimalInterval lnMantissa = new DecimalInterval(
                lnMantissa(leading, precision).lower(), lnMantissa(upperLeading, precision).upper());
        DecimalInterval scale = multiply(lnTen, BigDecimal.valueOf(decimalExponent), down, up);
        return add(lnMantissa, scale, down, up);
    }

    private DecimalInterval lnPositive(BigDecimal value, int precision, DecimalInterval lnTen) {
        int decimalExponent = value.precision() - value.scale() - 1;
        BigDecimal mantissa = value.scaleByPowerOfTen(-decimalExponent);
        DecimalInterval lnMantissa = lnMantissa(mantissa, precision);
        if (decimalExponent == 0) return lnMantissa;
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        MathContext up = new MathContext(precision, RoundingMode.CEILING);
        return add(lnMantissa, multiply(lnTen, BigDecimal.valueOf(decimalExponent), down, up), down, up);
    }

    /** ln(x)=2*atanh((x-1)/(x+1)); the remaining tail is bounded geometrically. */
    private DecimalInterval lnMantissa(BigDecimal value, int precision) {
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        MathContext up = new MathContext(precision, RoundingMode.CEILING);
        DecimalInterval point = DecimalInterval.exact(value);
        DecimalInterval numerator = subtract(point, DecimalInterval.exact(BigDecimal.ONE), down, up);
        DecimalInterval denominator = add(point, DecimalInterval.exact(BigDecimal.ONE), down, up);
        DecimalInterval z = divide(numerator, denominator, down, up);
        if (z.upper().signum() == 0) return DecimalInterval.exact(BigDecimal.ZERO);
        DecimalInterval zSquared = multiplyPositive(z, z, down, up);
        DecimalInterval power = z;
        BigDecimal sumLower = BigDecimal.ZERO;
        BigDecimal sumUpper = BigDecimal.ZERO;
        BigDecimal threshold = BigDecimal.ONE.scaleByPowerOfTen(-precision - 2);
        for (int odd = 1; odd < 100_000; odd += 2) {
            sumLower = sumLower.add(power.lower().divide(BigDecimal.valueOf(odd), down));
            sumUpper = sumUpper.add(power.upper().divide(BigDecimal.valueOf(odd), up));
            DecimalInterval nextPower = multiplyPositive(power, zSquared, down, up);
            BigDecimal denominatorTail = BigDecimal.valueOf(odd + 2L)
                    .multiply(BigDecimal.ONE.subtract(zSquared.upper(), down), down);
            // Bound the omitted atanh tail by 2*z^(odd+2)/((odd+2)*(1-z^2)).
            BigDecimal tail = nextPower.upper().multiply(BigDecimal.valueOf(2), up)
                    .divide(denominatorTail, up);
            if (tail.compareTo(threshold) <= 0) {
                return new DecimalInterval(sumLower.multiply(BigDecimal.valueOf(2), down),
                        sumUpper.multiply(BigDecimal.valueOf(2), up).add(tail, up));
            }
            power = nextPower;
        }
        throw new IllegalArgumentException("Unable to bound logarithm remainder within resource limit");
    }

    /** Positive Taylor series with a geometric upper bound on the omitted exponential tail. */
    private DecimalInterval expPositive(DecimalInterval value, int precision) {
        if (value.lower().signum() < 0) {
            throw new IllegalArgumentException("Internal exponential interval crossed below zero");
        }
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        MathContext up = new MathContext(precision, RoundingMode.CEILING);
        BigDecimal termLower = BigDecimal.ONE;
        BigDecimal termUpper = BigDecimal.ONE;
        BigDecimal sumLower = BigDecimal.ONE;
        BigDecimal sumUpper = BigDecimal.ONE;
        BigDecimal threshold = BigDecimal.ONE.scaleByPowerOfTen(-precision - 2);
        for (int n = 1; n < 10_000; n++) {
            termLower = termLower.multiply(value.lower(), down).divide(BigDecimal.valueOf(n), down);
            termUpper = termUpper.multiply(value.upper(), up).divide(BigDecimal.valueOf(n), up);
            sumLower = sumLower.add(termLower, down);
            sumUpper = sumUpper.add(termUpper, up);
            BigDecimal ratio = value.upper().divide(BigDecimal.valueOf(n + 1L), up);
            if (ratio.compareTo(BigDecimal.ONE) < 0) {
                BigDecimal next = termUpper.multiply(value.upper(), up).divide(BigDecimal.valueOf(n + 1L), up);
                BigDecimal tail = next.divide(BigDecimal.ONE.subtract(ratio, down), up);
                if (tail.compareTo(threshold) <= 0) return new DecimalInterval(sumLower, sumUpper.add(tail, up));
            }
        }
        throw new IllegalArgumentException("Unable to bound exponential remainder within resource limit");
    }

    private DecimalInterval add(DecimalInterval left, DecimalInterval right, MathContext down, MathContext up) {
        return new DecimalInterval(left.lower().add(right.lower(), down), left.upper().add(right.upper(), up));
    }

    private DecimalInterval subtract(DecimalInterval left, DecimalInterval right, MathContext down, MathContext up) {
        return new DecimalInterval(left.lower().subtract(right.upper(), down), left.upper().subtract(right.lower(), up));
    }

    private DecimalInterval multiply(DecimalInterval value, BigDecimal factor, MathContext down, MathContext up) {
        if (factor.signum() >= 0) {
            return new DecimalInterval(value.lower().multiply(factor, down), value.upper().multiply(factor, up));
        }
        return new DecimalInterval(value.upper().multiply(factor, down), value.lower().multiply(factor, up));
    }

    private DecimalInterval multiplyPositive(
            DecimalInterval left, DecimalInterval right, MathContext down, MathContext up) {
        return new DecimalInterval(left.lower().multiply(right.lower(), down),
                left.upper().multiply(right.upper(), up));
    }

    private DecimalInterval divide(
            DecimalInterval numerator, DecimalInterval denominator, MathContext down, MathContext up) {
        if (denominator.lower().signum() <= 0) throw new ArithmeticException("Interval denominator must be positive");
        BigDecimal[] lowerCandidates = {
                numerator.lower().divide(denominator.lower(), down),
                numerator.lower().divide(denominator.upper(), down),
                numerator.upper().divide(denominator.lower(), down),
                numerator.upper().divide(denominator.upper(), down)};
        BigDecimal[] upperCandidates = {
                numerator.lower().divide(denominator.lower(), up),
                numerator.lower().divide(denominator.upper(), up),
                numerator.upper().divide(denominator.lower(), up),
                numerator.upper().divide(denominator.upper(), up)};
        BigDecimal low = lowerCandidates[0];
        BigDecimal high = upperCandidates[0];
        for (int i = 1; i < lowerCandidates.length; i++) {
            low = low.min(lowerCandidates[i]);
            high = high.max(upperCandidates[i]);
        }
        return new DecimalInterval(low, high);
    }

    private void validateCashFlow(CashFlow flow) {
        if (flow == null || flow.amount() == null || !Double.isFinite(flow.yearFraction())) {
            throw new IllegalArgumentException("Cash flows must contain finite values");
        }
    }

    private void validateOutputMagnitude(BigDecimal value) {
        if (value.precision() > MAX_OUTPUT_COEFFICIENT_DIGITS
                || (value.signum() != 0 && Math.abs((long) value.precision() - value.scale() - 1L)
                > MAX_OUTPUT_MAGNITUDE)) {
            throw new IllegalArgumentException("Cash-flow amount exceeds supported output magnitude "
                    + "(10^" + MAX_OUTPUT_MAGNITUDE + ") or coefficient size ("
                    + MAX_OUTPUT_COEFFICIENT_DIGITS + " digits)");
        }
    }

    private void validateContributionUpperBound(BigDecimal value) {
        if (value.precision() > MAX_OUTPUT_COEFFICIENT_DIGITS
                || (value.signum() != 0 && (long) value.precision() - value.scale() - 1L
                > MAX_OUTPUT_MAGNITUDE)) {
            throw new IllegalArgumentException("Present-value magnitude exceeds supported output limit 10^"
                    + MAX_OUTPUT_MAGNITUDE);
        }
    }

    private BigDecimal exactDiscountBase(double yield, int periodsPerYear) {
        BigDecimal result = exactDiscountBaseOrNull(yield, periodsPerYear);
        if (result != null) return result;
        int precision = MAX_CERTIFICATION_PRECISION;
        MathContext down = new MathContext(precision, RoundingMode.FLOOR);
        return BigDecimal.ONE.add(BigDecimal.valueOf(yield)
                .divide(BigDecimal.valueOf(periodsPerYear), down), down);
    }

    private BigDecimal exactDiscountBaseOrNull(double yield, int periodsPerYear) {
        try {
            return BigDecimal.ONE.add(BigDecimal.valueOf(yield)
                    .divide(BigDecimal.valueOf(periodsPerYear)));
        } catch (ArithmeticException nonTerminating) {
            return null;
        }
    }

    private void enforceScaleSpan(int minScale, int maxScale, String valueType) {
        if (minScale != Integer.MAX_VALUE && (long) maxScale - minScale > MAX_SCALE_SPAN) {
            throw new IllegalArgumentException(valueType + " scale span exceeds the supported "
                    + MAX_SCALE_SPAN + " decimal places");
        }
    }

    private record DecimalInterval(BigDecimal lower, BigDecimal upper) {
        private DecimalInterval {
            if (lower.compareTo(upper) > 0) throw new IllegalArgumentException("Invalid decimal interval");
        }

        private static DecimalInterval exact(BigDecimal value) {
            return new DecimalInterval(value, value);
        }
    }

    private DecimalInterval certifiedPresentValueInterval(
            List<CashFlow> flows, double yield, int periodsPerYear) {
        return certifiedPresentValueInterval(flows, yield, periodsPerYear, INITIAL_CERTIFICATION_PRECISION);
    }

    private DecimalInterval certifiedPresentValueInterval(
            List<CashFlow> flows, double yield, int periodsPerYear, int minimumPrecision) {
        if (flows == null || flows.isEmpty()) {
            throw new IllegalArgumentException("At least one cash flow is required");
        }
        List<CashFlow> included = new ArrayList<>();
        int minInputScale = Integer.MAX_VALUE;
        int maxInputScale = Integer.MIN_VALUE;
        for (CashFlow flow : flows) {
            validateCashFlow(flow);
            if (flow.yearFraction() >= 0.0 && flow.amount().signum() != 0) {
                included.add(flow);
                minInputScale = Math.min(minInputScale, flow.amount().scale());
                maxInputScale = Math.max(maxInputScale, flow.amount().scale());
            }
        }
        enforceScaleSpan(minInputScale, maxInputScale, "cash-flow amount");
        for (CashFlow flow : included) validateOutputMagnitude(flow.amount());
        for (int precision = minimumPrecision;
                precision <= MAX_CERTIFICATION_PRECISION; precision *= 2) {
            BigDecimal lower = BigDecimal.ZERO;
            BigDecimal upper = BigDecimal.ZERO;
            boolean retry = false;
            int minScale = Integer.MAX_VALUE;
            int maxScale = Integer.MIN_VALUE;
            for (CashFlow flow : included) {
                DecimalInterval interval = contributionInterval(flow, yield, periodsPerYear, precision);
                if (interval == null) { retry = true; break; }
                lower = lower.add(interval.lower());
                upper = upper.add(interval.upper());
                minScale = Math.min(minScale, Math.min(interval.lower().scale(), interval.upper().scale()));
                maxScale = Math.max(maxScale, Math.max(interval.lower().scale(), interval.upper().scale()));
            }
            if (retry) continue;
            enforceScaleSpan(minScale, maxScale, "present-value contribution");
            return new DecimalInterval(lower, upper);
        }
        throw new IllegalArgumentException("Unable to certify present value within "
                + MAX_CERTIFICATION_PRECISION + " decimal digits");
    }

    private int compareCertifiedPriceToTarget(List<CashFlow> flows, double yield, int periodsPerYear,
            BigDecimal target, DecimalInterval interval) {
        for (int precision = INITIAL_CERTIFICATION_PRECISION;
                ; precision *= 2) {
            if (interval.upper().compareTo(target) < 0) return -1;
            if (interval.lower().compareTo(target) > 0) return 1;
            if (interval.lower().compareTo(target) == 0 && interval.upper().compareTo(target) == 0) return 0;
            if (precision >= MAX_CERTIFICATION_PRECISION) {
                throw new IllegalArgumentException(
                        "Certified price interval overlaps target; YTM relationship unresolved");
            }
            interval = certifiedPresentValueInterval(flows, yield, periodsPerYear, precision * 2);
        }
    }

    private boolean isWithinPriceTolerance(DecimalInterval interval, BigDecimal target, BigDecimal tolerance) {
        return interval.lower().compareTo(target.subtract(tolerance)) >= 0
                && interval.upper().compareTo(target.add(tolerance)) <= 0;
    }

    private BigDecimal derivativeAtYield(List<CashFlow> flows, double yield, int periodsPerYear) {
        BigDecimal derivative = BigDecimal.ZERO;
        double base = 1.0 + yield / periodsPerYear;
        for (CashFlow flow : flows) {
            if (flow.yearFraction() > 0 && flow.amount().signum() != 0) {
                double log10Derivative = log10Contribution(flow, yield, periodsPerYear)
                        + Math.log10(flow.yearFraction()) - Math.log10(base);
                BigDecimal contribution = fromLog10(log10Derivative, -flow.amount().signum());
                derivative = derivative.add(contribution, CALCULATION_CONTEXT);
            }
        }
        return derivative;
    }

    private double log10Contribution(CashFlow flow, double yield, int periodsPerYear) {
        double base = 1.0 + yield / periodsPerYear;
        double exponent = periodsPerYear * flow.yearFraction();
        double log10Discount = base == 1.0 || exponent == 0.0
                ? 0.0
                : exponent * Math.log10(base);
        return log10Abs(flow.amount()) - log10Discount;
    }

    private double log10Abs(BigDecimal value) {
        BigInteger unscaled = value.unscaledValue().abs();
        if (unscaled.signum() == 0) return Double.NEGATIVE_INFINITY;
        String digits = unscaled.toString();
        int leadingDigits = Math.min(16, digits.length());
        double leading = Double.parseDouble(digits.substring(0, leadingDigits))
                / Math.pow(10.0, leadingDigits - 1);
        return digits.length() - 1.0 - value.scale() + Math.log10(leading);
    }

    private BigDecimal fromLog10(double log10Value, int signum) {
        double exponent = Math.floor(log10Value);
        if (!Double.isFinite(exponent) || exponent < Integer.MIN_VALUE || exponent > Integer.MAX_VALUE) {
            throw new UnrepresentableContributionException();
        }
        double mantissa = Math.pow(10.0, log10Value - exponent);
        if (mantissa >= 10.0) {
            mantissa /= 10.0;
            exponent += 1.0;
        }
        if (exponent < Integer.MIN_VALUE || exponent > Integer.MAX_VALUE) {
            throw new UnrepresentableContributionException();
        }
        try {
            BigDecimal magnitude = BigDecimal.valueOf(mantissa).scaleByPowerOfTen((int) exponent);
            return signum < 0 ? magnitude.negate() : magnitude;
        } catch (ArithmeticException exception) {
            throw new UnrepresentableContributionException();
        }
    }

    private int periodsPerYear(PaymentFrequency frequency) {
        if (frequency == null || frequency.frequency <= 0) {
            throw new IllegalArgumentException("A valid payment frequency is required");
        }
        return frequency.frequency;
    }

    private void validateYield(double yield) {
        if (!Double.isFinite(yield) || yield <= -1.0) {
            throw new IllegalArgumentException("yield must be finite and greater than -1");
        }
    }

    private static final class UnrepresentableContributionException extends IllegalArgumentException {
        private UnrepresentableContributionException() {
            super("Present-value contribution is outside the representable BigDecimal range");
        }
    }
}
