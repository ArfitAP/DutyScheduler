package com.duty.scheduler.schedulers;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.duty.scheduler.models.ApplicationDay;
import com.duty.scheduler.models.UserActive;
import com.duty.scheduler.models.UserApplication;

/**
 * Immutable, per-run problem definition and fitness function for the genetic
 * scheduler.
 *
 * <p>One instance is built per {@code generateSchedule} call and shared,
 * read-only, across the parallel restarts. Because it carries all of the
 * per-run state that used to live in {@code static} fields, two schedules
 * generated concurrently (different rooms/months, or the same room twice) can
 * no longer clobber each other.
 *
 * <p>All fields are {@code final} and the arrays are never mutated after
 * construction, so concurrent {@link #fitness(Individual)} calls are safe.
 */
final class GaContext {

    // ---- Soft-constraint penalty weights (part of the fitness definition) ----
    private static final int hoursDifferencePenalty = 1000;
    private static final int notSelectedDayPenalty = 6000;
    private static final int notWantedDayPenalty = 100000;
    private static final int groupingPenalty = 5500;
    private static final double notAppliedGroupingPenaltyKoeficient = 0.1;

    private final LocalDate month;
    private final List<UserActive> activeUsers;
    private final int numOfDutyUsers;
    private final int geneLength;            // number of days in the month
    private final double averageDutyTime;
    private final int[] dayHours;            // [day-of-month] -> duty hours
    private final boolean[] hasApplication;  // [userIdx] -> submitted an application
    private final boolean[] hasAppDays;      // [userIdx] -> application has >0 days
    private final boolean[] groupingActive;  // [userIdx] -> grouping penalty applies
    private final double[] groupingKoef;     // [userIdx] -> grouping penalty weight
    private final boolean[][] wantedDay;     // [userIdx][day-of-month] -> wanted
    private final boolean[][] notWantedDay;  // [userIdx][day-of-month] -> not wanted
    private final double mutationRate;       // derived: 1 / geneLength

    GaContext(LocalDate month, List<UserActive> activeUsers, List<UserApplication> userApplications,
            Map<LocalDate, Integer> dayHoursMap) {

        this.month = month;
        this.activeUsers = activeUsers;
        this.numOfDutyUsers = activeUsers.size();
        this.geneLength = month.lengthOfMonth();

        Map<Long, Integer> idToIdx = new HashMap<Long, Integer>();
        for (int i = 0; i < numOfDutyUsers; i++) {
            idToIdx.put(activeUsers.get(i).getUser().getId(), i);
        }

        this.dayHours = new int[geneLength + 1];
        int hoursSum = 0;
        for (int d = 1; d <= geneLength; d++) {
            int h = hoursForDay(LocalDate.of(month.getYear(), month.getMonth(), d), dayHoursMap);
            dayHours[d] = h;
            hoursSum += h;
        }
        this.averageDutyTime = numOfDutyUsers == 0 ? 0 : (double) hoursSum / numOfDutyUsers;

        this.hasApplication = new boolean[numOfDutyUsers];
        this.hasAppDays = new boolean[numOfDutyUsers];
        this.groupingActive = new boolean[numOfDutyUsers];
        this.groupingKoef = new double[numOfDutyUsers];
        this.wantedDay = new boolean[numOfDutyUsers][geneLength + 1];
        this.notWantedDay = new boolean[numOfDutyUsers][geneLength + 1];

        // Users without an application get a soft preference to have their
        // duties grouped together (matching the previous behaviour).
        for (int i = 0; i < numOfDutyUsers; i++) {
            groupingActive[i] = true;
            groupingKoef[i] = notAppliedGroupingPenaltyKoeficient;
        }

        for (UserApplication uap : userApplications) {
            Integer idxObj = idToIdx.get(uap.getUser().getId());
            if (idxObj == null) continue; // application for a non-active user
            int idx = idxObj;

            hasApplication[idx] = true;
            boolean grouped = Boolean.TRUE.equals(uap.getGrouped());
            groupingActive[idx] = grouped;            // only group if requested
            groupingKoef[idx] = 1.0;

            Set<ApplicationDay> days = uap.getApplicationDays();
            if (days != null && !days.isEmpty()) {
                hasAppDays[idx] = true;
                for (ApplicationDay ad : days) {
                    LocalDate d = ad.getDay();
                    if (d == null) continue;
                    if (d.getYear() != month.getYear() || d.getMonthValue() != month.getMonthValue()) continue;
                    int dom = d.getDayOfMonth();
                    if (dom < 1 || dom > geneLength) continue;
                    Integer wanted = ad.getWantedDay();
                    if (wanted != null && wanted == 1) {
                        wantedDay[idx][dom] = true;
                    } else if (wanted != null && wanted == 0) {
                        notWantedDay[idx][dom] = true;
                    }
                }
            }
        }

        // Standard heuristic: on average one mutated gene per offspring.
        this.mutationRate = geneLength == 0 ? 0 : 1.0 / geneLength;
    }

