package com.emailawesome.sdk.internal;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The nesting rule for decoded bodies: the number of containers (maps, collections and object
 * arrays) on the longest path from the top down, the top-level container being level 1; an empty
 * container counts and scalars add nothing. Depth 100 is accepted, 101 is malformed.
 */
public final class Nesting {
  /** The deepest nesting accepted. */
  public static final int MAX = 100;

  private Nesting() {}

  /**
   * Whether the value is nested deeper than {@link #MAX} levels or contains a reference cycle.
   * Iterative (no recursion), and linear in the number of distinct containers: a container reached
   * again through a shared reference is not walked twice.
   *
   * @param root the decoded value
   * @return true when it is too deep or cyclic
   * @throws RuntimeException when iterating a caller-built container fails
   */
  public static boolean tooDeep(Object root) {
    if (!isContainer(root)) {
      return false;
    }
    // Height (levels from the node down) of every finished container.
    final Map<Object, Integer> done = new IdentityHashMap<>();
    final Map<Object, Boolean> active = new IdentityHashMap<>();
    final Deque<Frame> stack = new ArrayDeque<>();
    push(stack, active, root);
    while (!stack.isEmpty()) {
      final Frame top = stack.peek();
      if (top.children.hasNext()) {
        final Object child = top.children.next();
        if (!isContainer(child)) {
          continue;
        }
        if (active.containsKey(child)) {
          return true; // cycle
        }
        final Integer known = done.get(child);
        if (known != null) {
          // stack.size() levels above the child, then its own height
          if (stack.size() + known > MAX) {
            return true;
          }
          top.height = Math.max(top.height, known + 1);
          continue;
        }
        if (stack.size() + 1 > MAX) {
          return true;
        }
        push(stack, active, child);
      } else {
        stack.pop();
        active.remove(top.node);
        done.put(top.node, top.height);
        final Frame parent = stack.peek();
        if (parent != null) {
          parent.height = Math.max(parent.height, top.height + 1);
        }
      }
    }
    return false;
  }

  private static void push(Deque<Frame> stack, Map<Object, Boolean> active, Object node) {
    active.put(node, Boolean.TRUE);
    stack.push(new Frame(node));
  }

  private static boolean isContainer(Object v) {
    return v instanceof Map || v instanceof Collection || v instanceof Object[];
  }

  private static final class Frame {
    final Object node;
    final Iterator<?> children;
    int height = 1;

    Frame(Object node) {
      this.node = node;
      if (node instanceof Map) {
        this.children = ((Map<?, ?>) node).values().iterator();
      } else if (node instanceof Collection) {
        this.children = ((Collection<?>) node).iterator();
      } else {
        this.children = java.util.Arrays.asList((Object[]) node).iterator();
      }
    }
  }
}
