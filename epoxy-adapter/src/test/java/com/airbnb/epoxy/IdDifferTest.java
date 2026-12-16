package com.airbnb.epoxy;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.DiffUtil.ItemCallback;
import androidx.recyclerview.widget.ListUpdateCallback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * {@link IdDiffer} must produce updates that turn the old list into the new one, and as few of them
 * as DiffUtil does.
 */
@RunWith(RobolectricTestRunner.class)
public class IdDifferTest {

  /** The same callback {@link EpoxyControllerAdapter} uses, counting content comparisons. */
  private static final class CountingCallback extends ItemCallback<EpoxyModel<?>> {
    int contentComparisons;

    @Override
    public boolean areItemsTheSame(@NonNull EpoxyModel<?> oldItem, @NonNull EpoxyModel<?> newItem) {
      return oldItem.id() == newItem.id();
    }

    @Override
    public boolean areContentsTheSame(
        @NonNull EpoxyModel<?> oldItem,
        @NonNull EpoxyModel<?> newItem
    ) {
      contentComparisons++;
      return oldItem.equals(newItem);
    }

    @Override
    public Object getChangePayload(@NonNull EpoxyModel<?> oldItem, @NonNull EpoxyModel<?> newItem) {
      return new DiffPayload(oldItem);
    }
  }

  /** Applies updates to a copy of the old list. An inserted position holds null. */
  private static final class AppliedUpdates implements ListUpdateCallback {
    final List<EpoxyModel<?>> list;
    final List<String> updates = new ArrayList<>();
    int removed;
    int inserted;
    int moved;
    int changed;

    AppliedUpdates(List<? extends EpoxyModel<?>> oldList) {
      list = new ArrayList<>(oldList);
    }

    @Override
    public void onInserted(int position, int count) {
      updates.add("insert " + position + " x" + count);
      inserted += count;
      list.addAll(position, Collections.<EpoxyModel<?>>nCopies(count, null));
    }

    @Override
    public void onRemoved(int position, int count) {
      updates.add("remove " + position + " x" + count);
      removed += count;
      list.subList(position, position + count).clear();
    }

    @Override
    public void onMoved(int fromPosition, int toPosition) {
      updates.add("move " + fromPosition + " -> " + toPosition);
      moved++;
      list.add(toPosition, list.remove(fromPosition));
    }

    @Override
    public void onChanged(int position, int count, @Nullable Object payload) {
      updates.add("change " + position + " x" + count);
      changed += count;
      for (int i = position; i < position + count; i++) {
        // The payload must carry the old model of the item that is at this position now.
        EpoxyModel<?> oldModel = list.get(i);
        assertNotNull("changed an inserted item at " + i, oldModel);
        assertSame(oldModel, DiffPayload.getModelFromPayload(
            Collections.<Object>singletonList(payload), oldModel.id()));
      }
    }

    void assertTurnedInto(List<? extends EpoxyModel<?>> newList) {
      assertEquals(newList.size(), list.size());
      for (int i = 0; i < newList.size(); i++) {
        EpoxyModel<?> model = list.get(i);
        if (model != null) {
          assertEquals("position " + i, newList.get(i).id(), model.id());
        }
      }
    }
  }

  @Test
  public void filteringOnlyRemovesTheModelsThatAreGone() {
    // Given
    List<TestModel> oldList = modelsOf(1, 2, 3, 4, 5, 6, 7, 8);
    List<TestModel> newList = sameModels(oldList, 2, 5, 6);

    // When
    AppliedUpdates updates = diff(oldList, newList);

    // Then
    assertEquals(Arrays.asList("remove 6 x2", "remove 2 x2", "remove 0 x1"), updates.updates);
    updates.assertTurnedInto(newList);
  }

  @Test
  public void clearingAFilterOnlyInsertsTheModelsThatCameBack() {
    // Given
    List<TestModel> newList = modelsOf(1, 2, 3, 4, 5, 6, 7, 8);
    List<TestModel> oldList = sameModels(newList, 2, 5, 6);

    // When
    AppliedUpdates updates = diff(oldList, newList);

    // Then
    assertEquals(Arrays.asList("insert 3 x2", "insert 1 x2", "insert 0 x1"), updates.updates);
    updates.assertTurnedInto(newList);
  }

  @Test
  public void aModelWithChangedContentsIsReportedAsChangedWhereverItIs() {
    // Given: the first, a middle and the last model change; the middle one sits between a removal
    // and an insertion so it is inside the diffed window.
    List<TestModel> oldList = modelsOf(1, 2, 3, 4, 5);
    List<TestModel> newList = new ArrayList<>(Arrays.asList(
        new TestModel(1).value(-1),
        oldList.get(2),
        new TestModel(4).value(-1),
        new TestModel(9),
        new TestModel(5).value(-1)
    ));

    // When
    AppliedUpdates updates = diff(oldList, newList);

    // Then
    assertEquals(
        Arrays.asList("change 4 x1", "insert 4 x1", "change 3 x1", "remove 1 x1", "change 0 x1"),
        updates.updates
    );
    updates.assertTurnedInto(newList);
  }

