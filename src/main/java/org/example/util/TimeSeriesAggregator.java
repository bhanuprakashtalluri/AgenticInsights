package org.example.util;

import org.example.model.Recognition;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TimeSeriesAggregator {
    private TimeSeriesAggregator() {}

    public static Map<String, Integer> bucketize(List<Recognition> recognitions, String groupBy, int iterations) {
        Map<String, Integer> series = new LinkedHashMap<>();
        for (int i = iterations - 1; i >= 0; i--) {
            LocalDate bucketDate;
            String label;
            switch (groupBy == null ? "days" : groupBy.toLowerCase()) {
                case "weeks" -> {
                    bucketDate = LocalDate.now().minusWeeks(i);
                    label = bucketDate.with(java.time.DayOfWeek.MONDAY).toString();
                }
                case "months" -> {
                    bucketDate = LocalDate.now().minusMonths(i).withDayOfMonth(1);
                    label = bucketDate.toString();
                }
                case "years" -> {
                    bucketDate = LocalDate.now().minusYears(i).withDayOfYear(1);
                    label = String.valueOf(bucketDate.getYear());
                }
                default -> {
                    bucketDate = LocalDate.now().minusDays(i);
                    label = bucketDate.toString();
                }
            }
            series.put(label, 0);
        }
        for (Recognition r : recognitions) {
            if (r.getSentAt() == null) continue;
            LocalDate sentDate = r.getSentAt().atZone(ZoneId.of("UTC")).toLocalDate();
            String label;
            switch (groupBy == null ? "days" : groupBy.toLowerCase()) {
                case "weeks" -> label = sentDate.with(java.time.DayOfWeek.MONDAY).toString();
                case "months" -> label = sentDate.withDayOfMonth(1).toString();
                case "years" -> label = String.valueOf(sentDate.getYear());
                default -> label = sentDate.toString();
            }
            if (series.containsKey(label)) {
                series.put(label, series.get(label) + 1);
            }
        }
        return series;
    }
}

