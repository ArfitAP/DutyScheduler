package com.duty.scheduler.schedulers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;

import com.duty.scheduler.models.Room;
import com.duty.scheduler.models.Schedule;
import com.duty.scheduler.models.User;
import com.duty.scheduler.models.UserActive;
import com.duty.scheduler.models.UserApplication;
import com.duty.scheduler.models.UserDuty;
import com.duty.scheduler.repository.ScheduleRepository;
import com.duty.scheduler.repository.UserDutyRepository;
import com.duty.scheduler.services.DBStatus;

/**
 * Genetic-algorithm duty scheduler.
 *
 * <p>All per-run problem data lives in a {@link GaContext} built per
 * {@code generateSchedule} call, and every other field here is instance state.
 * Each request therefore gets a fully isolated scheduler, so concurrent
 * generations (the service runs each one on its own thread) no longer share or
 * corrupt mutable state.
 */
public class GeneticAlgorithmScheduler implements IScheduler {

    // ---- GA hyperparameters (per-instance config, sensible defaults) ----
    // uniformRate    : per-gene probability of inheriting from the first parent.
    // mutationRate   : per-gene mutation probability; set per run to 1/geneLength
    //                  (the standard "~one mutated gene per offspring" heuristic).
    // tournamentSize : selection pressure (higher = greedier). 3-5 is typical.
    // populationSize : 100-300 is ample for a ~31-gene chromosome.
    // These four can be overridden by the benchmark tool below.
    private double uniformRate = 0.5;
    private double mutationRate = 0.05;
    private int tournamentSize = 4;
    private int populationSize = 200;

    // ---- Fixed GA policy ------------------------------------------------
    // maxGenerations  : hard upper bound; early stopping usually halts well before.
    // stagnationLimit : stop a run once the best fitness has not improved for this
    //                   many consecutive generations (convergence detection).
    // algorithmRepetitions : independent restarts (run in parallel); best is kept.
    private static final boolean elitism = true;
    private static final int maxGenerations = 1000;
    private static final int stagnationLimit = 120;
    private static final int algorithmRepetitions = 3;

    // ---- Benchmark settings ---------------------------------------------
    private static final int benchmarkGenerationIterations = 300;
    private static final int benchmarkTestsForSameParams = 10;

    // ---- Per-request inputs ---------------------------------------------
    private final ScheduleRepository scheduleRepository;
    private final UserDutyRepository userDutyRepository;
    private final LocalDate month;
    private final User generatedBy;
    private final Room room;
    private final List<UserActive> activeUsers;
    private final List<UserApplication> userApplications;
    private final Map<LocalDate, Integer> dayHoursMap;
    private final DBStatus dbStatus;

