package com.duty.scheduler.schedulers;

import java.util.ArrayList;
import java.util.List;

public class Population {

    private final GaContext ctx;
    private List<Individual> individuals;

    public Population(GaContext ctx, int size, boolean createNew) {
        this.ctx = ctx;
        individuals = new ArrayList<>();
        if (createNew) {
            createNewPopulation(size);
        }
    }

    protected Individual getIndividual(int index) {
        return individuals.get(index);
    }

    protected Individual getFittest() {
        Individual fittest = individuals.get(0);
        for (int i = 0; i < individuals.size(); i++) {
            if (fittest.getFitness() <= getIndividual(i).getFitness()) {
                fittest = getIndividual(i);
            }
        }
        return fittest;
    }

    private void createNewPopulation(int size) {
        for (int i = 0; i < size; i++) {
            individuals.add(new Individual(ctx));
        }
    }

    public List<Individual> getIndividuals() {
        return individuals;
    }

    public void setIndividuals(List<Individual> individuals) {
        this.individuals = individuals;
    }

}
