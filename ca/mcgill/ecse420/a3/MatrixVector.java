package ca.mcgill.ecse420.a3;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.RecursiveTask;

/**
 * Sequential and parallel matrix-vector multiplication, y = A x (Questions 4.1 and 4.2).
 *
 * <p>The parallel version uses the divide-and-conquer pattern of Chapter 16 in two nested
 * levels:
 *
 * <ol>
 *   <li><b>Rows (map).</b> Every y[i] depends only on row i of A, so the rows are independent. A
 *       {@link RowTask} for rows [lo, hi) splits the range in half and runs both halves in
 *       parallel, until a range has at most {@code rowThreshold} rows.
 *   <li><b>Dot product (reduce).</b> y[i] = sum over j of A[i][j] * x[j] is a sum of n terms. A
 *       {@link DotTask} for columns [lo, hi) splits the range in half, computes both partial sums
 *       in parallel and adds them, until a range has at most {@code colThreshold} columns.
 * </ol>
 *
 * <p>With both thresholds set to 1, each level is a balanced binary tree of depth about log2(n),
 * and the two trees are nested one after the other, so the critical path is Theta(log n) while
 * the total work stays Theta(n^2). Larger thresholds create fewer, bigger tasks, which in
 * practice runs faster because each task has a scheduling cost.
 *
 * <p>The tasks run on a {@link ForkJoinPool}. A thread that waits in {@code join()} runs other
 * queued tasks instead of blocking, so the pool needs only a fixed number of threads (normally
 * one per core) however many tasks are created.
 */
public final class MatrixVector {

  private MatrixVector() {
    // Static methods only.
  }

  /**
   * Multiplies an n x m matrix by a length-m vector on the calling thread (Question 4.1).
   *
   * @param a the matrix, as an array of rows of equal length
   * @param x the vector; its length must equal the number of columns of {@code a}
   * @return y = A x, of length n
   */
  public static double[] sequentialMultiply(double[][] a, double[] x) {
    checkDimensions(a, x);
    double[] y = new double[a.length];
    for (int i = 0; i < a.length; i++) {
      double sum = 0.0;
      double[] row = a[i];
      for (int j = 0; j < x.length; j++) {
        sum += row[j] * x[j];
      }
      y[i] = sum;
    }
    return y;
  }

  /**
   * Multiplies a matrix by a vector in parallel (Question 4.2).
   *
   * @param a the matrix, as an array of rows of equal length
   * @param x the vector; its length must equal the number of columns of {@code a}
   * @param pool the pool that runs the tasks; its parallelism is the number of threads used
   * @param rowThreshold a row range with at most this many rows is not split further (at least 1)
   * @param colThreshold a dot product over at most this many columns is computed sequentially (at
   *     least 1); a value of at least the number of columns turns off splitting the dot product
   * @return y = A x, of length n
   */
  public static double[] parallelMultiply(
      double[][] a, double[] x, ForkJoinPool pool, int rowThreshold, int colThreshold) {
    checkDimensions(a, x);
    if (rowThreshold < 1 || colThreshold < 1) {
      throw new IllegalArgumentException("thresholds must be at least 1");
    }
    double[] y = new double[a.length];
    pool.invoke(new RowTask(a, x, y, 0, a.length, rowThreshold, colThreshold));
    return y;
  }

  /** Computes y[lo..hi) by splitting the row range in half until it is small enough. */
  private static final class RowTask extends RecursiveAction {
    private static final long serialVersionUID = 1L;

    private final double[][] a;
    private final double[] x;
    private final double[] y;
    private final int lo;
    private final int hi;
    private final int rowThreshold;
    private final int colThreshold;

    RowTask(
        double[][] a, double[] x, double[] y, int lo, int hi, int rowThreshold, int colThreshold) {
      this.a = a;
      this.x = x;
      this.y = y;
      this.lo = lo;
      this.hi = hi;
      this.rowThreshold = rowThreshold;
      this.colThreshold = colThreshold;
    }

