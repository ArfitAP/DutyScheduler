package com.duty.scheduler.schedulers;

import java.util.concurrent.ThreadLocalRandom;

/**
 * A candidate schedule.
 *
 * Encoding: one integer gene per day of the month. The value of gene {@code d}
 * is the index (in {@code [0, numOfDutyUsers)}) of the user assigned to day
 * {@code d + 1}. This direct, integer-valued encoding replaces the previous
 * 5-bits-per-day representation, which suffered from modulo bias (some users
 * being systematically more likely to be picked) and could not address rooms
 * with more than 32 active users.
 *
 * <p>Each individual references the {@link GaContext} describing the run it
 * belongs to (gene length, user count, fitness function), so no per-run state
 * is read from shared static fields.
 */
public class Individual {

    private final GaContext ctx;
    private final int[] genes;
    private int fitness;
    private boolean evaluated;

    public boolean debug = false;

    /** Creates a random individual for the given run. */
    public Individual(GaContext ctx) {
        this(ctx, true);
    }

    /**
     * @param randomize when {@code false} the genes are left at 0 (used for
     *                  offspring whose genes are about to be overwritten by
     *                  crossover, avoiding wasted random generation).
     */
    public Individual(GaContext ctx, boolean randomize) {
        this.ctx = ctx;
        this.genes = new int[ctx.geneLength()];
        if (randomize) {
            int n = ctx.numOfDutyUsers();
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            for (int i = 0; i < genes.length; i++) {
                genes[i] = rnd.nextInt(n);
            }
        }
    }

    protected int getSingleGene(int index) {
        return genes[index];
    }

    protected void setSingleGene(int index, int value) {
        genes[index] = value;
        evaluated = false;
    }

    public int getFitness() {
        if (!evaluated) {
            fitness = ctx.fitness(this);
            evaluated = true;
        }
        return fitness;
    }

    public void setFitness(int fitness) {
        this.fitness = fitness;
        this.evaluated = true;
    }

    public int getDefaultGeneLength() {
        return genes.length;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < genes.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(genes[i]);
        }
        return sb.toString();
    }

}
