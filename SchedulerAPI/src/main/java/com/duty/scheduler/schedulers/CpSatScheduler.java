package com.duty.scheduler.schedulers;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.duty.scheduler.models.ApplicationDay;
import com.duty.scheduler.models.Room;
import com.duty.scheduler.models.Schedule;
import com.duty.scheduler.models.User;
import com.duty.scheduler.models.UserActive;
import com.duty.scheduler.models.UserApplication;
import com.duty.scheduler.models.UserDuty;
import com.duty.scheduler.repository.ScheduleRepository;
import com.duty.scheduler.repository.UserDutyRepository;
import com.duty.scheduler.services.DBStatus;
import com.google.ortools.Loader;
import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolver;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearArgument;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;

/**
 * Constraint-programming duty scheduler built on Google OR-Tools CP-SAT.
 *
 * <p>This is an alternative {@link IScheduler} implementation to
 * {@link GeneticAlgorithmScheduler}. It optimises the <em>same</em> objective
 * (identical soft-constraint weights), but instead of a stochastic search it
 * builds an exact model and lets the CP-SAT solver find a provably optimal (or,
 * if the time limit is hit, a best-effort feasible) assignment.
 *
 * <p>Model:
 * <ul>
 *   <li>Boolean {@code x[d][u]} = user {@code u} is on duty on day {@code d+1}.</li>
 *   <li>Hard constraint: exactly one user per day.</li>
 *   <li>Soft (objective) terms, mirroring the genetic scheduler:
 *     <ul>
 *       <li>equal hours: {@code 1000 * |averageDutyTime - userHours|};</li>
 *       <li>preferred days: penalties for assigning not-wanted / not-selected days;</li>
 *       <li>grouping: penalty per extra non-contiguous block of duty days.</li>
 *     </ul>
 *   </li>
 * </ul>
 *
 * <p>Because {@code averageDutyTime = hoursInMonth / numUsers} is fractional and
 * CP-SAT works over integers, the entire objective is scaled by {@code numUsers}
 * (which does not change the optimum). The reported objective value is therefore
 * {@code numUsers} times the genetic scheduler's penalty sum.
 */
public class CpSatScheduler implements IScheduler {

    // Same soft-constraint weights as GeneticAlgorithmScheduler, so both
    // implementations optimise the same objective and are directly comparable.
    private static final int hoursDifferencePenalty = 1000;
    private static final int notSelectedDayPenalty = 6000;
    private static final int notWantedDayPenalty = 100000;
    private static final int groupingPenalty = 5500;
    private static final double notAppliedGroupingPenaltyKoeficient = 0.1;

    // Time budget for the solver. This objective is soft-constraint-heavy with a
    // large plateau of equivalent optima (many "equal-hours" arrangements score
    // identically), so CP-SAT typically finds an optimal-quality solution within
    // the first second but can take much longer to *prove* optimality on highly
    // symmetric inputs. We therefore cap the search and return the best solution
    // found; on less symmetric real-world inputs it often proves optimality well
    // within this budget.
    private static final double maxSolveSeconds = 10.0;

    private static volatile boolean nativesLoaded = false;

    private final ScheduleRepository scheduleRepository;
    private final UserDutyRepository userDutyRepository;
    private final LocalDate month;
    private final User generatedBy;
    private final Room room;
    private final List<UserActive> activeUsers;
    private final List<UserApplication> userApplications;
    private final Map<LocalDate, Integer> dayHoursMap;
    private final DBStatus dbStatus;

    public CpSatScheduler(LocalDate month, User generatedBy, Room room, List<UserActive> activeUsers,
            List<UserApplication> userApplications, Map<LocalDate, Integer> dayHoursMap,
            ScheduleRepository scheduleRepository, UserDutyRepository userDutyRepository, DBStatus dbStatus) {

        this.month = month;
        this.generatedBy = generatedBy;
        this.room = room;
        this.activeUsers = activeUsers;
        this.userApplications = userApplications;
        this.dayHoursMap = dayHoursMap;
        this.scheduleRepository = scheduleRepository;
        this.userDutyRepository = userDutyRepository;
        this.dbStatus = dbStatus;
    }

    @Override
    public void run() {
        try {
            dbStatus.setBusy(room.getId(), month.toString(), true);

            Schedule newSchedule = generateSchedule(month, generatedBy, room, activeUsers, userApplications, dayHoursMap);

            scheduleRepository.save(newSchedule);
            for (UserDuty duty : newSchedule.getUserDuties()) {
                userDutyRepository.save(duty);
            }
            scheduleRepository.flush();
            userDutyRepository.flush();
        } catch (Exception e) {
        }

        dbStatus.setBusy(room.getId(), month.toString(), false);
    }