  @Test
  public void aSingleMovedModelIsOneMove() {
    // Given
    List<TestModel> oldList = modelsOf(1, 2, 3, 4, 5, 6);
    List<TestModel> newList = sameModels(oldList, 1, 3, 4, 5, 2, 6);

    // When
    AppliedUpdates updates = diff(oldList, newList);

    // Then
    assertEquals(Collections.singletonList("move 1 -> 4"), updates.updates);
    updates.assertTurnedInto(newList);
  }

  @Test
  public void aMovedModelWithChangedContentsIsMovedAndChanged() {
    // Given
    List<TestModel> oldList = modelsOf(1, 2, 3, 4);
    List<TestModel> newList = new ArrayList<>(Arrays.asList(
        oldList.get(1), oldList.get(2), oldList.get(3), new TestModel(1).value(-1)
    ));

    // When
    AppliedUpdates updates = diff(oldList, newList);

    // Then
    assertEquals(1, updates.moved);
    assertEquals(1, updates.changed);
    updates.assertTurnedInto(newList);
  }

  @Test
  public void identicalListsDispatchNothingAndCompareEachModelOnce() {
    // Given
    List<TestModel> oldList = modelsOf(1, 2, 3, 4);
    CountingCallback callback = new CountingCallback();

    // When
    IdDiffResult result = IdDiffer.calculate(oldList, new ArrayList<>(oldList), callback);
    AppliedUpdates updates = new AppliedUpdates(oldList);
    result.dispatchUpdatesTo(updates);

    // Then
    assertTrue(updates.updates.isEmpty());
    assertEquals(4, callback.contentComparisons);
    assertFalse(result.sharesNoModel());
  }

  @Test
  public void listsWithoutACommonIdShareNoModel() {
    // Given
    List<TestModel> oldList = modelsOf(1, 2, 3);
    List<TestModel> newList = modelsOf(4, 5);

    // When
    IdDiffResult result = IdDiffer.calculate(oldList, newList, new CountingCallback());
    AppliedUpdates updates = new AppliedUpdates(oldList);
    result.dispatchUpdatesTo(updates);

    // Then
    assertTrue(result.sharesNoModel());
    assertEquals(Arrays.asList("remove 0 x3", "insert 0 x2"), updates.updates);
  }

  @Test
  public void aDuplicateIdInTheNewListFallsBack() {
    assertNull(IdDiffer.calculate(modelsOf(1, 2, 3), modelsOf(7, 2, 2), new CountingCallback()));
  }

  @Test
  public void aDuplicateIdInTheOldListFallsBack() {
    assertNull(IdDiffer.calculate(modelsOf(7, 2, 2, 8), modelsOf(1, 2, 3), new CountingCallback()));
  }

