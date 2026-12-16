package com.airbnb.epoxy;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView.AdapterDataObserver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * When the previous and new models share no ids, AsyncEpoxyDiffer reports that every item was
 * replaced.
 */
@RunWith(RobolectricTestRunner.class)
public class DisjointIdsDiffTest {

  private final List<TestModel> models = new ArrayList<>();
  private final AdapterDataObserver observer = mock(AdapterDataObserver.class);
  private DiffResult lastResult;

  private final EpoxyController controller = new EpoxyController() {
    @Override
    protected void buildModels() {
      add(models);
    }
  };

  @Before
  public void setUp() {
    controller.addModelBuildListener(new OnModelBuildFinishedListener() {
      @Override
      public void onModelBuildFinished(@NonNull DiffResult result) {
        lastResult = result;
      }
    });
    controller.getAdapter().registerAdapterDataObserver(observer);
  }

  @Test
  public void replacesEveryItemWithoutDiffingWhenNoIdIsShared() {
    // Given: a single placeholder model is shown.
    build(100);

    // When: it is replaced by models that share no id with it.
    build(1, 2, 3, 4, 5);

    // Then
    assertNull(lastResult.idDiffResult);
    assertNull(lastResult.differResult);
    assertTrue(lastResult.replacedAll);
    InOrder inOrder = inOrder(observer);
    inOrder.verify(observer).onItemRangeInserted(0, 1);
    inOrder.verify(observer).onItemRangeRemoved(0, 1);
    inOrder.verify(observer).onItemRangeInserted(0, 5);
    verifyNoMoreInteractions(observer);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void skipsDiffUtilWhenTheSmallerListHasDuplicateIdsAndNoIdIsShared() {
    // Given
    build(77, 77);

    // When: the smaller list is first the old list, then the new list.
    build(1, 2, 3, 4);
    DiffResult expanded = lastResult;
    build(77, 77);

    // Then
    assertTrue(expanded.replacedAll);
    assertNull(expanded.differResult);
    assertTrue(lastResult.replacedAll);
    assertNull(lastResult.differResult);
    InOrder inOrder = inOrder(observer);
    inOrder.verify(observer).onItemRangeInserted(0, 2);
    inOrder.verify(observer).onItemRangeRemoved(0, 2);
    inOrder.verify(observer).onItemRangeInserted(0, 4);
    inOrder.verify(observer).onItemRangeRemoved(0, 4);
    inOrder.verify(observer).onItemRangeInserted(0, 2);
    verifyNoMoreInteractions(observer);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void fallsBackToDiffUtilWhenAnIdAfterTheDuplicateIsShared() {
    // Given
    build(77, 77, 42);

    // When
    build(1, 42, 3, 4);

    // Then
    assertFalse(lastResult.replacedAll);
    assertNotNull(lastResult.differResult);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void replacingOneModelWithManyKeepsTheAdapterCorrect() {
    // Given
    build(-1);

    // When
    long[] ids = new long[20_000];
    for (int i = 0; i < ids.length; i++) {
      ids[i] = i;
    }
    build(ids);

    // Then
    assertTrue(lastResult.replacedAll);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void diffsWhenOnlyAMiddleIdIsShared() {
    // Given
    build(1, 2, 3);

    // When: the first and last ids differ, but id 2 is kept.
    build(10, 2, 30);

    // Then
    assertNotNull(lastResult.idDiffResult);
    assertFalse(lastResult.replacedAll);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void diffsWhenTheFirstIdIsKept() {
    // Given
    build(1, 2);

    // When
    build(1, 3, 4);

    // Then
    assertNotNull(lastResult.idDiffResult);
    assertFalse(lastResult.replacedAll);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void diffsWhenOnlyTheLastIdIsKept() {
    // Given
    build(1, 2, 3);

    // When
    build(4, 5, 3);

    // Then
    assertNotNull(lastResult.idDiffResult);
    assertFalse(lastResult.replacedAll);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void diffsWhenASharedIdIsOnlyInTheMiddleOfTheLongerList() {
    // Given
    build(4, 5, 6, 7, 2);

    // When
    build(1, 2, 3);

    // Then
    assertNotNull(lastResult.idDiffResult);
    assertFalse(lastResult.replacedAll);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  private void build(long... ids) {
    models.clear();
    models.addAll(modelsOf(ids));
    controller.requestModelBuild();
    // Builds after the first one are posted to the main thread.
    ShadowLooper.idleMainLooper();
  }

  private static List<TestModel> modelsOf(long... ids) {
    TestModel[] result = new TestModel[ids.length];
    for (int i = 0; i < ids.length; i++) {
      result[i] = new TestModel(ids[i]);
    }
    return Arrays.asList(result);
  }
}
