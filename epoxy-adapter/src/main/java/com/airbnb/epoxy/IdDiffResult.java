package com.airbnb.epoxy;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.BatchingListUpdateCallback;
import androidx.recyclerview.widget.DiffUtil.ItemCallback;
import androidx.recyclerview.widget.ListUpdateCallback;

/**
 * The edit script computed by {@link IdDiffer}.
 * <p>
 * The models before {@link #prefix} and from the window ends onwards kept their place. Only the
 * window between them has per model statuses.
 */
final class IdDiffResult {
  // A status is (position of the matching model in the other list's window << FLAG_BITS) | flag,
  // or 0 when the model has no match: removed in the old list, inserted in the new one.
  static final int FLAG_BITS = 3;
  private static final int FLAG_MASK = (1 << FLAG_BITS) - 1;
  /** Kept its place among the other kept models, same contents. */
  static final int FLAG_KEPT = 1;
  /** Kept its place, contents changed. */
  static final int FLAG_KEPT_CHANGED = 2;
  /** Moved, same contents. */
  static final int FLAG_MOVED = 3;
  /** Moved and contents changed. */
  static final int FLAG_MOVED_CHANGED = 4;

  private final List<? extends EpoxyModel<?>> oldList;
  private final List<? extends EpoxyModel<?>> newList;
  private final ItemCallback<EpoxyModel<?>> callback;
  private final int prefix;
  private final int oldWindowEnd;
  private final int newWindowEnd;
  /** Null when no model in the window has a match; every status is then 0. */
  @Nullable private final int[] oldStatuses;
  @Nullable private final int[] newStatuses;
  /** Old positions, ascending, of models outside the window whose contents changed. */
  @Nullable private final IntList changedOutsideWindow;

  IdDiffResult(
      List<? extends EpoxyModel<?>> oldList,
      List<? extends EpoxyModel<?>> newList,
      ItemCallback<EpoxyModel<?>> callback,
      int prefix,
      int oldWindowEnd,
      int newWindowEnd,
      @Nullable int[] oldStatuses,
      @Nullable int[] newStatuses,
      @Nullable IntList changedOutsideWindow
  ) {
    this.oldList = oldList;
    this.newList = newList;
    this.callback = callback;
    this.prefix = prefix;
    this.oldWindowEnd = oldWindowEnd;
    this.newWindowEnd = newWindowEnd;
    this.oldStatuses = oldStatuses;
    this.newStatuses = newStatuses;
    this.changedOutsideWindow = changedOutsideWindow;
  }

  /** True if both lists are non empty and no model of the old list is in the new list. */
  boolean sharesNoModel() {
    return oldStatuses == null
        && prefix == 0
        && oldWindowEnd == oldList.size()
        && !oldList.isEmpty()
        && !newList.isEmpty();
  }

