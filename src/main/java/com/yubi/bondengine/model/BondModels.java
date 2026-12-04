package com.yubi.bondengine.model;

import java.math.BigDecimal;
import java.time.LocalDate;

public class BondModels {

    public enum DayCountConvention { THIRTY_360, ACT_365, ACT_ACT }
    public enum PaymentFrequency { ANNUAL(1), SEMI_ANNUAL(2), QUARTERLY(4);
        public final int frequency;
        PaymentFrequency(int f) { this.frequency = f; }
    }

    public record BondInput(
        BigDecimal faceValue,
        BigDecimal couponRate, // e.g., 0.05 for 5%
        LocalDate issueDate,
        LocalDate maturityDate,
        LocalDate settlementDate,
        PaymentFrequency frequency,
        DayCountConvention dayCountConvention
    ) {
        public BondInput {
            if (faceValue == null || couponRate == null || issueDate == null || maturityDate == null
                    || settlementDate == null || frequency == null || dayCountConvention == null) {
                throw new IllegalArgumentException("All bond fields are required");
            }

            if (faceValue.signum() <= 0) {
                throw new IllegalArgumentException("faceValue must be greater than zero");
            }
            if (couponRate.signum() < 0 || couponRate.compareTo(BigDecimal.ONE) > 0) {
                throw new IllegalArgumentException("couponRate must be between zero and one");
            }
            if (!issueDate.isBefore(maturityDate)) {
                throw new IllegalArgumentException("issueDate must be before maturityDate");
            }
            if (settlementDate.isBefore(issueDate) || settlementDate.isAfter(maturityDate)) {
                throw new IllegalArgumentException("settlementDate must be between issueDate and maturityDate");
            }
        }
    }

    public record CashFlow(
        LocalDate paymentDate,
        BigDecimal amount,
        double yearFraction
    ) {}

    public record PricingOutput(
        BigDecimal dirtyPrice,
        BigDecimal cleanPrice,
        BigDecimal accruedInterest,
        double marketYield
    ) {}
}
