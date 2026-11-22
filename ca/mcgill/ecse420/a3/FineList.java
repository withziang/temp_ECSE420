package ca.mcgill.ecse420.a3;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The fine-grained (hand-over-hand locking) list-based set from Chapter 9 of the course text,
 * with the missing {@link #contains(Object)} method (Question 2.1).
 *
 * <p>The set is a sorted linked list of nodes, ordered by each item's hash code (its key), with
 * two sentinel nodes: {@code head} (key {@link Integer#MIN_VALUE}) and {@code tail} (key {@link
 * Integer#MAX_VALUE}). Every node has its own lock. A thread walking the list always holds the
 * lock of the node it is on, and locks the next node <em>before</em> releasing the current one
 * ("hand-over-hand"), so no other thread can remove or insert a node between the two.
 *
 * <p>As in the textbook, items are assumed to have distinct hash codes, so the key identifies the
 * item. The tests use {@link Integer}, whose hash code is the value itself.
 *
 * @param <T> type of the items in the set
 */
public class FineList<T> {

  /** One node of the list. Each node has its own lock. */
  static final class Node {
    /** The item stored in this node, or null for the sentinels. */
    final Object item;

    /** The item's hash code; the list is sorted by this key. */
    final int key;

    /** The next node. Read and written only while holding this node's lock. */
    Node next;

    private final Lock lock = new ReentrantLock();

    /** Creates a sentinel node with the given key. */
    Node(int key) {
      this.item = null;
      this.key = key;
    }

    /** Creates a node holding {@code item}. */
    Node(Object item) {
      this.item = item;
      this.key = item.hashCode();
    }

    void lock() {
      lock.lock();
    }

    void unlock() {
      lock.unlock();
    }
  }

  /** Sentinel at the start of the list; never removed. */
  final Node head;

  /** Creates an empty set: just the two sentinels. */
  public FineList() {
    head = new Node(Integer.MIN_VALUE);
    head.next = new Node(Integer.MAX_VALUE);
  }

  /**
   * Adds {@code item} to the set (Chapter 9, unchanged).
   *
   * @param item the item to add
   * @return true if the item was added, false if it was already present
   */
  public boolean add(T item) {
    int key = item.hashCode();
    head.lock();
    Node pred = head;
    try {
      Node curr = pred.next;
      curr.lock();
      try {
        while (curr.key < key) {
          pred.unlock();
          pred = curr;
          curr = curr.next;
          curr.lock();
        }
        if (curr.key == key) {
          return false;
        }
        Node node = new Node(item);
        node.next = curr;
        pred.next = node;
        return true;
      } finally {
        curr.unlock();
      }
    } finally {
      pred.unlock();
    }
  }

  /**
   * Removes {@code item} from the set (Chapter 9, unchanged).
   *
   * @param item the item to remove
   * @return true if the item was removed, false if it was not present
   */
  public boolean remove(T item) {
    int key = item.hashCode();
    head.lock();
    Node pred = head;
    try {
      Node curr = pred.next;
      curr.lock();
      try {
        while (curr.key < key) {
          pred.unlock();
          pred = curr;
          curr = curr.next;
          curr.lock();
        }
        if (curr.key == key) {
          pred.next = curr.next;
          return true;
        }
        return false;
      } finally {
        curr.unlock();
      }
    } finally {
      pred.unlock();
    }
  }

  /**
   * Returns whether {@code item} is in the set (Question 2.1).
   *
   * <p>The traversal is the same hand-over-hand walk as in {@code add()} and {@code remove()}: lock
   * {@code head}, lock its successor, and keep moving while the current key is smaller than the
   * one searched for, always locking the next node before releasing the previous one. The walk
   * stops at the first node whose key is at least {@code key}; the item is present exactly when
   * that node's key equals {@code key}. Both locks are released in {@code finally} blocks, so they
   * are released on every path, including exceptions.
   *
   * <p>Linearization point: the moment the method reads {@code curr.key} for the last time, while
   * holding the locks of both {@code pred} and {@code curr}. At that moment {@code pred} is
   * reachable from {@code head}, {@code curr == pred.next}, and {@code pred.key < key <=
   * curr.key}. Because both nodes are locked, no other thread can insert a node between them or
   * remove either of them, so the answer is correct at that instant.
   *
   * @param item the item to look for
   * @return true if the item is in the set
   */
  public boolean contains(T item) {
    int key = item.hashCode();
    head.lock();
    Node pred = head;
    try {
      Node curr = pred.next;
      curr.lock();
      try {
        while (curr.key < key) {
          pred.unlock(); // Already holding curr, so it is safe to let go of pred.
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
