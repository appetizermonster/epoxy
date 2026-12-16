package com.airbnb.epoxy;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView.AdapterDataObserver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * A controller can ask for the models of one build to replace every current item instead of being
 * diffed, for example after re-sorting.
 */
@RunWith(RobolectricTestRunner.class)
public class ReplaceAllInsteadOfDiffingTest {

  private final List<TestModel> models = new ArrayList<>();
  private final AdapterDataObserver observer = mock(AdapterDataObserver.class);
  private boolean replaceAllInNextBuild;
  private DiffResult lastResult;

  private final EpoxyController controller = new EpoxyController() {
    @Override
    protected void buildModels() {
      if (replaceAllInNextBuild) {
        replaceAllInsteadOfDiffing();
      }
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
  public void replacesEveryItemWhenAskedEvenIfIdsAreShared() {
    // Given
    build(false, 1, 2, 3);
    clearInvocations(observer);

    // When: the same ids come back in a different order.
    build(true, 3, 1, 2);

    // Then
    assertNull(lastResult.idDiffResult);
    assertNull(lastResult.differResult);
    assertTrue(lastResult.replacedAll);
    InOrder inOrder = inOrder(observer);
    inOrder.verify(observer).onItemRangeRemoved(0, 3);
    inOrder.verify(observer).onItemRangeInserted(0, 3);
    verifyNoMoreInteractions(observer);
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test
  public void onlyTheBuildThatAskedReplacesEverything() {
    // Given: one build replaced everything.
    build(false, 1, 2, 3);
    build(true, 3, 1, 2);
    clearInvocations(observer);

    // When: the next build does not ask for it.
    build(false, 3, 2, 1);

    // Then: it is diffed as usual.
    assertNotNull(lastResult.idDiffResult);
    assertFalse(lastResult.replacedAll);
    verify(observer, never()).onItemRangeRemoved(0, 3);
    verify(observer, never()).onItemRangeInserted(anyInt(), anyInt());
    assertEquals(models, controller.getAdapter().getCurrentModels());
  }

  @Test(expected = IllegalEpoxyUsage.class)
  public void cannotBeCalledOutsideBuildModels() {
    controller.replaceAllInsteadOfDiffing();
  }

  private void build(boolean replaceAll, long... ids) {
    replaceAllInNextBuild = replaceAll;
    models.clear();
    for (long id : ids) {
      models.add(new TestModel(id));
    }
    controller.requestModelBuild();
    // Builds after the first one are posted to the main thread.
    ShadowLooper.idleMainLooper();
  }
}