  /**
   * Dispatches the updates that turn the old list into the new one. Like
   * {@link androidx.recyclerview.widget.DiffUtil.DiffResult#dispatchUpdatesTo(ListUpdateCallback)},
   * which this follows step by step, each update assumes the ones before it were applied.
   */
  void dispatchUpdatesTo(@NonNull ListUpdateCallback updateCallback) {
    final BatchingListUpdateCallback batchingCallback =
        updateCallback instanceof BatchingListUpdateCallback
            ? (BatchingListUpdateCallback) updateCallback
            : new BatchingListUpdateCallback(updateCallback);

    // Updates go from the end of the list to the start, so an update never shifts the positions of
    // the ones that follow it. The models after the window come first.
    final int changedCount = changedOutsideWindow == null ? 0 : changedOutsideWindow.size;
    int changedIndex = 0;
    while (changedIndex < changedCount && changedOutsideWindow.values[changedIndex] < prefix) {
      changedIndex++;
    }
    final int changedInPrefixCount = changedIndex;
    for (; changedIndex < changedCount; changedIndex++) {
      int oldPosition = changedOutsideWindow.values[changedIndex];
      int newPosition = oldPosition - oldWindowEnd + newWindowEnd;
      batchingCallback.onChanged(oldPosition, 1, changePayload(oldPosition, newPosition));
    }

    // The size of the list as updates are applied. A move is dispatched when its second half is
    // reached; until then its first half is remembered by its distance from the end of the list,
    // which the updates in between do not change.
    int currentListSize = oldList.size();
    Collection<PostponedUpdate> postponedUpdates = null;
    // Both exclusive.
    int posX = oldWindowEnd;
    int posY = newWindowEnd;
    while (posX > prefix || posY > prefix) {
      // Removals and insertions up to the next model that kept its place. Removals go first so the
      // insertions land at the right position without offsetting.
      while (posX > prefix && !staysInPlace(oldStatuses, posX - 1)) {
        posX--;
        int status = statusAt(oldStatuses, posX);
        if (isMove(status)) {
          int newPos = prefix + (status >> FLAG_BITS);
          if (postponedUpdates == null) {
            postponedUpdates = new ArrayDeque<>();
          }
          PostponedUpdate postponedUpdate = takePostponedUpdate(postponedUpdates, newPos, false);
          if (postponedUpdate != null) {
            // The insertion half was postponed; dispatch the move now.
            int updatedNewPos = currentListSize - postponedUpdate.currentPos;
            batchingCallback.onMoved(posX, updatedNewPos - 1);
            if ((status & FLAG_MASK) == FLAG_MOVED_CHANGED) {
              batchingCallback.onChanged(updatedNewPos - 1, 1, changePayload(posX, newPos));
            }
          } else {
            postponedUpdates.add(new PostponedUpdate(posX, currentListSize - posX - 1, true));
          }
        } else {
          batchingCallback.onRemoved(posX, 1);
          currentListSize--;
        }
      }
      while (posY > prefix && !staysInPlace(newStatuses, posY - 1)) {
        posY--;
        int status = statusAt(newStatuses, posY);
        if (isMove(status)) {
          int oldPos = prefix + (status >> FLAG_BITS);
          if (postponedUpdates == null) {
            postponedUpdates = new ArrayDeque<>();
          }
          PostponedUpdate postponedUpdate = takePostponedUpdate(postponedUpdates, oldPos, true);
          if (postponedUpdate == null) {
            postponedUpdates.add(new PostponedUpdate(posY, currentListSize - posX, false));
          } else {
            // The removal half was postponed; dispatch the move now.
            int updatedOldPos = currentListSize - postponedUpdate.currentPos - 1;
            batchingCallback.onMoved(updatedOldPos, posX);
            if ((status & FLAG_MASK) == FLAG_MOVED_CHANGED) {
              batchingCallback.onChanged(posX, 1, changePayload(oldPos, posY));
            }
          }
        } else {
          batchingCallback.onInserted(posX, 1);
          currentListSize++;
        }
      }

      // A run of models that kept their place. The models that kept their place are in the same
      // order in both lists, so the last ones before posX and posY match each other.
      final int runEndX = posX;
      while (posX > prefix && posY > prefix
          && staysInPlace(oldStatuses, posX - 1) && staysInPlace(newStatuses, posY - 1)) {
        posX--;
        posY--;
      }
      for (int x = posX, y = posY; x < runEndX; x++, y++) {
        if ((statusAt(oldStatuses, x) & FLAG_MASK) == FLAG_KEPT_CHANGED) {
          batchingCallback.onChanged(x, 1, changePayload(x, y));
        }
      }
    }

    for (changedIndex = 0; changedIndex < changedInPrefixCount; changedIndex++) {
      int position = changedOutsideWindow.values[changedIndex];
      batchingCallback.onChanged(position, 1, changePayload(position, position));
    }
    batchingCallback.dispatchLastEvent();
  }

  private int statusAt(@Nullable int[] statuses, int position) {
    return statuses == null ? 0 : statuses[position - prefix];
  }

  private boolean staysInPlace(@Nullable int[] statuses, int position) {
    int flag = statusAt(statuses, position) & FLAG_MASK;
    return flag == FLAG_KEPT || flag == FLAG_KEPT_CHANGED;
  }

  private static boolean isMove(int status) {
    int flag = status & FLAG_MASK;
    return flag == FLAG_MOVED || flag == FLAG_MOVED_CHANGED;
  }

  @Nullable
  private Object changePayload(int oldPosition, int newPosition) {
    return callback.getChangePayload(oldList.get(oldPosition), newList.get(newPosition));
  }

  /**
   * Removes and returns the postponed half of a move, and shifts the halves postponed after it to
   * account for the model that is about to move.
   */
  @Nullable
  private static PostponedUpdate takePostponedUpdate(
      Collection<PostponedUpdate> postponedUpdates,
      int posInList,
      boolean removal
  ) {
    PostponedUpdate postponedUpdate = null;
    Iterator<PostponedUpdate> itr = postponedUpdates.iterator();
    while (itr.hasNext()) {
      PostponedUpdate update = itr.next();
      if (update.posInOwnerList == posInList && update.removal == removal) {
        postponedUpdate = update;
        itr.remove();
        break;
      }
    }
    while (itr.hasNext()) {
      PostponedUpdate update = itr.next();
      if (removal) {
        update.currentPos--;
      } else {
        update.currentPos++;
      }
    }
    return postponedUpdate;
  }

  /** One half of a move that was reached before its other half. */
  private static final class PostponedUpdate {
    /** Position in the list that owns this half: the old list for a removal. */
    final int posInOwnerList;
    /** Position counted from the end of the list as it is while dispatching. */
    int currentPos;
    final boolean removal;

    PostponedUpdate(int posInOwnerList, int currentPos, boolean removal) {
      this.posInOwnerList = posInOwnerList;
      this.currentPos = currentPos;
      this.removal = removal;
    }
  }

  /** A growable int array, so recording changed positions does not box. */
  static final class IntList {
    int[] values = new int[8];
    int size;

    void add(int value) {
      if (size == values.length) {
        values = Arrays.copyOf(values, size * 2);
      }
      values[size++] = value;
    }
  }
}