  @Test
  public void theControllerStaysCorrectWhenIdsAreDuplicated() {
    // Given
    final List<TestModel> models = new ArrayList<>(modelsOf(1, 2, 3));
    final DiffResult[] lastResult = new DiffResult[1];
    EpoxyController controller = new EpoxyController() {
      @Override
      protected void buildModels() {
        add(models);
      }
    };
    controller.addModelBuildListener(new OnModelBuildFinishedListener() {
      @Override
      public void onModelBuildFinished(@NonNull DiffResult result) {
        lastResult[0] = result;
      }
    });
    controller.requestModelBuild();

    // When: the next build has the same id twice.
    models.clear();
    models.addAll(modelsOf(7, 2, 2));
    controller.requestModelBuild();
    org.robolectric.shadows.ShadowLooper.idleMainLooper();

    // Then: DiffUtil ran, as it did before the id differ existed.
    assertNull(lastResult[0].idDiffResult);
    assertNotNull(lastResult[0].differResult);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void randomUpdatesMatchDiffUtil() {
    Random random = new Random(42);
    for (int run = 0; run < 20_000; run++) {
      // Given: a new list made from the old one by removing, changing, reordering and inserting.
      int oldSize = random.nextInt(40);
      List<TestModel> oldList = new ArrayList<>();
      for (int i = 0; i < oldSize; i++) {
        oldList.add(new TestModel(i).value(0));
      }
      List<TestModel> newList = new ArrayList<>();
      for (TestModel model : oldList) {
        if (random.nextInt(100) < 30) {
          continue;
        }
        newList.add(random.nextInt(5) == 0 ? new TestModel(model.id()).value(1) : model);
      }
      int reordering = random.nextInt(4);
      if (reordering == 1) {
        Collections.shuffle(newList, random);
      } else if (reordering == 2) {
        for (int moves = random.nextInt(4); moves > 0 && newList.size() > 1; moves--) {
          newList.add(random.nextInt(newList.size()), newList.remove(random.nextInt(newList.size())));
        }
      }
      for (int inserts = random.nextInt(6); inserts > 0; inserts--) {
        newList.add(random.nextInt(newList.size() + 1), new TestModel(1000 + run * 10L + inserts));
      }
      if (oldList.isEmpty() || newList.isEmpty()) {
        // AsyncEpoxyDiffer handles empty lists before diffing.
        continue;
      }

      // When
      final CountingCallback callback = new CountingCallback();
      IdDiffResult result = IdDiffer.calculate(oldList, newList, callback);
      AppliedUpdates actual = new AppliedUpdates(oldList);
      result.dispatchUpdatesTo(actual);

      AppliedUpdates expected = new AppliedUpdates(oldList);
      DiffUtil.calculateDiff(new ListCallback(oldList, newList, callback))
          .dispatchUpdatesTo(expected);

      // Then
      String message = "run " + run + " old " + ids(oldList) + " new " + ids(newList)
          + " updates " + actual.updates;
      actual.assertTurnedInto(newList);
      assertEquals(message, expected.removed, actual.removed);
      assertEquals(message, expected.inserted, actual.inserted);
      assertEquals(message, expected.moved, actual.moved);
      assertEquals(message, expected.changed, actual.changed);
    }
  }

  @Test
  public void aLargeFilteredListIsDiffedWithoutSearching() {
    // Given: 20,000 models filtered down to every 60th. DiffUtil takes hundreds of milliseconds.
    List<TestModel> oldList = new ArrayList<>();
    List<TestModel> newList = new ArrayList<>();
    for (int i = 0; i < 20_000; i++) {
      TestModel model = new TestModel(i);
      oldList.add(model);
      if (i % 60 == 30) {
        newList.add(model);
      }
    }
    CountingCallback callback = new CountingCallback();

    // When
    IdDiffResult result = IdDiffer.calculate(oldList, newList, callback);
    AppliedUpdates updates = new AppliedUpdates(oldList);
    result.dispatchUpdatesTo(updates);

    // Then: one content comparison per kept model, and nothing else is compared.
    assertEquals(newList.size(), callback.contentComparisons);
    assertEquals(oldList.size() - newList.size(), updates.removed);
    assertEquals(0, updates.inserted + updates.moved + updates.changed);
    updates.assertTurnedInto(newList);
  }

  private static AppliedUpdates diff(
      List<? extends EpoxyModel<?>> oldList,
      List<? extends EpoxyModel<?>> newList
  ) {
    IdDiffResult result = IdDiffer.calculate(oldList, newList, new CountingCallback());
    AppliedUpdates updates = new AppliedUpdates(oldList);
    result.dispatchUpdatesTo(updates);
    return updates;
  }

  private static List<TestModel> modelsOf(long... ids) {
    List<TestModel> result = new ArrayList<>();
    for (long id : ids) {
      result.add(new TestModel(id));
    }
    return result;
  }

  /** The models of {@code source} with the given ids, as the same instances. */
  private static List<TestModel> sameModels(List<TestModel> source, long... ids) {
    List<TestModel> result = new ArrayList<>();
    for (long id : ids) {
      for (TestModel model : source) {
        if (model.id() == id) {
          result.add(model);
        }
      }
    }
    assertEquals(ids.length, result.size());
    return result;
  }

  private static List<Long> ids(List<? extends EpoxyModel<?>> models) {
    List<Long> result = new ArrayList<>();
    for (EpoxyModel<?> model : models) {
      result.add(model.id());
    }
    return result;
  }

  private static final class ListCallback extends DiffUtil.Callback {
    private final List<? extends EpoxyModel<?>> oldList;
    private final List<? extends EpoxyModel<?>> newList;
    private final ItemCallback<EpoxyModel<?>> callback;

    ListCallback(
        List<? extends EpoxyModel<?>> oldList,
        List<? extends EpoxyModel<?>> newList,
        ItemCallback<EpoxyModel<?>> callback
    ) {
      this.oldList = oldList;
      this.newList = newList;
      this.callback = callback;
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
      return callback.areItemsTheSame(oldList.get(oldItemPosition), newList.get(newItemPosition));
    }

    @Override
    public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
      return callback.areContentsTheSame(
          oldList.get(oldItemPosition), newList.get(newItemPosition));
    }

    @Nullable
    @Override
    public Object getChangePayload(int oldItemPosition, int newItemPosition) {
      return callback.getChangePayload(oldList.get(oldItemPosition), newList.get(newItemPosition));
    }
  }
}
