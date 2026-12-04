package com.yubi.bondengine.demand;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Calculates demand using the constant-elasticity model:
 * Q = Q0 * (P / P0)^(-e).
 *
 * Monetary and quantity inputs remain BigDecimal values. The fractional power
 * is evaluated in the logarithmic domain with BigDecimal arithmetic so the
 * power factor cannot silently underflow or overflow through a double
 * conversion. Returned demand uses 12 decimal places with HALF_EVEN rounding.
 */
@Service
public class DemandCalculator {

    private static final int OUTPUT_SCALE = 12;
    private static final int INITIAL_PRECISION = 80;
    private static final int MAX_PRECISION = 512;
    private static final int MAX_INPUT_PRECISION = MAX_PRECISION - 32;
    private static final int MAX_ABSOLUTE_DECIMAL_EXPONENT = 10_000;
    private static final BigDecimal LN_TEN = new BigDecimal(
            "2.302585092994045684017991454684364207601101488628772976033327900967572609677352480235997205089598298");

    public DemandOutput calculate(DemandInput input) {
        if (input == null) {
            throw new IllegalArgumentException("Demand input is required");
        }

        validateSupportedMagnitude(input.referenceDemand(), "referenceDemand");
        validateSupportedMagnitude(input.referencePrice(), "referencePrice");
        validateSupportedMagnitude(input.currentPrice(), "currentPrice");
        validateSupportedMagnitude(input.elasticity(), "elasticity");

        if (input.elasticity().signum() == 0
                || input.currentPrice().compareTo(input.referencePrice()) == 0) {
            return output(input, roundDemand(input.referenceDemand()));
        }

        int precision = Math.max(INITIAL_PRECISION,
                Math.max(Math.max(input.referenceDemand().precision(), input.referencePrice().precision()),
                        Math.max(input.currentPrice().precision(), input.elasticity().precision())) + 32);
        if (precision > MAX_PRECISION) {
            throw new IllegalArgumentException("Demand inputs require more than "
                    + MAX_PRECISION + " digits of calculation precision");
        }
        MathContext context = new MathContext(precision, RoundingMode.HALF_EVEN);

        BigDecimal logDemand = ln(input.referenceDemand(), context)
                .subtract(input.elasticity().multiply(
                        ln(input.currentPrice(), context).subtract(ln(input.referencePrice(), context), context),
                        context), context);
        BigDecimal log10Demand = logDemand.divide(LN_TEN, context);
        BigInteger decimalExponent = log10Demand.setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        BigDecimal remainder = logDemand.subtract(
                LN_TEN.multiply(new BigDecimal(decimalExponent), context), context);
        if (remainder.signum() < 0) {
            decimalExponent = decimalExponent.subtract(BigInteger.ONE);
            remainder = remainder.add(LN_TEN, context);
        } else if (remainder.compareTo(LN_TEN) >= 0) {
            decimalExponent = decimalExponent.add(BigInteger.ONE);
            remainder = remainder.subtract(LN_TEN, context);
        }
        BigInteger maximumExponent = BigInteger.valueOf(MAX_ABSOLUTE_DECIMAL_EXPONENT);
        if (decimalExponent.compareTo(maximumExponent) > 0
                || decimalExponent.compareTo(maximumExponent.negate()) < 0) {
            throw new IllegalArgumentException("Estimated demand exceeds the supported decimal exponent range"
                    + " (+/-" + MAX_ABSOLUTE_DECIMAL_EXPONENT + ")");
        }

        BigDecimal magnitude = exp(remainder, context).scaleByPowerOfTen(decimalExponent.intValueExact());
        return output(input, roundDemand(magnitude));
    }

    private DemandOutput output(DemandInput input, BigDecimal estimatedDemand) {
        return new DemandOutput(
                input.referenceDemand(),
                input.referencePrice(),
                input.currentPrice(),
                input.elasticity(),
                estimatedDemand);
    }

    private BigDecimal roundDemand(BigDecimal demand) {
        BigDecimal rounded = demand.setScale(OUTPUT_SCALE, RoundingMode.HALF_EVEN);
        if (rounded.signum() == 0 && demand.signum() > 0) {
            throw new IllegalArgumentException("Estimated demand is below the supported output resolution of 12 decimals");
        }
        return rounded;
    }

    private void validateSupportedMagnitude(BigDecimal value, String fieldName) {
        long exponent = (long) value.precision() - value.scale() - 1L;
        if (value.precision() > MAX_INPUT_PRECISION
                || Math.abs(exponent) > MAX_ABSOLUTE_DECIMAL_EXPONENT) {
            throw new IllegalArgumentException(fieldName + " exceeds the supported precision or decimal exponent range");
        }
    }

    private BigDecimal ln(BigDecimal value, MathContext context) {
        int decimalExponent = value.precision() - value.scale() - 1;
        BigDecimal mantissa = value.scaleByPowerOfTen(-decimalExponent);
        return lnMantissa(mantissa, context).add(
                LN_TEN.multiply(BigDecimal.valueOf(decimalExponent), context), context);
    }

    /** Natural logarithm for mantissas in [1, 10], using the atanh series. */
    private BigDecimal lnMantissa(BigDecimal value, MathContext context) {
        BigDecimal z = value.subtract(BigDecimal.ONE, context)
                .divide(value.add(BigDecimal.ONE, context), context);
        BigDecimal zSquared = z.multiply(z, context);
        BigDecimal term = z;
        BigDecimal sum = term;
        BigDecimal threshold = BigDecimal.ONE.scaleByPowerOfTen(-context.getPrecision() - 4);
        for (int denominator = 3; denominator < 100_000; denominator += 2) {
            term = term.multiply(zSquared, context);
            BigDecimal addition = term.divide(BigDecimal.valueOf(denominator), context);
            if (addition.abs().compareTo(threshold) < 0) break;
            sum = sum.add(addition, context);
        }
        return sum.multiply(BigDecimal.valueOf(2), context);
    }

    /** Exponential for a non-negative reduced argument smaller than ln(10). */
    private BigDecimal exp(BigDecimal value, MathContext context) {
        if (value.signum() < 0 || value.compareTo(LN_TEN) >= 0) {
            throw new IllegalArgumentException("Internal demand exponential argument is outside its reduced range");
        }
        BigDecimal term = BigDecimal.ONE;
        BigDecimal sum = BigDecimal.ONE;
        BigDecimal threshold = BigDecimal.ONE.scaleByPowerOfTen(-context.getPrecision() - 4);
        for (int n = 1; n < 100_000; n++) {
            term = term.multiply(value, context).divide(BigDecimal.valueOf(n), context);
            if (term.abs().compareTo(threshold) < 0) break;
            sum = sum.add(term, context);
        }
        return sum;
    }
}
