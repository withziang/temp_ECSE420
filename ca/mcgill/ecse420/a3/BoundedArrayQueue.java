package ca.mcgill.ecse420.a3;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A bounded, blocking FIFO queue that stores its items in a fixed-size array (Question 3.1).
 *
 * <p>It follows the design of the linked-list {@code BoundedQueue} from Chapter 10, but replaces
 * the list with a circular array:
 *
 * <ul>
 *   <li>{@code enqLock} is held by enqueuers and protects {@code tail}; {@code deqLock} is held by
 *       dequeuers and protects {@code head}. An enqueuer and a dequeuer therefore never wait for
 *       each other's lock, so one enq() and one deq() can run at the same time.
 *   <li>{@code size} is the only field both sides change. It is an {@link AtomicInteger}, so each
 *       side can update it without taking the other side's lock.
 *   <li>An enqueuer waits on {@code notFullCondition} (tied to {@code enqLock}) while the queue is
 *       full; a dequeuer waits on {@code notEmptyCondition} (tied to {@code deqLock}) while it is
 *       empty.
 * </ul>
 *
 * <p>Why the two ends never touch the same slot: an enqueuer writes {@code items[tail % capacity]}
 * only after it has seen {@code size < capacity}, and a dequeuer reads {@code items[head %
 * capacity]} only after it has seen {@code size > 0}. So the enqueuer only writes free slots and
 * the dequeuer only reads full ones. {@code size} also orders the memory accesses: the enqueuer
 * writes the slot <em>before</em> incrementing {@code size}, and the dequeuer reads {@code size}
 * <em>before</em> reading the slot, so the dequeuer always sees the item (and the same holds in
 * the other direction when a slot is freed).
 *
 * @param <T> type of the items in the queue
 */
public class BoundedArrayQueue<T> {

  /** The circular buffer. Slot {@code i % capacity} holds the item with index {@code i}. */
  final Object[] items;

  /** Maximum number of items in the queue. */
  final int capacity;

  /** Index of the next item to dequeue. Read and written only while holding {@code deqLock}. */
  long head;

  /** Index of the next free slot to fill. Read and written only while holding {@code enqLock}. */
  long tail;

  /** Number of items in the queue; the only field shared by enqueuers and dequeuers. */
  final AtomicInteger size = new AtomicInteger(0);

  /** Lock for the tail end, held by enqueuers. */
  final Lock enqLock = new ReentrantLock();

  /** Enqueuers wait here while the queue is full. */
  final Condition notFullCondition = enqLock.newCondition();

  /** Lock for the head end, held by dequeuers. */
  final Lock deqLock = new ReentrantLock();

  /** Dequeuers wait here while the queue is empty. */
  final Condition notEmptyCondition = deqLock.newCondition();

  /**
   * Creates an empty queue.
   *
   * @param capacity maximum number of items, at least 1
   */
  public BoundedArrayQueue(int capacity) {
    if (capacity < 1) {
      throw new IllegalArgumentException("capacity must be at least 1");
    }
    this.capacity = capacity;
    this.items = new Object[capacity];
  }

  /**
   * Adds {@code item} at the tail, waiting while the queue is full.
   *
   * @param item the item to add, not null
   * @throws InterruptedException if the thread is interrupted while waiting
   */
  public void enq(T item) throws InterruptedException {
    if (item == null) {
      throw new NullPointerException("null items are not allowed");
    }
    boolean mustWakeDequeuers;
    enqLock.lock();
    try {
      while (size.get() == capacity) {
        notFullCondition.await();
      }
      items[(int) (tail % capacity)] = item;
      tail++;
      // getAndIncrement returns the old size: 0 means the queue was empty, so dequeuers may be
      // waiting for an item.
      mustWakeDequeuers = size.getAndIncrement() == 0;
    } finally {
      enqLock.unlock();
    }
    if (mustWakeDequeuers) {
      // A dequeuer checks size and calls await() while holding deqLock, so taking deqLock here
      // means the signal cannot fall between its check and its await() (no lost wake-up).
      deqLock.lock();
      try {
        notEmptyCondition.signalAll();
      } finally {
        deqLock.unlock();
      }
    }
  }

  /**
   * Removes and returns the item at the head, waiting while the queue is empty.
   *
   * @return the oldest item in the queue
   * @throws InterruptedException if the thread is interrupted while waiting
   */
  @SuppressWarnings("unchecked") // Only T values are ever stored in items.
  public T deq() throws InterruptedException {
    T result;
    boolean mustWakeEnqueuers;
    deqLock.lock();
    try {
      while (size.get() == 0) {
        notEmptyCondition.await();
      }
      int slot = (int) (head % capacity);
      result = (T) items[slot];
      items[slot] = null; // Drop the reference so the item can be garbage collected.
      head++;
      // The old size was capacity: the queue was full, so enqueuers may be waiting for space.
      mustWakeEnqueuers = size.getAndDecrement() == capacity;
    } finally {
      deqLock.unlock();
    }
    if (mustWakeEnqueuers) {
      enqLock.lock();
      try {
        notFullCondition.signalAll();
      } finally {
        enqLock.unlock();
      }
    }
    return result;
  }

  /**
   * Returns the number of items currently in the queue.
   *
   * @return the current size (may be out of date as soon as it returns)
   */
  public int size() {
    return size.get();
  }

  /**
   * Returns the maximum number of items the queue can hold.
   *
   * @return the capacity
   */
  public int capacity() {
    return capacity;
  }
}
