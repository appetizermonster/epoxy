package com.airbnb.epoxy;

import android.os.Handler;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.DiffUtil.ItemCallback;

/**
 * An adaptation of Google's {@link androidx.recyclerview.widget.AsyncListDiffer}
 * that adds support for payloads in changes.
 * <p>
 * Also adds support for canceling an in progress diff, and makes everything thread safe.
 */
class AsyncEpoxyDiffer {

  interface ResultCallback {
    void onResult(@NonNull DiffResult result);
  }

  private final Executor executor;
  private final ResultCallback resultCallback;
  private final ItemCallback<EpoxyModel<?>> diffCallback;
  private final GenerationTracker generationTracker = new GenerationTracker();

  AsyncEpoxyDiffer(
      @NonNull Handler handler,
      @NonNull ResultCallback resultCallback,
      @NonNull ItemCallback<EpoxyModel<?>> diffCallback
  ) {
    this.executor = new HandlerExecutor(handler);
    this.resultCallback = resultCallback;
    this.diffCallback = diffCallback;
  }

  @Nullable
  private volatile List<? extends EpoxyModel<?>> list;

  /**
   * Non-null, unmodifiable version of list.
   * <p>
   * Collections.emptyList when list is null, wrapped by Collections.unmodifiableList otherwise
   */
  @NonNull
  private volatile List<? extends EpoxyModel<?>> readOnlyList = Collections.emptyList();

  /**
   * Get the current List - any diffing to present this list has already been computed and
   * dispatched via the ListUpdateCallback.
   * <p>
   * If a <code>null</code> List, or no List has been submitted, an empty list will be returned.
   * <p>
   * The returned list may not be mutated - mutations to content must be done through
   * {@link #submitList(List)}.
   *
   * @return current List.
   */
  @AnyThread
  @NonNull
  public List<? extends EpoxyModel<?>> getCurrentList() {
    return readOnlyList;
  }

  /**
   * Prevents any ongoing diff from dispatching results. Returns true if there was an ongoing
   * diff to cancel, false otherwise.
   */
  @SuppressWarnings("WeakerAccess")
  @AnyThread
  public boolean cancelDiff() {
    return generationTracker.finishMaxGeneration();
  }

  /**
   * @return True if a diff operation is in progress.
   */
  @SuppressWarnings("WeakerAccess")
  @AnyThread
  public boolean isDiffInProgress() {
    return generationTracker.hasUnfinishedGeneration();
  }

  /**
   * Set the current list without performing any diffing. Cancels any diff in progress.
   * <p>
   * This can be used if you notified a change to the adapter manually and need this list to be
   * synced.
   */
  @AnyThread
  public synchronized boolean forceListOverride(@Nullable List<EpoxyModel<?>> newList) {
    // We need to make sure that generation changes and list updates are synchronized
    final boolean interruptedDiff = cancelDiff();
    int generation = generationTracker.incrementAndGetNextScheduled();
    tryLatchList(newList, generation);
    return interruptedDiff;
  }

  /**
   * Set a new List representing your latest data.
   * <p>
   * A diff will be computed between this list and the last list set. If this has not previously
   * been called then an empty list is used as the previous list.
   * <p>
   * The diff computation will be done on the thread given by the handler in the constructor.
   * When the diff is done it will be applied (dispatched to the result callback),
   * and the new List will be swapped in.
   */
  @AnyThread
  @SuppressWarnings("WeakerAccess")
  public void submitList(@Nullable final List<? extends EpoxyModel<?>> newList) {
    submitList(newList, false);
  }

  /**
   * Same as {@link #submitList(List)}, but if {@code replaceAll} is true and both lists are non
   * empty, every previous item is replaced by the new items without diffing. See
   * {@link EpoxyController#replaceAllInsteadOfDiffing()}.
   */
  @AnyThread
  @SuppressWarnings("WeakerAccess")
  public void submitList(
      @Nullable final List<? extends EpoxyModel<?>> newList,
      final boolean replaceAll
  ) {
    final int runGeneration;
    @Nullable final List<? extends EpoxyModel<?>> previousList;

    synchronized (this) {
      // Incrementing generation means any currently-running diffs are discarded when they finish
      // We synchronize to guarantee list object and generation number are in sync
      runGeneration = generationTracker.incrementAndGetNextScheduled();
      previousList = list;
    }

    if (newList == previousList) {
      // nothing to do
      onRunCompleted(runGeneration, newList, DiffResult.noOp(previousList));
      return;
    }

    if (newList == null || newList.isEmpty()) {
      // fast simple clear all
      DiffResult result = null;
      if (previousList != null && !previousList.isEmpty()) {
        result = DiffResult.clear(previousList);
      }
      onRunCompleted(runGeneration, null, result);
      return;
    }

    if (previousList == null || previousList.isEmpty()) {
      // fast simple first insert
      onRunCompleted(runGeneration, newList, DiffResult.inserted(newList));
      return;
    }

    if (replaceAll) {
      onRunCompleted(runGeneration, newList, DiffResult.replaced(previousList, newList));
      return;
    }

    executor.execute(new Runnable() {
      @Override
      public void run() {
        onRunCompleted(runGeneration, newList, diff(previousList, newList));
      }
    });
  }