    private static synchronized void ensureNativesLoaded() {
        if (!nativesLoaded) {
            Loader.loadNativeLibraries();
            nativesLoaded = true;
        }
    }

    @Override
    public Schedule generateSchedule(LocalDate month, User generatedBy, Room room, List<UserActive> activeUsers,
            List<UserApplication> userApplications, Map<LocalDate, Integer> dayHoursMap) {
        try {
            ensureNativesLoaded();

            int n = activeUsers.size();
            int len = month.lengthOfMonth();

            Schedule result = new Schedule(generatedBy, room, month, LocalDateTime.now(), true);
            if (n == 0) {
                result.setUserDuties(new HashSet<UserDuty>());
                return result;
            }

            // ---- derive per-run data (kept independent of the GA implementation) ----
            int[] dayHours = new int[len]; // index d -> hours for day (d + 1)
            int hoursInMonth = 0;
            for (int d = 0; d < len; d++) {
                dayHours[d] = hoursForDay(LocalDate.of(month.getYear(), month.getMonth(), d + 1), dayHoursMap);
                hoursInMonth += dayHours[d];
            }

            Map<Long, Integer> idToIdx = new HashMap<Long, Integer>();
            for (int u = 0; u < n; u++) {
                idToIdx.put(activeUsers.get(u).getUser().getId(), u);
            }

            boolean[] hasApplication = new boolean[n];
            boolean[] hasAppDays = new boolean[n];
            boolean[] groupingActive = new boolean[n];
            double[] groupingKoef = new double[n];
            boolean[][] wantedDay = new boolean[n][len + 1];      // [user][day-of-month]
            boolean[][] notWantedDay = new boolean[n][len + 1];

            for (int u = 0; u < n; u++) {
                groupingActive[u] = true; // soft preference to group everyone, as in the GA
                groupingKoef[u] = notAppliedGroupingPenaltyKoeficient;
            }
            for (UserApplication uap : userApplications) {
                Integer idxObj = idToIdx.get(uap.getUser().getId());
                if (idxObj == null) continue;
                int idx = idxObj;
                hasApplication[idx] = true;
                boolean grouped = Boolean.TRUE.equals(uap.getGrouped());
                groupingActive[idx] = grouped;
                groupingKoef[idx] = 1.0;
                Set<ApplicationDay> days = uap.getApplicationDays();
                if (days != null && !days.isEmpty()) {
                    hasAppDays[idx] = true;
                    for (ApplicationDay ad : days) {
                        LocalDate d = ad.getDay();
                        if (d == null) continue;
                        if (d.getYear() != month.getYear() || d.getMonthValue() != month.getMonthValue()) continue;
                        int dom = d.getDayOfMonth();
                        if (dom < 1 || dom > len) continue;
                        Integer wanted = ad.getWantedDay();
                        if (wanted != null && wanted == 1) wantedDay[idx][dom] = true;
                        else if (wanted != null && wanted == 0) notWantedDay[idx][dom] = true;
                    }
                }
            }

            // ---- build the CP-SAT model ----
            CpModel model = new CpModel();

            BoolVar[][] x = new BoolVar[len][n];
            for (int d = 0; d < len; d++) {
                for (int u = 0; u < n; u++) {
                    x[d][u] = model.newBoolVar("x_" + d + "_" + u);
                }
                model.addExactlyOne(x[d]); // exactly one user per day (only hard constraint)
            }

            // Objective scaled by n: 1000*|avg - H_u| = (1000/n)*|hoursInMonth - n*H_u|.
            LinearExprBuilder objective = LinearExpr.newBuilder();

            // EQUAL DUTY HOURS (and keep each user's hours expression for reuse)
            LinearArgument[] userHours = new LinearArgument[n];
            for (int u = 0; u < n; u++) {
                LinearExprBuilder hoursU = LinearExpr.newBuilder();
                for (int d = 0; d < len; d++) {
                    hoursU.addTerm(x[d][u], dayHours[d]);
                }
                userHours[u] = hoursU.build();

                LinearExprBuilder deviation = LinearExpr.newBuilder();
                deviation.add((long) hoursInMonth);
                deviation.addTerm(userHours[u], -(long) n);

                IntVar absDeviation = model.newIntVar(0, (long) n * hoursInMonth, "absdev_" + u);
                model.addAbsEquality(absDeviation, deviation.build());
                objective.addTerm(absDeviation, hoursDifferencePenalty);
            }

            // SYMMETRY BREAKING: users who submitted no application are completely
            // interchangeable (identical cost structure). Without this, CP-SAT wastes
            // its time exploring equivalent relabelings and struggles to *prove*
            // optimality. Enforcing non-increasing total hours among them removes that
            // symmetry; an optimal solution respecting this ordering always exists.
            int previous = -1;
            for (int u = 0; u < n; u++) {
                if (hasApplication[u]) continue;
                if (previous != -1) {
                    model.addGreaterOrEqual(userHours[previous], userHours[u]);
                }
                previous = u;
            }

            // PREFERRED DUTY DAYS (only for users who actually submitted day preferences)
            for (int u = 0; u < n; u++) {
                if (!hasApplication[u] || !hasAppDays[u]) continue;
                for (int d = 0; d < len; d++) {
                    long coeff = 0;
                    if (notWantedDay[u][d + 1]) coeff += (long) n * notWantedDayPenalty;
                    if (!wantedDay[u][d + 1]) coeff += (long) n * notSelectedDayPenalty;
                    if (coeff != 0) objective.addTerm(x[d][u], coeff);
                }
            }

            // DUTY DAYS IN CONTINUOUS (grouping): koef * 5500 * (blocks - hasAnyDay)
            for (int u = 0; u < n; u++) {
                if (!groupingActive[u]) continue;
                long groupCoeff = Math.round(groupingKoef[u] * groupingPenalty) * (long) n;

                LinearExprBuilder anyDay = LinearExpr.newBuilder();
                for (int d = 0; d < len; d++) {
                    anyDay.addTerm(x[d][u], 1);

                    // start[d] >= x[d] - x[d-1]: a new contiguous block begins on day d.
                    // With a positive objective coefficient the solver pins start[d] to
                    // exactly that block-start indicator, so sum(start) = number of blocks.
                    BoolVar start = model.newBoolVar("start_" + d + "_" + u);
                    LinearExprBuilder diff = LinearExpr.newBuilder();
                    diff.addTerm(x[d][u], 1);
                    if (d > 0) diff.addTerm(x[d - 1][u], -1);
                    model.addGreaterOrEqual(start, diff.build());
                    objective.addTerm(start, groupCoeff);
                }

                // assigned = 1 only if the user has at least one duty day; subtracting it
                // makes a single contiguous block cost nothing (penalty starts at block #2).
                BoolVar assigned = model.newBoolVar("assigned_" + u);
                model.addLessOrEqual(assigned, anyDay.build());
                objective.addTerm(assigned, -groupCoeff);
            }

            model.minimize(objective.build());

            // ---- solve ----
            CpSolver solver = new CpSolver();
            solver.getParameters().setMaxTimeInSeconds(maxSolveSeconds);
            solver.getParameters().setNumWorkers(Math.max(1, Runtime.getRuntime().availableProcessors()));
            CpSolverStatus status = solver.solve(model);

            if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) {
                return invalidSchedule(generatedBy, room, month);
            }

            // ---- decode ----
            Set<UserDuty> userDuties = new HashSet<UserDuty>();
            for (int d = 0; d < len; d++) {
                for (int u = 0; u < n; u++) {
                    if (solver.booleanValue(x[d][u])) {
                        User user = activeUsers.get(u).getUser();
                        LocalDate dutyDay = LocalDate.of(month.getYear(), month.getMonth(), d + 1);
                        userDuties.add(new UserDuty(user, result, dutyDay, dayHours[d]));
                        break;
                    }
                }
            }
            result.setUserDuties(userDuties);
            return result;
        } catch (Exception e) {
            e.printStackTrace();
            return invalidSchedule(generatedBy, room, month);
        }
    }

    private static Schedule invalidSchedule(User generatedBy, Room room, LocalDate month) {
        Schedule result = new Schedule(generatedBy, room, month, LocalDateTime.now(), false);
        result.setUserDuties(new HashSet<UserDuty>());
        return result;
    }

    /**
     * Returns the hours for a given day, using the custom dayHoursMap if
     * available, otherwise falling back to defaults (8 for normal days, 16 for
     * weekends).
     */
    private static int hoursForDay(LocalDate day, Map<LocalDate, Integer> dayHoursMap) {
        if (dayHoursMap != null && dayHoursMap.containsKey(day)) {
            return dayHoursMap.get(day);
        }
        if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return 16;
        }
        return 8;
    }
}