    int geneLength() {
        return geneLength;
    }

    int numOfDutyUsers() {
        return numOfDutyUsers;
    }

    double mutationRate() {
        return mutationRate;
    }

    int dutyHours(int dayOfMonth) {
        return dayHours[dayOfMonth];
    }

    LocalDate month() {
        return month;
    }

    List<UserActive> activeUsers() {
        return activeUsers;
    }

    /**
     * Returns the hours for a given day, using the custom dayHoursMap if
     * available, otherwise falling back to defaults (8 for normal days, 16 for
     * weekends).
     */
    static int hoursForDay(LocalDate day, Map<LocalDate, Integer> dayHoursMap) {
        if (dayHoursMap != null && dayHoursMap.containsKey(day)) {
            return dayHoursMap.get(day);
        }
        if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return 16;
        }
        return 8;
    }

    /** Higher is better; 100000 is a perfect (penalty-free) schedule. */
    int fitness(Individual individual) {

        int n = numOfDutyUsers;
        int len = geneLength;

        int[] hoursPerUser = new int[n];
        int[] groups = new int[n];
        int[] lastDay = new int[n];
        boolean[] hasDay = new boolean[n];
        Arrays.fill(lastDay, -2);

        int hoursPenalty = 0;
        int preferredPenalty = 0;
        int groupingPenaltySum = 0;

        // Single pass over the days: tally hours, count contiguous groups, and
        // accumulate preferred-day penalties.
        for (int d = 1; d <= len; d++) {
            int u = individual.getSingleGene(d - 1);

            hoursPerUser[u] += dayHours[d];
            hasDay[u] = true;

            if (groupingActive[u]) {
                if (d > lastDay[u] + 1) {
                    groups[u]++;
                }
                lastDay[u] = d;
            }

            if (hasApplication[u] && hasAppDays[u]) {
                if (notWantedDay[u][d]) {
                    preferredPenalty += notWantedDayPenalty;
                }
                if (!wantedDay[u][d]) {
                    preferredPenalty += notSelectedDayPenalty;
                }
            }
        }

        // EQUAL DUTY HOURS
        for (int i = 0; i < n; i++) {
            if (!hasDay[i]) {
                hoursPenalty += (int) (hoursDifferencePenalty * Math.abs(averageDutyTime));
            } else {
                hoursPenalty += (int) (hoursDifferencePenalty * Math.abs(averageDutyTime - hoursPerUser[i]));
            }
        }

        // DUTY DAYS IN CONTINUOUS (grouping)
        for (int i = 0; i < n; i++) {
            if (groupingActive[i] && hasDay[i] && groups[i] > 0) {
                groupingPenaltySum += (int) (groupingKoef[i] * groupingPenalty * (groups[i] - 1));
            }
        }

        if (individual.debug) {
            System.out.println("hours penalty: " + hoursPenalty);
            System.out.println("preferred-days penalty: " + preferredPenalty);
            System.out.println("grouping penalty: " + groupingPenaltySum);
        }

        return 100000 - (hoursPenalty + preferredPenalty + groupingPenaltySum);
    }
}
