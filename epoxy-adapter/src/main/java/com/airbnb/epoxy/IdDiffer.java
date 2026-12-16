package com.airbnb.epoxy;

import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil.ItemCallback;

/**
 * Diffs two model lists by looking model ids up in a hash table instead of running DiffUtil's Myers
 * search.
 * <p>
 * DiffUtil can only ask whether two items are the same, so it has to search for the longest common
 * subsequence, which costs roughly (list size x number of added and removed items). Filtering a
 * 20,000 item list down to a few hundred took hundreds of milliseconds. Epoxy identifies a model by
 * a unique id, so the new position of every model is a lookup, and the items that stay in place are
 * the longest increasing subsequence of those positions. The result is a minimal edit script like
 * DiffUtil's, in time linear in the list size (n log n when items were reordered).
 * <p>
 * Allocation is kept low because this runs for every model build: models at the start and end of
 * the lists that kept their place are skipped without allocating, and the rest needs at most three
 * int arrays (five when items were reordered) and no per item objects.
 */
final class IdDiffer {
  private IdDiffer() {
  }

  /**
   * @param callback Its areItemsTheSame must be id equality, which is what
   *                 {@link EpoxyControllerAdapter} uses.
   * @return null if a duplicate id is detected in the window. The caller can replace all models
   * if the lists share no ids, or fall back to DiffUtil otherwise.
   */
  @Nullable
  static IdDiffResult calculate(
      @NonNull List<? extends EpoxyModel<?>> oldList,
      @NonNull List<? extends EpoxyModel<?>> newList,
      @NonNull ItemCallback<EpoxyModel<?>> callback
  ) {
    final int oldSize = oldList.size();
    final int newSize = newList.size();
    IdDiffResult.IntList changedOutsideWindow = null;

    // Most updates change a few neighbouring models. Skipping the unchanged start and end leaves a
    // small window, so those updates allocate almost nothing.
    int prefix = 0;
    final int maxPrefix = Math.min(oldSize, newSize);
    while (prefix < maxPrefix) {
      EpoxyModel<?> oldModel = oldList.get(prefix);
      EpoxyModel<?> newModel = newList.get(prefix);
      if (oldModel.id() != newModel.id()) {
        break;
      }
      if (!callback.areContentsTheSame(oldModel, newModel)) {
        if (changedOutsideWindow == null) {
          changedOutsideWindow = new IdDiffResult.IntList();
        }
        changedOutsideWindow.add(prefix);
      }
      prefix++;
    }

    int oldWindowEnd = oldSize;
    int newWindowEnd = newSize;
    while (oldWindowEnd > prefix && newWindowEnd > prefix
        && oldList.get(oldWindowEnd - 1).id() == newList.get(newWindowEnd - 1).id()) {
      oldWindowEnd--;
      newWindowEnd--;
    }
    // Ascending, after the prefix, so the positions stay sorted for dispatching.
    for (int oldPosition = oldWindowEnd; oldPosition < oldSize; oldPosition++) {
      int newPosition = oldPosition - oldWindowEnd + newWindowEnd;
      if (!callback.areContentsTheSame(oldList.get(oldPosition), newList.get(newPosition))) {
        if (changedOutsideWindow == null) {
          changedOutsideWindow = new IdDiffResult.IntList();
        }
        changedOutsideWindow.add(oldPosition);
      }
    }

    final int oldWindowSize = oldWindowEnd - prefix;
    final int newWindowSize = newWindowEnd - prefix;
    if (oldWindowSize == 0 || newWindowSize == 0) {
      return new IdDiffResult(oldList, newList, callback, prefix, oldWindowEnd, newWindowEnd, null,
          null, changedOutsideWindow);
    }

    // The smaller window goes in the hash table and the larger one is looked up in it, so the table
    // stays small when a long list is filtered down to a few models or back.
    final boolean hashNewList = newWindowSize <= oldWindowSize;
    final List<? extends EpoxyModel<?>> hashList = hashNewList ? newList : oldList;
    final List<? extends EpoxyModel<?>> probeList = hashNewList ? oldList : newList;
    final int hashSize = hashNewList ? newWindowSize : oldWindowSize;
    final int probeSize = hashNewList ? oldWindowSize : newWindowSize;

    // Open addressing. A slot holds (window index + 1) and 0 means empty; ids are read back from
    // the list, so no key array is needed.
    int capacity = 4;
    while (capacity < hashSize * 2) {
      capacity <<= 1;
    }
    final int mask = capacity - 1;
    final int[] table = new int[capacity];
    for (int hashIndex = 0; hashIndex < hashSize; hashIndex++) {
      long id = hashList.get(prefix + hashIndex).id();
      int slot = mix(id) & mask;
      int entry;
      while ((entry = table[slot]) != 0) {
        if (hashList.get(prefix + entry - 1).id() == id) {
          return null;
        }
        slot = (slot + 1) & mask;
      }
      table[slot] = hashIndex + 1;
    }

    // Until the last pass below, a status holds (index of the match in the other window + 1), or 0
    // for no match. The arrays are only allocated once a match is found, so replacing every model
    // allocates nothing but the table.
    int[] probeStatuses = null;
    int[] hashStatuses = null;
    int matchCount = 0;
    boolean sameOrder = true;
    int lastHashIndex = -1;
    for (int probeIndex = 0; probeIndex < probeSize; probeIndex++) {
      long id = probeList.get(prefix + probeIndex).id();
      int slot = mix(id) & mask;
      int entry;
      while ((entry = table[slot]) != 0) {
        if (hashList.get(prefix + entry - 1).id() == id) {
          break;
        }
        slot = (slot + 1) & mask;
      }
      if (entry == 0) {
        continue;
      }
      int hashIndex = entry - 1;
      if (hashStatuses == null) {
        hashStatuses = new int[hashSize];
        probeStatuses = new int[probeSize];
      }
      if (hashStatuses[hashIndex] != 0) {
        return null;
      }
      hashStatuses[hashIndex] = probeIndex + 1;
      probeStatuses[probeIndex] = hashIndex + 1;
      if (hashIndex < lastHashIndex) {
        sameOrder = false;
      }
      lastHashIndex = hashIndex;
      matchCount++;
    }

    if (matchCount == 0) {
      return new IdDiffResult(oldList, newList, callback, prefix, oldWindowEnd, newWindowEnd, null,
          null, changedOutsideWindow);
    }

    if (!sameOrder) {
      markLongestIncreasingSubsequence(probeStatuses, matchCount);
    }

    for (int probeIndex = 0; probeIndex < probeSize; probeIndex++) {
      int status = probeStatuses[probeIndex];
      if (status == 0) {
        continue;
      }
      // A negative status marks a model in the longest increasing subsequence.
      boolean staysInPlace = sameOrder || status < 0;
      int hashIndex = Math.abs(status) - 1;
      int oldPosition = prefix + (hashNewList ? probeIndex : hashIndex);
      int newPosition = prefix + (hashNewList ? hashIndex : probeIndex);
      boolean sameContents =
          callback.areContentsTheSame(oldList.get(oldPosition), newList.get(newPosition));
      int flag;
      if (staysInPlace) {
        flag = sameContents ? IdDiffResult.FLAG_KEPT : IdDiffResult.FLAG_KEPT_CHANGED;
      } else {
        flag = sameContents ? IdDiffResult.FLAG_MOVED : IdDiffResult.FLAG_MOVED_CHANGED;
      }
      probeStatuses[probeIndex] = (hashIndex << IdDiffResult.FLAG_BITS) | flag;
      hashStatuses[hashIndex] = (probeIndex << IdDiffResult.FLAG_BITS) | flag;
    }

    return new IdDiffResult(oldList, newList, callback, prefix, oldWindowEnd, newWindowEnd,
        hashNewList ? probeStatuses : hashStatuses,
        hashNewList ? hashStatuses : probeStatuses,
        changedOutsideWindow);
  }

