package com.airbnb.epoxy;

import java.util.Collections;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.AdapterListUpdateCallback;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;
import androidx.recyclerview.widget.RecyclerView.Adapter;

/**
 * Wraps the result of {@link AsyncEpoxyDiffer#submitList(List)}.
 */
public class DiffResult {
  @NonNull final List<? extends EpoxyModel<?>> previousModels;
  @NonNull final List<? extends EpoxyModel<?>> newModels;

  /**
   * If this is non null it means the lists were diffed by model id and the result is contained in
   * this object. If this and {@link #differResult} are both null, it means that either the old
   * list or the new list was empty, or every item was replaced ({@link #replacedAll}), so we can
   * simply add all, clear all, or replace all items and skipped diffing.
   */
  @Nullable final IdDiffResult idDiffResult;

  /**
   * Non null only when DiffUtil ran instead of the id differ, which happens when a model id
   * appears twice. See {@link IdDiffer}.
   */
  @Nullable final DiffUtil.DiffResult differResult;

  /**
   * True if both lists are non empty and every previous item is removed and every new item is
   * inserted, either because the lists shared no ids or because the controller asked for it with
   * {@link EpoxyController#replaceAllInsteadOfDiffing()}. A separate flag is needed because
   * {@link #noOp} also has two non empty lists and no differ result.
   */
  final boolean replacedAll;

  /** No changes were made to the models. */
  static DiffResult noOp(@Nullable List<? extends EpoxyModel<?>> models) {
    if (models == null) {
      models = Collections.emptyList();
    }
    return new DiffResult(models, models, null, null, false);
  }

  /** The previous list was empty and the given non empty list was inserted. */
  static DiffResult inserted(@NonNull List<? extends EpoxyModel<?>> newModels) {
    //noinspection unchecked
    return new DiffResult(Collections.EMPTY_LIST, newModels, null, null, false);
  }

  /** The previous list was non empty and the new list is empty. */
  static DiffResult clear(@NonNull List<? extends EpoxyModel<?>> previousModels) {
    //noinspection unchecked
    return new DiffResult(previousModels, Collections.EMPTY_LIST, null, null, false);
  }

  /**
   * The previous and new models are both non empty, and every previous item is replaced by the new
   * items without running the full differ: the lists share no ids, or the controller asked for it.
   */
  static DiffResult replaced(
      @NonNull List<? extends EpoxyModel<?>> previousModels,
      @NonNull List<? extends EpoxyModel<?>> newModels
  ) {
    return new DiffResult(previousModels, newModels, null, null, true);
  }

  /**
   * The previous and new models are both non empty and were diffed by model id.
   * There may be no changes, however.
   */
  static DiffResult idDiff(
      @NonNull List<? extends EpoxyModel<?>> previousModels,
      @NonNull List<? extends EpoxyModel<?>> newModels,
      @NonNull IdDiffResult idDiffResult
  ) {
    return new DiffResult(previousModels, newModels, idDiffResult, null, false);
  }

  /**
   * The previous and new models are both non empty and DiffUtil was run on them because a model
   * id appears twice. There may be no changes, however.
   */
  static DiffResult diff(
      @NonNull List<? extends EpoxyModel<?>> previousModels,
      @NonNull List<? extends EpoxyModel<?>> newModels,
      @NonNull DiffUtil.DiffResult differResult
  ) {
    return new DiffResult(previousModels, newModels, null, differResult, false);
  }

  private DiffResult(
      @NonNull List<? extends EpoxyModel<?>> previousModels,
      @NonNull List<? extends EpoxyModel<?>> newModels,
      @Nullable IdDiffResult idDiffResult,
      @Nullable DiffUtil.DiffResult differResult,
      boolean replacedAll
  ) {
    this.previousModels = previousModels;
    this.newModels = newModels;
    this.idDiffResult = idDiffResult;
    this.differResult = differResult;
    this.replacedAll = replacedAll;
  }

  public void dispatchTo(Adapter adapter) {
    dispatchTo(new AdapterListUpdateCallback(adapter));
  }

  public void dispatchTo(ListUpdateCallback callback) {
    if (idDiffResult != null) {
      idDiffResult.dispatchUpdatesTo(callback);
    } else if (differResult != null) {
      differResult.dispatchUpdatesTo(callback);
    } else if (replacedAll) {
      callback.onRemoved(0, previousModels.size());
      callback.onInserted(0, newModels.size());
    } else if (newModels.isEmpty() && !previousModels.isEmpty()) {
      callback.onRemoved(0, previousModels.size());
    } else if (!newModels.isEmpty() && previousModels.isEmpty()) {
      callback.onInserted(0, newModels.size());
    }

    // Else nothing changed!
  }
}
