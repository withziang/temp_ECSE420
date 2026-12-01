package ca.mcgill.ecse420.a3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Supplier;

/**
 * Validation and timing for {@link MatrixVector} (Questions 4.1, 4.2 and 4.3).
 *
 * <p>With no arguments it runs the parts below. Part 1 is printed last, because its tiny test
 * matrices would otherwise make the JIT compiler optimise the inner loops for tiny sizes:
 *
 * <ol>
 *   <li>Correctness checks of the sequential and the parallel method.
 *   <li>Sequential vs. parallel for n = 1000, 2000, 4000 and 8000.
 *   <li>The effect of the number of threads (n = 4000).
 *   <li>The effect of the row threshold, i.e. the number of tasks (n = 4000).
 *   <li>The effect of also splitting the dot products (n = 4000).
 * </ol>
 *
 * <p>Every time is the median of {@value #RUNS} runs after {@value #WARMUP_RUNS} warm-up runs
 * (the warm-up runs let the JIT compiler finish compiling the code before measuring).
 *
 * <p>Usage: {@code java ca.mcgill.ecse420.a3.Question4MatrixVector} for everything, or {@code
 * java ca.mcgill.ecse420.a3.Question4MatrixVector n rowThreshold [colThreshold]} to time a single
 * configuration with all available cores. For n = 8000 the JVM needs about 1 GB of heap.
 */
public final class Question4MatrixVector {

  /** Runs before measuring, so the JIT compiler has optimised the code. */
  private static final int WARMUP_RUNS = 10;

  /** Measured runs; the median is reported. */
  private static final int RUNS = 25;

  /** The problem size the assignment asks for. */
  private static final int MAIN_SIZE = 4000;

  /**
   * Parts 2 and 3 use row threshold n / ROW_SPLITS, i.e. ROW_SPLITS leaf tasks (500 rows each for
   * n = 4000). Part 4 shows how this value was chosen.
   */
  private static final int ROW_SPLITS = 8;

  private Question4MatrixVector() {
    // Entry point only, not meant to be instantiated.
  }

  // ---------------------------------------------------------------------------------------------
  // Part 1: correctness
  // ---------------------------------------------------------------------------------------------

  /**
   * Checks both methods against results known in advance.
   *
   * @return true if every check passed
   */
  static boolean validate(ForkJoinPool pool) {
    boolean ok = true;

    // 1. Small example worked out by hand.
    double[][] a = {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}};
    double[] alternating = {1, 0, -1};
    double[] allOnes = {1, 1, 1};
    double[] expectedAlternating = {-2, -2, -2}; // Column 1 minus column 3, in every row.
    double[] expectedRowSums = {6, 15, 24};
    ok &= check("3x3 by hand, x = (1, 0, -1)",
        equal(MatrixVector.sequentialMultiply(a, alternating), expectedAlternating));
    ok &= check("3x3 by hand, x = (1, 1, 1)",
        equal(MatrixVector.sequentialMultiply(a, allOnes), expectedRowSums));
    ok &= check("3x3 by hand, parallel",
        equal(MatrixVector.parallelMultiply(a, alternating, pool, 1, 1), expectedAlternating));

    // 2. Identity matrix: I x = x.
    Random random = new Random(420);
    int n = 500;
    double[][] identity = new double[n][n];
    for (int i = 0; i < n; i++) {
      identity[i][i] = 1.0;
    }
    double[] x = randomVector(n, random);
    ok &= check("identity, sequential", equal(MatrixVector.sequentialMultiply(identity, x), x));
    ok &= check("identity, parallel",
        equal(MatrixVector.parallelMultiply(identity, x, pool, 1, 1), x));

    // 3. Closed form: A[i][j] = i + j and x = all ones gives y[i] = n*i + n(n-1)/2. All values
    //    are integers far below 2^53, so the double results are exact in any summation order.
    n = 1000;
    double[][] sumMatrix = new double[n][n];
    double[] ones = new double[n];
    double[] expected = new double[n];
    Arrays.fill(ones, 1.0);
    for (int i = 0; i < n; i++) {
      for (int j = 0; j < n; j++) {
        sumMatrix[i][j] = i + j;
      }
      expected[i] = (double) n * i + n * (n - 1) / 2.0;
    }
    ok &= check("A[i][j] = i + j, sequential",
        equal(MatrixVector.sequentialMultiply(sumMatrix, ones), expected));
    ok &= check("A[i][j] = i + j, parallel (1, 1)",
        equal(MatrixVector.parallelMultiply(sumMatrix, ones, pool, 1, 1), expected));
    ok &= check("A[i][j] = i + j, parallel (64, 7)",
        equal(MatrixVector.parallelMultiply(sumMatrix, ones, pool, 64, 7), expected));

