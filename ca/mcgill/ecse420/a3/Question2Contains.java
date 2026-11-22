package ca.mcgill.ecse420.a3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Tests for {@link FineList#contains(Object)} (Question 2.2).
 *
 * <p>Four tests are run on the list:
 *
 * <ol>
 *   <li><b>Sequential</b>: known adds and removes on one thread, including the boundaries next to
 *       the sentinels and an empty list.
 *   <li><b>Random vs. TreeSet</b>: 200,000 random add/remove/contains calls on one thread,
 *       compared call by call against {@link TreeSet} as a reference.
 *   <li><b>Concurrent stability</b>: reader threads call contains() while writer threads keep
 *       adding and removing other items. Items that are never removed must always be found, items
 *       that are never added must never be found, and no thread may deadlock.
 *   <li><b>Real-time order</b>: if add(x) returned before contains(x) started, contains(x) must
 *       return true; if remove(x) returned before contains(x) started, it must return false. This
 *       is the real-time condition of linearizability.
 * </ol>
 *
 * <p>The same tests are then run on two deliberately broken versions of contains() to show that
 * the tests catch mistakes.
 *
 * <p>Usage: {@code java ca.mcgill.ecse420.a3.Question2Contains}
 */
public final class Question2Contains {

  /** How long a concurrent test may run before it is reported as a deadlock. */
  private static final long TIMEOUT_MILLIS = 30_000;

  /** Number of reader and writer threads in the concurrent tests (each). */
  private static final int THREADS = 4;

  private Question2Contains() {
    // Entry point only, not meant to be instantiated.
  }

  // ---------------------------------------------------------------------------------------------
  // Test 1: sequential
  // ---------------------------------------------------------------------------------------------

  /** Returns the number of wrong answers from contains() in a fixed sequence of operations. */
  static long sequentialTest(FineList<Integer> list) {
    long errors = 0;

    // Empty list: nothing is present, including keys next to the sentinels.
    int[] probes = {0, 1, -1, 42, Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1};
    for (int probe : probes) {
      errors += expect(list.contains(probe), false);
    }

    // Add the even numbers 0..998.
    for (int i = 0; i < 1000; i += 2) {
      list.add(i);
    }
    for (int i = -10; i < 1010; i++) {
      boolean present = i >= 0 && i < 1000 && i % 2 == 0;
      errors += expect(list.contains(i), present);
    }

    // Remove the multiples of 4; only numbers that are 2 mod 4 remain.
    for (int i = 0; i < 1000; i += 4) {
      list.remove(i);
    }
    for (int i = 0; i < 1000; i++) {
      errors += expect(list.contains(i), i % 4 == 2);
    }

    // Items next to the sentinels.
    list.add(Integer.MIN_VALUE + 1);
    list.add(Integer.MAX_VALUE - 1);
    errors += expect(list.contains(Integer.MIN_VALUE + 1), true);
    errors += expect(list.contains(Integer.MAX_VALUE - 1), true);

    // contains() must not change the set: asking twice gives the same answer.
    errors += expect(list.contains(2), true);
    errors += expect(list.contains(2), true);
    errors += expect(list.contains(4), false);
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Test 2: random operations compared with TreeSet
  // ---------------------------------------------------------------------------------------------

  /** Returns how many contains() answers disagree with TreeSet over random operations. */
  static long randomVsTreeSetTest(FineList<Integer> list) {
    TreeSet<Integer> reference = new TreeSet<>();
    Random random = new Random(420); // Fixed seed so the run can be repeated.
    long errors = 0;
    for (int op = 0; op < 200_000; op++) {
      int item = random.nextInt(2_000) - 1_000;
      switch (random.nextInt(3)) {
        case 0 -> {
          list.add(item);
          reference.add(item);
        }
        case 1 -> {
          list.remove(item);
          reference.remove(item);
        }
        default -> errors += expect(list.contains(item), reference.contains(item));
      }
    }
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Test 3: concurrent stability
  // ---------------------------------------------------------------------------------------------

  /**
   * Items are split by their value mod 3. Items that are 0 mod 3 are added first and never
   * removed; items that are 1 mod 3 are added and removed over and over by writer threads; items
   * that are 2 mod 3 are never added. Readers check the first and last group while the writers
   * change the list around them.
   *
   * @return number of wrong answers, or -1 if the run did not finish (deadlock)
   */
  static long concurrentStabilityTest(FineList<Integer> list) {
    final int range = 3_000;
    final int readsPerThread = 50_000;
    final int writesPerThread = 50_000;
    for (int i = 0; i < range; i += 3) {
      list.add(i); // The stable items, 0 mod 3.
    }
    AtomicLong errors = new AtomicLong();
    List<Runnable> tasks = new ArrayList<>();

    for (int t = 0; t < THREADS; t++) {
      tasks.add(
          () -> {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < writesPerThread; i++) {
              int churn = 3 * random.nextInt(range / 3) + 1; // 1 mod 3.
              if (random.nextBoolean()) {
                list.add(churn);
              } else {
                list.remove(churn);
              }
            }
          });
      tasks.add(
          () -> {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < readsPerThread; i++) {
              int stable = 3 * random.nextInt(range / 3); // 0 mod 3: always present.
              int absent = 3 * random.nextInt(range / 3) + 2; // 2 mod 3: never present.
              errors.addAndGet(expect(list.contains(stable), true));
              errors.addAndGet(expect(list.contains(absent), false));
            }
          });
    }
    if (!runAll(tasks)) {
      return -1;
    }

    // After all threads stop, the stable items are still all there and the absent ones are not.
    for (int i = 0; i < range; i++) {
      if (i % 3 == 0) {
        errors.addAndGet(expect(list.contains(i), true));
      } else if (i % 3 == 2) {
        errors.addAndGet(expect(list.contains(i), false));
      }
    }
    return errors.get();
  }

  // ---------------------------------------------------------------------------------------------
  // Test 4: real-time order
  // ---------------------------------------------------------------------------------------------

  /**
   * One writer adds 0, 1, 2, ... in order and publishes, after each add() returns, the largest
   * item added so far in a volatile field. Readers read that field and then call contains() on a
   * random item no larger than it: since that add() returned before contains() started,
   * contains() must return true. A second phase removes the items in order and checks that
   * contains() returns false for every item whose remove() has returned.
   *
   * @return number of wrong answers, or -1 if a phase did not finish (deadlock)
   */
  static long realTimeOrderTest(FineList<Integer> list) {
    final int items = 10_000;
    RealTimeState state = new RealTimeState();
    long errors = 0;

    // Phase 1: adds. Readers check that every item already added is found.
    List<Runnable> phase1 = new ArrayList<>();
    phase1.add(
        () -> {
          for (int i = 0; i < items; i++) {
            list.add(i);
            state.lastAdded = i; // Volatile write after add() returned.
          }
          state.done = true;
        });
    for (int t = 0; t < THREADS; t++) {
      phase1.add(
          () -> {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            while (!state.done) {
              int last = state.lastAdded; // Volatile read before contains() starts.
              if (last >= 0) {
                state.errors.addAndGet(expect(list.contains(random.nextInt(last + 1)), true));
              }
            }
          });
    }
    if (!runAll(phase1)) {
      return -1;
    }

    // Phase 2: removes. Readers check that every item already removed is gone.
    state.done = false;
    List<Runnable> phase2 = new ArrayList<>();
    phase2.add(
        () -> {
          for (int i = 0; i < items; i++) {
            list.remove(i);
            state.lastRemoved = i;
          }
          state.done = true;
        });
    for (int t = 0; t < THREADS; t++) {
      phase2.add(
          () -> {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            while (!state.done) {
              int last = state.lastRemoved;
              if (last >= 0) {
                state.errors.addAndGet(expect(list.contains(random.nextInt(last + 1)), false));
              }
            }
          });
    }
    if (!runAll(phase2)) {
      return -1;
    }
    errors += state.errors.get();
    return errors;
  }

  /** Shared state for the real-time order test. */
  private static final class RealTimeState {
    volatile int lastAdded = -1;
    volatile int lastRemoved = -1;
    volatile boolean done;
    final AtomicLong errors = new AtomicLong();
  }

  // ---------------------------------------------------------------------------------------------
  // Broken versions of contains(), used to check that the tests detect mistakes
  // ---------------------------------------------------------------------------------------------

  /** Off-by-one: walks while curr.key <= key, so it always steps past the item it looks for. */
  static final class OffByOneList extends FineList<Integer> {
    @Override
    public boolean contains(Integer item) {
      int key = item.hashCode();
      head.lock();
      Node pred = head;
      try {
        Node curr = pred.next;
        curr.lock();
        try {
          while (curr.key <= key) { // Bug: should be <.
            pred.unlock();
            pred = curr;
            curr = curr.next;
            curr.lock();
          }
          return curr.key == key;
        } finally {
          curr.unlock();
        }
      } finally {
        pred.unlock();
      }
    }
  }

  /** Lock leak: never releases pred when it returns, so other threads eventually block forever. */
  static final class LockLeakList extends FineList<Integer> {
    @Override
    public boolean contains(Integer item) {
      int key = item.hashCode();
      head.lock();
      Node pred = head;
      Node curr = pred.next;
      curr.lock();
      try {
        while (curr.key < key) {
          pred.unlock();
          pred = curr;
          curr = curr.next;
          curr.lock();
        }
        return curr.key == key;
      } finally {
        curr.unlock(); // Bug: pred.unlock() is missing.
      }
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Helpers and main
  // ---------------------------------------------------------------------------------------------

  /** Returns 1 if the answer is wrong, 0 if it is right. */
  private static long expect(boolean actual, boolean expected) {
    return actual == expected ? 0 : 1;
  }

  /**
   * Starts every task on its own thread at the same moment and waits for all of them.
   *
   * @return true if all finished before the timeout, false otherwise (possible deadlock)
   */
  private static boolean runAll(List<Runnable> tasks) {
    CountDownLatch startGate = new CountDownLatch(1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    List<Thread> threads = new ArrayList<>();
    for (Runnable task : tasks) {
      Thread thread =
          new Thread(
              () -> {
                try {
                  startGate.await();
                  task.run();
                } catch (Throwable t) {
                  failure.compareAndSet(null, t);
                }
              });
      thread.setDaemon(true); // A deadlocked thread must not keep the JVM alive.
      thread.start();
      threads.add(thread);
    }
    startGate.countDown();
    long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
    try {
      for (Thread thread : threads) {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining > 0) {
          thread.join(remaining);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    if (failure.get() != null) {
      throw new RuntimeException("A test thread failed", failure.get());
    }
    return threads.stream().noneMatch(Thread::isAlive);
  }

  /** A named test: takes a fresh list, returns the error count (-1 = deadlock). */
  private record Test(String name, java.util.function.ToLongFunction<FineList<Integer>> body) {}

  /**
   * Runs every test on fresh lists from {@code factory} and prints one row per test.
   *
   * @return true if every test passed
   */
  private static boolean runSuite(String name, Supplier<FineList<Integer>> factory) {
    List<Test> tests =
        List.of(
            new Test("sequential", Question2Contains::sequentialTest),
            new Test("random vs. TreeSet", Question2Contains::randomVsTreeSetTest),
            new Test("concurrent stability", Question2Contains::concurrentStabilityTest),
            new Test("real-time order", Question2Contains::realTimeOrderTest));

    System.out.printf("%ncontains() tests: %s%n", name);
    System.out.printf("%-22s %12s %10s %8s%n", "test", "wrong", "time(ms)", "result");
    boolean allPassed = true;
    for (Test test : tests) {
      long start = System.nanoTime();
      long errors = test.body().applyAsLong(factory.get());
      long millis = (System.nanoTime() - start) / 1_000_000;
      String verdict = errors < 0 ? "TIMEOUT" : (errors == 0 ? "PASS" : "FAIL");
      String wrong = errors < 0 ? "-" : String.format("%,d", errors);
      System.out.printf("%-22s %12s %10d %8s%n", test.name(), wrong, millis, verdict);
      allPassed &= errors == 0;
    }
    System.out.printf("Overall: %s%n", allPassed ? "PASS" : "FAIL");
    return allPassed;
  }

  /**
   * Runs the tests on the real list, then on the two broken versions.
   *
   * @param args unused
   */
  public static void main(String[] args) {
    System.out.println("Available processors: " + Runtime.getRuntime().availableProcessors());

    boolean finePassed = runSuite("FineList", FineList::new);
    boolean offByOnePassed = runSuite("OffByOneList (broken)", OffByOneList::new);
    boolean leakPassed = runSuite("LockLeakList (broken)", LockLeakList::new);

    boolean harnessOk = finePassed && !offByOnePassed && !leakPassed;
    System.out.printf(
        "%nSelf-check: %s%n",
        harnessOk
            ? "OK (FineList passed, both broken versions were caught)"
            : "PROBLEM (see the tables above)");
  }
}
