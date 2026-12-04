package com.yubi.bondengine.convention;

import com.yubi.bondengine.model.BondModels.DayCountConvention;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public interface DayCountStrategy {
    double calculateYearFraction(LocalDate startDate, LocalDate endDate);

    static DayCountStrategy getStrategy(DayCountConvention convention) {
        return switch (convention) {
            case THIRTY_360 -> (start, end) -> {
                // US 30/360 (NASD / 30U/360, with end-of-month rules):
                // a February month-end start is day 30; when both dates are
                // February month ends, the end is day 30 too. Day 31 follows
                // the standard start/end adjustments.
                boolean startFebruaryMonthEnd = isFebruaryMonthEnd(start);
                boolean endFebruaryMonthEnd = isFebruaryMonthEnd(end);
                int d1 = startFebruaryMonthEnd || start.getDayOfMonth() == 31
                        ? 30
                        : start.getDayOfMonth();
                int d2 = endFebruaryMonthEnd && startFebruaryMonthEnd
                        ? 30
                        : (end.getDayOfMonth() == 31 && d1 >= 30
                                ? 30
                                : end.getDayOfMonth());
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
                    LocalDate segmentEnd;
                    if (cursor.getYear() == end.getYear()) {
                        segmentEnd = end;
                    } else {
                        LocalDate nextYear = LocalDate.of(cursor.getYear() + 1, 1, 1);
                        segmentEnd = end.isBefore(nextYear) ? end : nextYear;
                    }
                    fraction += ChronoUnit.DAYS.between(cursor, segmentEnd)
                            / (cursor.isLeapYear() ? 366.0 : 365.0);
                    cursor = segmentEnd;
                }
                return fraction;
            };
        };
    }

    private static boolean isFebruaryMonthEnd(LocalDate date) {
        return date.getMonthValue() == 2 && date.getDayOfMonth() == date.lengthOfMonth();
    }
}