    // 4. Random matrices: parallel matches sequential for many sizes and thresholds, including
    //    sizes that do not split evenly. Splitting a dot product changes the order of the
    //    additions, so the results are compared with a small relative tolerance.
    int[] sizes = {1, 2, 3, 7, 100, 999, 1000, 1001};
    int noSplit = Integer.MAX_VALUE;
    int[][] thresholds = {{1, 1}, {1, 4}, {7, 3}, {16, noSplit}, {noSplit, noSplit}};
    int compared = 0;
    double worst = 0.0;
    for (int size : sizes) {
      double[][] m = randomMatrix(size, random);
      double[] v = randomVector(size, random);
      double[] reference = MatrixVector.sequentialMultiply(m, v);
      for (int[] t : thresholds) {
        double[] result = MatrixVector.parallelMultiply(m, v, pool, t[0], t[1]);
        worst = Math.max(worst, maxRelativeError(result, reference));
        compared++;
      }
    }
    String name = String.format(
        "random, parallel vs. sequential (%d cases, worst rel. error %.1e)", compared, worst);
    ok &= check(name, worst <= 1e-9);
    return ok;
  }

  // ---------------------------------------------------------------------------------------------
  // Parts 2 to 5: timing
  // ---------------------------------------------------------------------------------------------

  /** Part 2: sequential vs. parallel for several sizes. */
  static void sizeExperiment(ForkJoinPool pool) {
    System.out.printf("%nPart 2: sequential vs. parallel (%d threads, row threshold n / %d)%n",
        pool.getParallelism(), ROW_SPLITS);
    System.out.printf("%8s %10s %16s %14s %9s%n", "n", "tasks", "sequential(ms)", "parallel(ms)",
        "speedup");
    for (int n : new int[] {1000, 2000, 4000, 8000}) {
      double[][] a = randomMatrix(n, new Random(n));
      double[] x = randomVector(n, new Random(n + 1));
      double seq = medianMillis(() -> MatrixVector.sequentialMultiply(a, x));
      int rowThreshold = n / ROW_SPLITS;
      double par = medianMillis(
          () -> MatrixVector.parallelMultiply(a, x, pool, rowThreshold, n));
      long tasks = MatrixVector.countTasks(n, rowThreshold, n)[0];
      System.out.printf("%8d %10d %16.2f %14.2f %9.2f%n", n, tasks, seq, par, seq / par);
    }
  }

  /** Part 3: the effect of the number of threads, n = 4000. */
  static void threadExperiment(double[][] a, double[] x, double seq) {
    int cores = Runtime.getRuntime().availableProcessors();
    List<Integer> counts = new ArrayList<>();
    for (int p = 1; p < cores; p *= 2) {
      counts.add(p);
    }
    counts.add(cores);
    counts.add(2 * cores); // More threads than cores, to show there is no gain.

    int rowThreshold = MAIN_SIZE / ROW_SPLITS;
    System.out.printf("%nPart 3: number of threads (n = %d, row threshold %d)%n", MAIN_SIZE,
        rowThreshold);
    System.out.printf("%8s %14s %9s%n", "threads", "parallel(ms)", "speedup");
    for (int p : counts) {
      ForkJoinPool pool = new ForkJoinPool(p);
      double par = medianMillis(
          () -> MatrixVector.parallelMultiply(a, x, pool, rowThreshold, MAIN_SIZE));
      pool.shutdown();
      System.out.printf("%8d %14.2f %9.2f%n", p, par, seq / par);
    }
  }

  /** Part 4: the effect of the row threshold (number of tasks), n = 4000. */
  static void rowThresholdExperiment(ForkJoinPool pool, double[][] a, double[] x, double seq) {
    System.out.printf("%nPart 4: row threshold, dot products not split (n = %d, %d threads)%n",
        MAIN_SIZE, pool.getParallelism());
    System.out.printf("%14s %10s %12s %14s %9s%n", "row threshold", "tasks", "leaf tasks",
        "parallel(ms)", "speedup");
    for (int t = MAIN_SIZE; t >= 1; t = t == 2 ? 1 : (t + 1) / 2) {
      final int threshold = t;
      long[] tasks = MatrixVector.countTasks(MAIN_SIZE, threshold, MAIN_SIZE);
      double par = medianMillis(
          () -> MatrixVector.parallelMultiply(a, x, pool, threshold, MAIN_SIZE));
      System.out.printf("%14d %10d %12d %14.2f %9.2f%n", threshold, tasks[0], tasks[1], par,
          seq / par);
      if (t == 1) {
        break;
      }
    }
  }

  /** Part 5: also splitting each dot product (row threshold 1), n = 4000. */
  static void colThresholdExperiment(ForkJoinPool pool, double[][] a, double[] x, double seq) {
    System.out.printf("%nPart 5: column threshold, row threshold 1 (n = %d, %d threads)%n",
        MAIN_SIZE, pool.getParallelism());
    System.out.printf("%14s %12s %12s %14s %9s%n", "col threshold", "tasks", "leaf tasks",
        "parallel(ms)", "speedup");
    for (int t : new int[] {MAIN_SIZE, 1000, 250, 63, 16, 4, 1}) {
      long[] tasks = MatrixVector.countTasks(MAIN_SIZE, 1, t);
      double par = medianMillis(() -> MatrixVector.parallelMultiply(a, x, pool, 1, t));
      System.out.printf("%14d %12d %12d %14.2f %9.2f%n", t, tasks[0], tasks[1], par, seq / par);
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Helpers and main
  // ---------------------------------------------------------------------------------------------

  /** Runs {@code work} WARMUP_RUNS times, then RUNS times, and returns the median time in ms. */
  private static double medianMillis(Supplier<double[]> work) {
    double checksum = 0.0; // Uses each result so the JIT cannot remove the work.
    for (int i = 0; i < WARMUP_RUNS; i++) {
      checksum += work.get()[0];
    }
    double[] times = new double[RUNS];
    for (int i = 0; i < RUNS; i++) {
      long start = System.nanoTime();
      double[] y = work.get();
      times[i] = (System.nanoTime() - start) / 1e6;
      checksum += y[y.length - 1];
    }
    if (Double.isNaN(checksum)) {
      System.out.println("(unexpected NaN)");
    }
    Arrays.sort(times);
    return times[RUNS / 2];
  }

  /** A size x size matrix with entries uniform in [-1, 1). */
  private static double[][] randomMatrix(int size, Random random) {
    double[][] m = new double[size][size];
    for (double[] row : m) {
      for (int j = 0; j < size; j++) {
        row[j] = 2 * random.nextDouble() - 1;
      }
    }
    return m;
  }

  /** A vector with entries uniform in [-1, 1). */
  private static double[] randomVector(int size, Random random) {
    double[] v = new double[size];
    for (int i = 0; i < size; i++) {
      v[i] = 2 * random.nextDouble() - 1;
    }
    return v;
  }

  /** True if both vectors hold exactly the same values. */
  private static boolean equal(double[] actual, double[] expected) {
    return Arrays.equals(actual, expected);
  }

  /** Largest |actual - expected| relative to the largest |expected| (at least 1). */
  private static double maxRelativeError(double[] actual, double[] expected) {
    double scale = 1.0;
    for (double e : expected) {
      scale = Math.max(scale, Math.abs(e));
    }
    double worst = 0.0;
    for (int i = 0; i < expected.length; i++) {
      worst = Math.max(worst, Math.abs(actual[i] - expected[i]) / scale);
    }
    return worst;
  }

  /** Prints one PASS/FAIL line and returns whether the check passed. */
  private static boolean check(String name, boolean passed) {
    System.out.printf("  %-70s %s%n", name, passed ? "PASS" : "FAIL");
    return passed;
  }

  /**
   * Runs all parts, or times one configuration if arguments are given.
   *
   * @param args none, or {@code n rowThreshold [colThreshold]}
   */
  public static void main(String[] args) {
    int cores = Runtime.getRuntime().availableProcessors();
    ForkJoinPool pool = new ForkJoinPool(cores);
    System.out.printf("Available processors: %d, ForkJoinPool threads: %d, max heap: %d MB%n",
        cores, pool.getParallelism(), Runtime.getRuntime().maxMemory() >> 20);

    if (args.length == 1 || args.length > 3) {
      System.out.println(
          "Usage: java ca.mcgill.ecse420.a3.Question4MatrixVector [n rowThreshold [colThreshold]]");
      pool.shutdown();
      return;
    }
    if (args.length >= 2) {
      int n = Integer.parseInt(args[0]);
      int rowThreshold = Integer.parseInt(args[1]);
      int colThreshold = args.length >= 3 ? Integer.parseInt(args[2]) : n;
      double[][] a = randomMatrix(n, new Random(n));
      double[] x = randomVector(n, new Random(n + 1));
      double seq = medianMillis(() -> MatrixVector.sequentialMultiply(a, x));
      double par = medianMillis(
          () -> MatrixVector.parallelMultiply(a, x, pool, rowThreshold, colThreshold));
      long[] tasks = MatrixVector.countTasks(n, rowThreshold, colThreshold);
      System.out.printf("n = %d, row threshold %d, col threshold %d, tasks %d%n", n, rowThreshold,
          colThreshold, tasks[0]);
      System.out.printf("sequential %.2f ms, parallel %.2f ms, speedup %.2f%n", seq, par,
          seq / par);
      pool.shutdown();
      return;
    }

    sizeExperiment(pool);

    double[][] a = randomMatrix(MAIN_SIZE, new Random(MAIN_SIZE));
    double[] x = randomVector(MAIN_SIZE, new Random(MAIN_SIZE + 1));
    double seq = medianMillis(() -> MatrixVector.sequentialMultiply(a, x));
    System.out.printf("%nSequential time for n = %d: %.2f ms (baseline for parts 3-5)%n",
        MAIN_SIZE, seq);
    threadExperiment(a, x, seq);
    rowThresholdExperiment(pool, a, x, seq);
    colThresholdExperiment(pool, a, x, seq);

    // The correctness checks run last on purpose: they use tiny matrices, and running them first
    // would make the JIT compiler optimise the inner loops for tiny sizes, slowing the timings.
    System.out.println("\nPart 1: correctness");
    boolean valid = validate(pool);
    System.out.printf("Correctness: %s%n", valid ? "PASS" : "FAIL");
    pool.shutdown();
  }
}
