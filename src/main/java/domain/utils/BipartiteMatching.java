package domain.utils;

import blogspot.software_and_algorithms.stern_library.optimization.HungarianAlgorithm;

public class BipartiteMatching {

    public static int[] solve(double[][] costMatrix) {
        return new HungarianAlgorithm(costMatrix).execute();
    }
}