  /**
   * Negates the status of every matched model that belongs to the longest subsequence whose matches
   * are in increasing order. Those models keep their place; every other matched model is a move.
   * This is what makes the number of moves minimal, like DiffUtil's.
   */
  private static void markLongestIncreasingSubsequence(int[] statuses, int matchCount) {
    // tails[k] is the index of the smallest status that ends an increasing run of length k + 1.
    final int[] tails = new int[matchCount];
    final int[] previous = new int[statuses.length];
    int length = 0;
    for (int index = 0; index < statuses.length; index++) {
      int status = statuses[index];
      if (status == 0) {
        continue;
      }
      int low = 0;
      int high = length;
      while (low < high) {
        int middle = (low + high) >>> 1;
        if (statuses[tails[middle]] < status) {
          low = middle + 1;
        } else {
          high = middle;
        }
      }
      previous[index] = low > 0 ? tails[low - 1] : -1;
      tails[low] = index;
      if (low == length) {
        length++;
      }
    }
    for (int index = tails[length - 1]; index >= 0; index = previous[index]) {
      statuses[index] = -statuses[index];
    }
  }

  /** Ids are often consecutive or share low bits, so spread them before masking. */
  private static int mix(long id) {
    long hash = id * 0x9E3779B97F4A7C15L;
    return (int) (hash ^ (hash >>> 32));
  }
}
