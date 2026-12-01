package ca.mcgill.ecse420.a3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.function.ToLongFunction;

/**
 * Tests for {@link BoundedArrayQueue} (Question 3.1).
 *
 * <p>Five tests are run on the queue:
 *
 * <ol>
 *   <li><b>Sequential FIFO</b>: one thread; items come out in the order they went in, including
 *       many times around the circular array, and the size is right at every step.
 *   <li><b>Blocking</b>: enq() on a full queue waits until a deq() makes room, and deq() on an
 *       empty queue waits until an enq() adds an item.
 *   <li><b>Two locks in parallel</b>: while the test thread holds the enqueue lock (as an
 *       enqueuer in the middle of enq() would), a deq() must still finish, and the other way
 *       round. This is the parallelism the two separate locks are meant to give.
 *   <li><b>Producers/consumers, capacity 1</b> and <b>capacity 8</b>: 4 producers each enqueue
 *       100,000 numbered items while 4 consumers dequeue them. Every item must come out exactly
 *       once (none lost, none duplicated), and each consumer must see each producer's items in
 *       increasing order (FIFO). A small capacity keeps the queue full or empty most of the time,
 *       so the waiting and waking code runs constantly.
 * </ol>
 *
 * <p>The same tests are then run on three deliberately broken queues to show that the tests catch
 * mistakes. Every test has a timeout, so a deadlock is reported as TIMEOUT instead of hanging, and
 * a test that throws an exception is reported as ERROR.
 *
 * <p>Usage: {@code java ca.mcgill.ecse420.a3.Question3Queue}
 */
public final class Question3Queue {

  /** How long a concurrent test may run before it is reported as a deadlock. */
  private static final long TIMEOUT_MILLIS = 20_000;

  /** How long a thread must stay blocked before we accept that it is waiting. */
  private static final long BLOCK_CHECK_MILLIS = 300;

  /** Number of producer threads and of consumer threads (each). */
  private static final int THREADS = 4;

  /** Items enqueued by each producer. */
  private static final int ITEMS_PER_PRODUCER = 100_000;

  private Question3Queue() {
    // Entry point only, not meant to be instantiated.
  }

  // ---------------------------------------------------------------------------------------------
  // Test 1: sequential FIFO
  // ---------------------------------------------------------------------------------------------