    public GeneticAlgorithmScheduler(LocalDate month, User generatedBy, Room room, List<UserActive> activeUsers,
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

    public void run() {

        try
        {
            dbStatus.setBusy(room.getId(), month.toString(), true);

            Schedule newSchedule = generateSchedule(month, generatedBy, room, activeUsers, userApplications, dayHoursMap);

            scheduleRepository.save(newSchedule);
            for(UserDuty duty : newSchedule.getUserDuties())
            {
                userDutyRepository.save(duty);
            }

            scheduleRepository.flush();
            userDutyRepository.flush();
        }
        catch (Exception e)
        {

        }

        dbStatus.setBusy(room.getId(), month.toString(), false);
    }


    public Schedule generateSchedule(LocalDate month, User generatedBy, Room room, List<UserActive> activeUsers, List<UserApplication> userApplications, Map<LocalDate, Integer> dayHoursMap)
    {
        try
        {
            // Build the immutable, per-run problem definition. Everything the
            // GA needs is derived here, once, and shared read-only across the
            // parallel restarts.
            GaContext ctx = new GaContext(month, activeUsers, userApplications, dayHoursMap);

            Schedule result = new Schedule(generatedBy, room, month, LocalDateTime.now(), true);

            if (ctx.numOfDutyUsers() == 0) {
                result.setUserDuties(new HashSet<UserDuty>());
                return result;
            }

            mutationRate = ctx.mutationRate();

            ////////  GA  //////////

            Individual best = runRepetitions(ctx);

            //////////////////////

            ////// decoding //////

            Set<UserDuty> userDuties = decodeIndividual(ctx, best, result);

            result.setUserDuties(userDuties);

            return result;
        }
        catch (Exception e)
        {
            e.printStackTrace();

            Schedule result = new Schedule(generatedBy, room, month, LocalDateTime.now(), false);
            result.setUserDuties(new HashSet<UserDuty>());
            return result;
        }

    }

    /**
     * Runs {@link #algorithmRepetitions} independent GA runs in parallel and
     * returns the fittest individual found across all of them. Each run only
     * reads the shared, immutable {@code ctx}, so this is thread-safe.
     */
    private Individual runRepetitions(GaContext ctx)
    {
        List<Individual> bests = IntStream.range(0, algorithmRepetitions)
                .parallel()
                .mapToObj(r -> runSingleGA(ctx))
                .toList();

        Individual best = bests.get(0);
        for (Individual ind : bests) {
            if (ind.getFitness() > best.getFitness()) {
                best = ind;
            }
        }
        return best;
    }

    /**
     * A single GA run with convergence-based early stopping: it evolves the
     * population until the best fitness has not improved for
     * {@link #stagnationLimit} generations (or the hard cap is reached),
     * instead of always running a fixed, usually-excessive number of generations.
     */
    private Individual runSingleGA(GaContext ctx)
    {
        Population pop = new Population(ctx, populationSize, true);

        int bestFitness = pop.getFittest().getFitness();
        int stagnation = 0;
        int generationCount = 0;

        while (generationCount < maxGenerations && stagnation < stagnationLimit) {
            pop = evolvePopulation(ctx, pop);

            int f = pop.getFittest().getFitness();
            if (f > bestFitness) {
                bestFitness = f;
                stagnation = 0;
            } else {
                stagnation++;
            }
            generationCount++;
        }

        return pop.getFittest();
    }

    private Population evolvePopulation(GaContext ctx, Population pop) {
        int size = pop.getIndividuals().size();
        Population newPopulation = new Population(ctx, size, false);

        int elitismOffset = 0;
        if (elitism) {
            newPopulation.getIndividuals().add(pop.getFittest());
            elitismOffset = 1;
        }

        for (int i = elitismOffset; i < size; i++) {
            Individual indiv1 = tournamentSelection(pop);
            Individual indiv2 = tournamentSelection(pop);
            Individual newIndiv = crossover(ctx, indiv1, indiv2);
            mutate(ctx, newIndiv);
            newPopulation.getIndividuals().add(newIndiv);
        }

        return newPopulation;
    }

    private Individual crossover(GaContext ctx, Individual indiv1, Individual indiv2) {
        Individual newSol = new Individual(ctx, false);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();

        for (int i = 0; i < newSol.getDefaultGeneLength(); i++) {
            if (rnd.nextDouble() <= uniformRate) {
                newSol.setSingleGene(i, indiv1.getSingleGene(i));
            } else {
                newSol.setSingleGene(i, indiv2.getSingleGene(i));
            }
        }
        return newSol;
    }

    private void mutate(GaContext ctx, Individual indiv) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int n = ctx.numOfDutyUsers();
        for (int i = 0; i < indiv.getDefaultGeneLength(); i++) {
            if (rnd.nextDouble() <= mutationRate) {
                indiv.setSingleGene(i, rnd.nextInt(n));
            }
        }
    }

    private Individual tournamentSelection(Population pop) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        List<Individual> individuals = pop.getIndividuals();