  /**
   * Diffs two non empty lists by model id, which is linear in the list size. DiffUtil's Myers
   * search costs roughly (list size x number of added and removed models): filtering 20,000 models
   * down to a few hundred, or replacing a single placeholder model with 20,000 models, took from
   * hundreds of milliseconds to seconds.
   * <p>
   * If the id differ detects a duplicate, we only need DiffUtil when the lists share an id.
   */
  private DiffResult diff(
      @NonNull List<? extends EpoxyModel<?>> previousList,
      @NonNull List<? extends EpoxyModel<?>> newList
  ) {
    IdDiffResult idDiffResult = IdDiffer.calculate(previousList, newList, diffCallback);
    if (idDiffResult == null) {
      // A duplicate can stop the id differ before it checks whether any model is shared.
      if (!shareAnyId(previousList, newList)) {
        return DiffResult.replaced(previousList, newList);
      }
      DiffCallback wrappedCallback = new DiffCallback(previousList, newList, diffCallback);
      return DiffResult.diff(previousList, newList, DiffUtil.calculateDiff(wrappedCallback));
    }
    if (idDiffResult.sharesNoModel()) {
      return DiffResult.replaced(previousList, newList);
    }
    return DiffResult.idDiff(previousList, newList, idDiffResult);
  }

  private static boolean shareAnyId(
      @NonNull List<? extends EpoxyModel<?>> first,
      @NonNull List<? extends EpoxyModel<?>> second
  ) {
    // A shared header or footer settles this without allocating.
    if (first.get(0).id() == second.get(0).id()
        || first.get(first.size() - 1).id() == second.get(second.size() - 1).id()) {
      return true;
    }

    // Sorted primitive ids avoid boxing tens of thousands of Longs into a HashSet.
    List<? extends EpoxyModel<?>> smaller = first.size() <= second.size() ? first : second;
    List<? extends EpoxyModel<?>> larger = smaller == first ? second : first;
    long[] smallerIds = new long[smaller.size()];
    for (int i = 0; i < smallerIds.length; i++) {
      smallerIds[i] = smaller.get(i).id();
    }
    Arrays.sort(smallerIds);
    for (int i = 0; i < larger.size(); i++) {
      if (Arrays.binarySearch(smallerIds, larger.get(i).id()) >= 0) {
        return true;
      }
    }
    return false;
  }

  private void onRunCompleted(
      final int runGeneration,
      @Nullable final List<? extends EpoxyModel<?>> newList,
      @Nullable final DiffResult result
  ) {

    // We use an asynchronous handler so that the Runnable can be posted directly back to the main
    // thread without waiting on view invalidation synchronization.
    MainThreadExecutor.ASYNC_INSTANCE.execute(new Runnable() {
      @Override
      public void run() {
        final boolean dispatchResult = tryLatchList(newList, runGeneration);
        if (result != null && dispatchResult) {
          resultCallback.onResult(result);
        }
      }
    });
  }

  /**
   * Marks the generation as done, and updates the list if the generation is the most recent.
   *
   * @return True if the given generation is the most recent, in which case the given list was
   * set. False if the generation is old and the list was ignored.
   */
  @AnyThread
  private synchronized boolean tryLatchList(@Nullable List<? extends EpoxyModel<?>> newList,
      int runGeneration) {
    if (generationTracker.finishGeneration(runGeneration)) {
      list = newList;

      if (newList == null) {
        readOnlyList = Collections.emptyList();
      } else {
        readOnlyList = Collections.unmodifiableList(newList);
      }

      return true;
    }

    return false;
  }

  /**
   * The concept of a "generation" is used to associate a diff result with a point in time when
   * it was created. This allows us to handle list updates concurrently, and ignore outdated diffs.
   * <p>
   * We track the highest start generation, and the highest finished generation, and these must
   * be kept in sync, so all access to this class is synchronized.
   * <p>
   * The general synchronization strategy for this class is that when a generation number
   * is queried that action must be synchronized with accessing the current list, so that the
   * generation number is synced with the list state at the time it was created.
   */
  private static class GenerationTracker {

    // Max generation of currently scheduled runnable
    private volatile int maxScheduledGeneration;
    private volatile int maxFinishedGeneration;

    synchronized int incrementAndGetNextScheduled() {
      return ++maxScheduledGeneration;
    }

    synchronized boolean finishMaxGeneration() {
      boolean isInterrupting = hasUnfinishedGeneration();
      maxFinishedGeneration = maxScheduledGeneration;
      return isInterrupting;
    }

    synchronized boolean hasUnfinishedGeneration() {
      return maxScheduledGeneration > maxFinishedGeneration;
    }

    synchronized boolean finishGeneration(int runGeneration) {
      boolean isLatestGeneration =
          maxScheduledGeneration == runGeneration && runGeneration > maxFinishedGeneration;

      if (isLatestGeneration) {
        maxFinishedGeneration = runGeneration;
      }

      return isLatestGeneration;
    }
  }

  private static class DiffCallback extends DiffUtil.Callback {

    final List<? extends EpoxyModel<?>> oldList;
    final List<? extends EpoxyModel<?>> newList;
    private final ItemCallback<EpoxyModel<?>> diffCallback;

    DiffCallback(List<? extends EpoxyModel<?>> oldList, List<? extends EpoxyModel<?>> newList,
        ItemCallback<EpoxyModel<?>> diffCallback) {
      this.oldList = oldList;
      this.newList = newList;
      this.diffCallback = diffCallback;
    }

    @Override
    public int getOldListSize() {
      return oldList.size();
    }

    @Override
    public int getNewListSize() {
      return newList.size();
    }

    @Override
    public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
      return diffCallback.areItemsTheSame(
          oldList.get(oldItemPosition),
          newList.get(newItemPosition)
      );
    }

    @Override
    public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
      return diffCallback.areContentsTheSame(
          oldList.get(oldItemPosition),
          newList.get(newItemPosition)
      );
    }

    @Nullable
    @Override
    public Object getChangePayload(int oldItemPosition, int newItemPosition) {
      return diffCallback.getChangePayload(
          oldList.get(oldItemPosition),
          newList.get(newItemPosition)
      );
    }
  }
}