  /** Returns the number of wrong results in a fixed single-thread sequence. */
  static long sequentialTest(BoundedArrayQueue<Integer> queue) {
    long errors = 0;
    try {
      int capacity = queue.capacity();
      errors += expect(queue.size() == 0);

      // Fill to capacity, then drain: items come out in order.
      for (int i = 0; i < capacity; i++) {
        queue.enq(i);
        errors += expect(queue.size() == i + 1);
      }
      for (int i = 0; i < capacity; i++) {
        errors += expect(queue.deq() == i);
      }
      errors += expect(queue.size() == 0);

      // Enqueue 3, dequeue 2, many times: head and tail wrap around the array again and again
      // while the queue holds a varying number of items.
      int nextIn = 0;
      int nextOut = 0;
      for (int round = 0; round < 10_000; round++) {
        for (int k = 0; k < 3 && queue.size() < capacity; k++) {
          queue.enq(nextIn++);
        }
        for (int k = 0; k < 2 && queue.size() > 0; k++) {
          errors += expect(queue.deq() == nextOut++);
        }
        errors += expect(queue.size() == nextIn - nextOut);
      }
      while (queue.size() > 0) {
        errors += expect(queue.deq() == nextOut++);
      }
      errors += expect(nextIn == nextOut);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return -1;
    }
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Test 2: blocking when full and when empty
  // ---------------------------------------------------------------------------------------------

  /**
   * Checks that enq() waits while the queue is full and deq() waits while it is empty, and that
   * each is woken up by the other.
   *
   * @return number of wrong results, or -1 if a waiting thread was never woken up
   */
  static long blockingTest(BoundedArrayQueue<Integer> queue) {
    long errors = 0;
    try {
      int capacity = queue.capacity();

      // Full queue: an extra enq() must wait, and finish once one deq() makes room.
      for (int i = 0; i < capacity; i++) {
        queue.enq(i);
      }
      Thread enqueuer = startDaemon(() -> queue.enq(-1));
      enqueuer.join(BLOCK_CHECK_MILLIS);
      errors += expect(enqueuer.isAlive()); // Still waiting: the queue is full.
      errors += expect(queue.size() == capacity);
      errors += expect(queue.deq() == 0); // Makes room...
      enqueuer.join(TIMEOUT_MILLIS); // ...so the enqueuer must finish.
      if (enqueuer.isAlive()) {
        return -1;
      }
      for (int i = 1; i < capacity; i++) {
        errors += expect(queue.deq() == i);
      }
      errors += expect(queue.deq() == -1); // The waiting item went in last.

      // Empty queue: deq() must wait, and finish once an enq() adds an item.
      AtomicReference<Integer> received = new AtomicReference<>();
      Thread dequeuer = startDaemon(() -> received.set(queue.deq()));
      dequeuer.join(BLOCK_CHECK_MILLIS);
      errors += expect(dequeuer.isAlive()); // Still waiting: the queue is empty.
      queue.enq(42);
      dequeuer.join(TIMEOUT_MILLIS);
      if (dequeuer.isAlive()) {
        return -1;
      }
      errors += expect(received.get() != null && received.get() == 42);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return -1;
    }
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Test 3: the two locks let enq() and deq() run at the same time
  // ---------------------------------------------------------------------------------------------

  /**
   * Holds one end's lock on the test thread and checks that an operation on the other end still
   * finishes. With a single lock, the second operation would wait. The queue is kept neither
   * empty nor full, because only those two transitions make one end take the other end's lock
   * (to wake up threads waiting there).
   *
   * @return number of operations that were blocked by the other end's lock (0 to 2)
   */
  static long twoLockTest(BoundedArrayQueue<Integer> queue) {
    long errors = 0;
    try {
      queue.enq(1);
      queue.enq(2); // Two items in a queue of capacity 4: one deq() or enq() keeps it in between.

      // Hold the enqueue lock, as an enqueuer in the middle of enq() would: deq() must finish.
      queue.enqLock.lock();
      Thread dequeuer;
      try {
        dequeuer = startDaemon(queue::deq);
        dequeuer.join(BLOCK_CHECK_MILLIS * 3);
        errors += expect(!dequeuer.isAlive());
      } finally {
        queue.enqLock.unlock();
      }
      dequeuer.join(TIMEOUT_MILLIS);

      // Hold the dequeue lock: enq() must finish.
      queue.deqLock.lock();
      Thread enqueuer;
      try {
        enqueuer = startDaemon(() -> queue.enq(3));
        enqueuer.join(BLOCK_CHECK_MILLIS * 3);
        errors += expect(!enqueuer.isAlive());
      } finally {
        queue.deqLock.unlock();
      }
      enqueuer.join(TIMEOUT_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return -1;
    }
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Test 4: producers and consumers
  // ---------------------------------------------------------------------------------------------

  /**
   * 4 producers each enqueue items {@code p * ITEMS_PER_PRODUCER + seq} for seq = 0, 1, 2, ...
   * while 4 consumers dequeue the same total number of items. Counts the items that were lost or
   * duplicated, the times a consumer saw a producer's items out of order, and any null returned by
   * deq().
   *
   * @return number of errors, or -1 if the run did not finish (deadlock or lost wake-up)
   */
  static long producerConsumerTest(BoundedArrayQueue<Integer> queue) {
    int total = THREADS * ITEMS_PER_PRODUCER;
    AtomicIntegerArray timesSeen = new AtomicIntegerArray(total);
    AtomicLong orderErrors = new AtomicLong();
    List<Interruptible> tasks = new ArrayList<>();

    for (int p = 0; p < THREADS; p++) {
      final int producer = p;
      tasks.add(
          () -> {
            for (int seq = 0; seq < ITEMS_PER_PRODUCER; seq++) {
              queue.enq(producer * ITEMS_PER_PRODUCER + seq);
            }
          });
    }
    for (int c = 0; c < THREADS; c++) {
      tasks.add(
          () -> {
            int[] lastSeq = new int[THREADS]; // Last sequence number seen from each producer.
            Arrays.fill(lastSeq, -1);
            for (int i = 0; i < ITEMS_PER_PRODUCER; i++) {
              Integer dequeued = queue.deq();
              if (dequeued == null) {
                orderErrors.incrementAndGet(); // deq() returned an empty slot.
                continue;
              }
              int item = dequeued;
              timesSeen.incrementAndGet(item);
              int producer = item / ITEMS_PER_PRODUCER;
              int seq = item % ITEMS_PER_PRODUCER;
              if (seq <= lastSeq[producer]) {
                orderErrors.incrementAndGet(); // FIFO violated for this producer.
              }
              lastSeq[producer] = seq;
            }
          });
    }
    if (!runAll(tasks)) {
      return -1;
    }

    long errors = orderErrors.get();
    for (int item = 0; item < total; item++) {
      if (timesSeen.get(item) != 1) {
        errors++; // Lost (0) or duplicated (more than 1).
      }
    }
    errors += expect(queue.size() == 0);
    return errors;
  }

  // ---------------------------------------------------------------------------------------------
  // Broken queues, used to check that the tests detect mistakes
  // ---------------------------------------------------------------------------------------------

  /**
   * Checks "full" with if instead of while. After a wake-up, an enqueuer does not check again, so
   * when several enqueuers are woken together the later ones write into slots that still hold
   * items, which are then lost.
   */
  static final class IfNotWhileQueue extends BoundedArrayQueue<Integer> {
    IfNotWhileQueue(int capacity) {
      super(capacity);
    }

    @Override
    public void enq(Integer item) throws InterruptedException {
      boolean mustWakeDequeuers;
      enqLock.lock();
      try {
        if (size.get() == capacity) { // Bug: should be while.
          notFullCondition.await();
        }
        items[(int) (tail % capacity)] = item;
        tail++;
        mustWakeDequeuers = size.getAndIncrement() == 0;
      } finally {
        enqLock.unlock();
      }
      if (mustWakeDequeuers) {
        deqLock.lock();
        try {
          notEmptyCondition.signalAll();
        } finally {
          deqLock.unlock();
        }
      }
    }
  }

  /**
   * Wakes only one waiting dequeuer (signal instead of signalAll) when the queue stops being
   * empty. Later enqueues see a non-empty queue and send no signal, so the other dequeuers can
   * sleep forever while items wait in the queue: the lost wake-up problem from the textbook.
   */
  static final class SignalOneQueue extends BoundedArrayQueue<Integer> {
    SignalOneQueue(int capacity) {
      super(capacity);
    }

    @Override
    public void enq(Integer item) throws InterruptedException {
      boolean mustWakeDequeuers;
      enqLock.lock();
      try {
        while (size.get() == capacity) {
          notFullCondition.await();
        }
        items[(int) (tail % capacity)] = item;
        tail++;
        mustWakeDequeuers = size.getAndIncrement() == 0;
      } finally {
        enqLock.unlock();
      }
      if (mustWakeDequeuers) {
        deqLock.lock();
        try {
          notEmptyCondition.signal(); // Bug: should be signalAll().
        } finally {
          deqLock.unlock();
        }
      }
    }

    @Override
    public Integer deq() throws InterruptedException {
      Integer result;
      boolean mustWakeEnqueuers;
      deqLock.lock();
      try {
        while (size.get() == 0) {
          notEmptyCondition.await();
        }
        int slot = (int) (head % capacity);
        result = (Integer) items[slot];
        items[slot] = null;
        head++;
        mustWakeEnqueuers = size.getAndDecrement() == capacity;
      } finally {
        deqLock.unlock();
      }
      if (mustWakeEnqueuers) {
        enqLock.lock();
        try {
          notFullCondition.signal(); // Bug: should be signalAll().
        } finally {
          enqLock.unlock();
        }
      }
      return result;
    }
  }

  /**
   * Makes deq() also hold the enqueue lock, so the queue behaves as if it had one lock. It is
   * still correct when nobody has to wait, but enq() and deq() can no longer overlap, and a
   * dequeuer waiting on an empty queue keeps the enqueue lock, so no item can ever arrive.
   */
  static final class OneLockQueue extends BoundedArrayQueue<Integer> {
    OneLockQueue(int capacity) {
      super(capacity);
    }

    @Override
    public Integer deq() throws InterruptedException {
      enqLock.lock(); // Bug: the dequeuer should not need the enqueuer's lock.
      try {
        return super.deq();
      } finally {
        enqLock.unlock();
      }
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Helpers and main
  // ---------------------------------------------------------------------------------------------

  /** A task that may be interrupted while waiting on the queue. */
  @FunctionalInterface
  private interface Interruptible {
    void run() throws InterruptedException;
  }

  /** Returns 0 if the condition holds, 1 if it does not. */
  private static long expect(boolean condition) {
    return condition ? 0 : 1;
  }

  /** Starts {@code task} on a new daemon thread, so a stuck thread cannot keep the JVM alive. */
  private static Thread startDaemon(Interruptible task) {
    Thread thread =
        new Thread(
            () -> {
              try {
                task.run();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  /**
   * Starts every task on its own thread at the same moment and waits for all of them.
   *
   * @return true if all finished before the timeout, false otherwise (possible deadlock)
   */
  private static boolean runAll(List<Interruptible> tasks) {
    CountDownLatch startGate = new CountDownLatch(1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    List<Thread> threads = new ArrayList<>();
    for (Interruptible task : tasks) {
      Thread thread =
          new Thread(
              () -> {
                try {
                  startGate.await();
                  task.run();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                } catch (Throwable t) {
                  failure.compareAndSet(null, t);
                }
              });
      thread.setDaemon(true);
      thread.start();
      threads.add(thread);
    }
    startGate.countDown();
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS);
    try {
      for (Thread thread : threads) {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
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

  /**
   * Runs one test body on a daemon thread, so that a broken queue that blocks the test's own
   * calls (not only its worker threads) cannot hang the whole program.
   *
   * @return the test's error count, -1 if it did not finish in time, or -2 if it threw an
   *     exception (for example a broken queue returning null where a number was expected)
   */
  private static long runWithTimeout(
      ToLongFunction<BoundedArrayQueue<Integer>> body, BoundedArrayQueue<Integer> queue) {
    AtomicLong result = new AtomicLong(-1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread runner =
        new Thread(
            () -> {
              try {
                result.set(body.applyAsLong(queue));
              } catch (Throwable t) {
                failure.set(t);
              }
            });
    runner.setDaemon(true);
    runner.start();
    try {
      // The body's own concurrent phases already time out after TIMEOUT_MILLIS; allow for that.
      runner.join(2 * TIMEOUT_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return -1;
    }
    if (runner.isAlive()) {
      return -1;
    }
    return failure.get() != null ? -2 : result.get();
  }

  /** A named test, with the capacity of the fresh queue it runs on. */
  private record Test(
      String name, int capacity, ToLongFunction<BoundedArrayQueue<Integer>> body) {}

  /**
   * Runs every test on fresh queues from {@code factory} and prints one row per test.
   *
   * @return true if every test passed
   */
  private static boolean runSuite(String name, IntFunction<BoundedArrayQueue<Integer>> factory) {
    List<Test> tests =
        List.of(
            new Test("sequential FIFO", 5, Question3Queue::sequentialTest),
            new Test("blocking full/empty", 4, Question3Queue::blockingTest),
            new Test("two locks in parallel", 4, Question3Queue::twoLockTest),
            new Test("prod/cons, capacity 1", 1, Question3Queue::producerConsumerTest),
            new Test("prod/cons, capacity 8", 8, Question3Queue::producerConsumerTest));

    System.out.printf("%nQueue tests: %s%n", name);
    System.out.printf("%-24s %10s %10s %8s%n", "test", "errors", "time(ms)", "result");
    boolean allPassed = true;
    for (Test test : tests) {
      long start = System.nanoTime();
      long errors = runWithTimeout(test.body(), factory.apply(test.capacity()));
      long millis = (System.nanoTime() - start) / 1_000_000;
      String verdict = errors == -1 ? "TIMEOUT" : (errors == -2 ? "ERROR" : (errors == 0 ? "PASS"
          : "FAIL"));
      String shown = errors < 0 ? "-" : String.format("%,d", errors);
      System.out.printf("%-24s %10s %10d %8s%n", test.name(), shown, millis, verdict);
      allPassed &= errors == 0;
    }
    System.out.printf("Overall: %s%n", allPassed ? "PASS" : "FAIL");
    return allPassed;
  }

  /**
   * Runs the tests on the real queue, then on the three broken versions.
   *
   * @param args unused
   */
  public static void main(String[] args) {
    System.out.println("Available processors: " + Runtime.getRuntime().availableProcessors());

    boolean realPassed = runSuite("BoundedArrayQueue", BoundedArrayQueue::new);
    boolean ifPassed = runSuite("IfNotWhileQueue (broken)", IfNotWhileQueue::new);
    boolean signalPassed = runSuite("SignalOneQueue (broken)", SignalOneQueue::new);
    boolean oneLockPassed = runSuite("OneLockQueue (broken)", OneLockQueue::new);

    boolean harnessOk = realPassed && !ifPassed && !signalPassed && !oneLockPassed;
    System.out.printf(
        "%nSelf-check: %s%n",
        harnessOk
            ? "OK (BoundedArrayQueue passed, all three broken versions were caught)"
            : "PROBLEM (see the tables above)");
  }
}