        Individual fittest = null;
        for (int i = 0; i < tournamentSize; i++) {
            Individual candidate = individuals.get(rnd.nextInt(individuals.size()));
            if (fittest == null || candidate.getFitness() > fittest.getFitness()) {
                fittest = candidate;
            }
        }
        return fittest;
    }

    private Set<UserDuty> decodeIndividual(GaContext ctx, Individual individual, Schedule parentSchedule)
    {
        Set<UserDuty> userDuties = new HashSet<UserDuty>();
        List<UserActive> users = ctx.activeUsers();
        LocalDate month = ctx.month();

        for (int d = 1; d <= ctx.geneLength(); d++) {
            int userIdx = individual.getSingleGene(d - 1);
            User user = users.get(userIdx).getUser();
            LocalDate dutyDay = LocalDate.of(month.getYear(), month.getMonth(), d);
            userDuties.add(new UserDuty(user, parentSchedule, dutyDay, ctx.dutyHours(d)));
        }

        return userDuties;
    }


    /**
     * Development helper: grid-searches GA parameters and reports the average
     * fitness AND the average wall-clock time per configuration, so a good
     * speed/quality trade-off can be chosen. Not wired to any endpoint. Runs
     * single-threaded (sequential trials), so mutating the hyperparameter
     * fields between trials is safe here.
     */
    public Schedule benchmarkParameters(LocalDate month, User generatedBy, List<UserActive> activeUsers, List<UserApplication> userApplications)
    {
        try
        {
            GaContext ctx = new GaContext(month, activeUsers, userApplications, this.dayHoursMap);

            Schedule result = new Schedule(generatedBy, this.room, month, LocalDateTime.now(), false);
            result.setUserDuties(new HashSet<UserDuty>());

            if (ctx.numOfDutyUsers() == 0) {
                return result;
            }

            ////////  GA  //////////

            List<Double> uniformRates = List.of(0.4, 0.45, 0.5);
            List<Double> mutationsRates = List.of(0.5 / ctx.geneLength(), 1.0 / ctx.geneLength(), 2.0 / ctx.geneLength());
            List<Integer> tournamentSizes = List.of(3, 4, 5);
            List<Integer> populationSizes = List.of(100, 200, 300);

            double bestUni = uniformRate;
            double bestMut = mutationRate;
            int bestTour = tournamentSize;
            int bestPop = populationSize;
            double bestAvg = -Double.MAX_VALUE;

            for(Double uniRate : uniformRates)
            {
                uniformRate = uniRate;

                for(Double mutRate : mutationsRates)
                {
                    mutationRate = mutRate;

                    for(Integer tourSize : tournamentSizes)
                    {
                        tournamentSize = tourSize;

                        for(Integer popSize : populationSizes)
                        {
                            populationSize = popSize;

                            double totalScore = 0;
                            long totalNanos = 0;

                            for(int i = 0; i < benchmarkTestsForSameParams; i++)
                            {
                                long start = System.nanoTime();

                                Population myPop = new Population(ctx, populationSize, true);
                                int generationCount = 0;
                                while (generationCount < benchmarkGenerationIterations) {
                                    myPop = evolvePopulation(ctx, myPop);
                                    generationCount++;
                                }
                                int score = myPop.getFittest().getFitness();

                                totalNanos += System.nanoTime() - start;
                                totalScore += score;
                            }

                            double averageScore = totalScore / benchmarkTestsForSameParams;
                            double averageMillis = (totalNanos / benchmarkTestsForSameParams) / 1_000_000.0;

                            System.out.println("uniformRate: " + uniformRate + ", mutationRate: " + mutationRate
                                    + ", tournamentSize: " + tournamentSize + ", populationSize: " + populationSize
                                    + " -> score " + averageScore + " in " + String.format("%.1f", averageMillis) + " ms");

                            if(averageScore > bestAvg)
                            {
                                bestUni = uniRate;
                                bestMut = mutRate;
                                bestTour = tourSize;
                                bestPop = popSize;
                                bestAvg = averageScore;
                            }
                        }
                    }
                }
            }

            System.out.println();
            System.out.println("BEST AVG: " + bestAvg + " with params: uniformRate: " + bestUni + ", mutationRate: " + bestMut + ", tournamentSize: " + bestTour + ", populationSize: " + bestPop);

            // Leave the best-found parameters in place.
            uniformRate = bestUni;
            mutationRate = bestMut;
            tournamentSize = bestTour;
            populationSize = bestPop;

            return result;
        }
        catch (Exception e)
        {
            Schedule result = new Schedule(generatedBy, this.room, month, LocalDateTime.now(), false);
            result.setUserDuties(new HashSet<UserDuty>());
            return result;
        }
    }
}