    @Override
    protected void compute() {
      if (hi - lo > rowThreshold) {
        int mid = (lo + hi) >>> 1;
        RowTask left = new RowTask(a, x, y, lo, mid, rowThreshold, colThreshold);
        RowTask right = new RowTask(a, x, y, mid, hi, rowThreshold, colThreshold);
        left.fork(); // Lets another thread take the left half...
        right.compute(); // ...while this thread does the right half itself.
        left.join();
        return;
      }
      // Leaf: each row writes only its own y[i], so leaves never interfere with each other.
      for (int i = lo; i < hi; i++) {
        if (x.length > colThreshold) {
          y[i] = new DotTask(a[i], x, 0, x.length, colThreshold).compute();
        } else {
          y[i] = dot(a[i], x, 0, x.length);
        }
      }
    }
  }

  /** Computes the partial dot product row[lo..hi) . x[lo..hi) as a parallel sum. */
  private static final class DotTask extends RecursiveTask<Double> {
    private static final long serialVersionUID = 1L;

    private final double[] row;
    private final double[] x;
    private final int lo;
    private final int hi;
    private final int colThreshold;

    DotTask(double[] row, double[] x, int lo, int hi, int colThreshold) {
      this.row = row;
      this.x = x;
      this.lo = lo;
      this.hi = hi;
      this.colThreshold = colThreshold;
    }

    @Override
    protected Double compute() {
      if (hi - lo <= colThreshold) {
        return dot(row, x, lo, hi);
      }
      int mid = (lo + hi) >>> 1;
      DotTask left = new DotTask(row, x, lo, mid, colThreshold);
      DotTask right = new DotTask(row, x, mid, hi, colThreshold);
      left.fork();
      double rightSum = right.compute();
      return left.join() + rightSum; // The "add" step of the reduction: constant time.
    }
  }

  /** Sequential partial dot product of row[lo..hi) and x[lo..hi). */
  private static double dot(double[] row, double[] x, int lo, int hi) {
    double sum = 0.0;
    for (int j = lo; j < hi; j++) {
      sum += row[j] * x[j];
    }
    return sum;
  }

  /**
   * Counts the tasks one call to {@link #parallelMultiply} creates for an n x n problem, without
   * running it. The count follows exactly the same splitting rules as the tasks.
   *
   * @param n matrix size
   * @param rowThreshold as in {@link #parallelMultiply}
   * @param colThreshold as in {@link #parallelMultiply}
   * @return {total tasks created, leaf tasks that do sequential work}
   */
  public static long[] countTasks(int n, int rowThreshold, int colThreshold) {
    long[] rowTree = treeSize(n, rowThreshold); // {nodes, leaves} of the row-splitting tree.
    if (n <= colThreshold) {
      return rowTree;
    }
    long[] dotTree = treeSize(n, colThreshold); // One such tree for every row.
    long total = rowTree[0] + (long) n * dotTree[0];
    // Row leaves now only start dot-product trees; the sequential work is in the dot leaves.
    long leaves = (long) n * dotTree[1];
    return new long[] {total, leaves};
  }

  /** Nodes and leaves of the binary tree that splits a range of {@code length} by halving. */
  private static long[] treeSize(int length, int threshold) {
    if (length <= threshold) {
      return new long[] {1, 1};
    }
    int half = length >>> 1;
    long[] left = treeSize(half, threshold);
    long[] right = treeSize(length - half, threshold);
    return new long[] {1 + left[0] + right[0], left[1] + right[1]};
  }

  /** Throws if the matrix is not rectangular or does not match the vector's length. */
  private static void checkDimensions(double[][] a, double[] x) {
    for (double[] row : a) {
      if (row.length != x.length) {
        throw new IllegalArgumentException("every row of A must have length x.length");
      }
    }
  }
}
