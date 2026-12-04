package com.yubi.bondengine.convention;

import com.yubi.bondengine.model.BondModels.DayCountConvention;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public interface DayCountStrategy {
    double calculateYearFraction(LocalDate startDate, LocalDate endDate);

    static DayCountStrategy getStrategy(DayCountConvention convention) {
        return switch (convention) {
            case THIRTY_360 -> (start, end) -> {
                // US 30/360 (NASD): day 31 is treated as day 30; an end day
                // of 31 is treated as day 30 when the start day is 30 or 31.
                int d1 = Math.min(start.getDayOfMonth(), 30);
                int d2 = (end.getDayOfMonth() == 31 && d1 >= 30)
                        ? 30
                        : end.getDayOfMonth();
                return ((end.getYear() - start.getYear()) * 360.0
                        + (end.getMonthValue() - start.getMonthValue()) * 30.0
                        + (d2 - d1)) / 360.0;
            };
            case ACT_365 -> (start, end) -> ChronoUnit.DAYS.between(start, end) / 365.0;
            case ACT_ACT -> (start, end) -> {
                if (!start.isBefore(end)) {
                    return ChronoUnit.DAYS.between(start, end) / (start.isLeapYear() ? 366.0 : 365.0);
                }

                double fraction = 0.0;
                LocalDate cursor = start;
                while (cursor.isBefore(end)) {
                    LocalDate nextYear = LocalDate.of(cursor.getYear() + 1, 1, 1);
                    LocalDate segmentEnd = end.isBefore(nextYear) ? end : nextYear;
                    fraction += ChronoUnit.DAYS.between(cursor, segmentEnd)
                            / (cursor.isLeapYear() ? 366.0 : 365.0);
                    cursor = segmentEnd;
                }
                return fraction;
            };
        };
    }
}
