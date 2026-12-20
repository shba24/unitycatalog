package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.CreateSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The one-assignment-per-key rule and the 50-tag limit hold under concurrent writes. */
public class SdkTagAssignmentConcurrencyTest extends SdkTagAssignmentTestEnv {
  private static final int ROUNDS = 5;
  private static final int CONFLICT = 409;
  private static final int BAD_REQUEST = 400;

  /** Runs both creates at the same time and returns the HTTP status of each: 200 for success. */
  private List<Integer> race(CreateEntityTagAssignment first, CreateEntityTagAssignment second)
      throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results = new ArrayList<>();
      for (CreateEntityTagAssignment request : List.of(first, second)) {
        Callable<Integer> create =
            () -> {
              start.await();
              try {
                tagsApi.createEntityTagAssignment(request);
                return 200;
              } catch (ApiException e) {
                return e.getCode();
              }
            };
        results.add(executor.submit(create));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> result : results) {
        statuses.add(result.get(60, TimeUnit.SECONDS));
      }
      return statuses;
    } finally {
      executor.shutdownNow();
    }
  }

  private String createSchema(int round) throws ApiException {
    String name = "race" + round;
    schemaOperations.createSchema(new CreateSchema().name(name).catalogName(CATALOG_NAME));
    return CATALOG_NAME + "." + name;
  }

  @Test
  public void concurrentCreatesOfOneKeyStoreOneTag() throws Exception {
    for (int round = 0; round < ROUNDS; round++) {
      String schema = createSchema(round);

      List<Integer> statuses =
          race(
              createRequest("schemas", schema, "same", "first"),
              createRequest("schemas", schema, "same", "second"));

      assertThat(statuses).containsExactlyInAnyOrder(200, CONFLICT);
      assertThat(keys("schemas", schema)).containsExactly("same");
    }
  }

  @Test
  public void concurrentCreatesAt49TagsStoreExactly50() throws Exception {
    for (int round = 0; round < ROUNDS; round++) {
      String schema = createSchema(round);
      for (int i = 0; i < 49; i++) {
        create("schemas", schema, "key" + i, "");
      }

      List<Integer> statuses =
          race(
              createRequest("schemas", schema, "left", ""),
              createRequest("schemas", schema, "right", ""));

      assertThat(statuses).containsExactlyInAnyOrder(200, BAD_REQUEST);
      assertThat(keys("schemas", schema)).hasSize(50);
    }
  }
}
