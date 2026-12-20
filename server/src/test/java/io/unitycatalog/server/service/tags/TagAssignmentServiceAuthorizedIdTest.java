package io.unitycatalog.server.service.tags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.linecorp.armeria.common.HttpMethod;
import com.linecorp.armeria.common.HttpRequest;
import com.linecorp.armeria.common.util.SafeCloseable;
import com.linecorp.armeria.server.ServiceRequestContext;
import io.unitycatalog.server.auth.AllowingAuthorizer;
import io.unitycatalog.server.auth.decorator.UnityAccessDecorator;
import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.ColumnInfo;
import io.unitycatalog.server.model.ColumnTypeName;
import io.unitycatalog.server.model.CreateCatalog;
import io.unitycatalog.server.model.CreateEntityTagAssignment;
import io.unitycatalog.server.model.CreateSchema;
import io.unitycatalog.server.model.CreateTable;
import io.unitycatalog.server.model.EntityTagAssignment;
import io.unitycatalog.server.model.SecurableType;
import io.unitycatalog.server.model.TableType;
import io.unitycatalog.server.persist.Repositories;
import io.unitycatalog.server.service.TagAssignmentService;
import io.unitycatalog.server.testdatabase.TempDatabase;
import io.unitycatalog.server.testdatabase.TestDatabase;
import io.unitycatalog.server.utils.ServerProperties;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * With authorization enabled, every handler acts only on the id the access decorator authorized. A
 * handler that ignored it would fall back to resolving the name, which a drop and re-create can
 * redirect, so the handoff from the decorator to the repository is pinned here, below REST.
 */
class TagAssignmentServiceAuthorizedIdTest {
  private static final String TABLE = "c.s.t";

  @TempDatabase private TestDatabase testDatabase;

  private Repositories repositories;
  private TagAssignmentService service;

  @BeforeEach
  void setUp() throws Exception {
    // Seed with authorization off, which needs no principal; the service under test has it on.
    repositories =
        new Repositories(testDatabase.sessionFactory(), new ServerProperties(new Properties()));
    repositories.getMetastoreRepository().initMetastoreIfNeeded();
    Properties properties = new Properties();
    properties.setProperty("server.authorization", "enable");
    ServerProperties serverProperties = new ServerProperties(properties);
    service =
        new TagAssignmentService(
            new AllowingAuthorizer(),
            new Repositories(testDatabase.sessionFactory(), serverProperties),
            serverProperties);
    inRequest(
        null,
        () -> {
          repositories.getCatalogRepository().addCatalog(new CreateCatalog().name("c"));
          repositories
              .getSchemaRepository()
              .createSchema(new CreateSchema().name("s").catalogName("c"));
          repositories
              .getTableRepository()
              .createTable(
                  new CreateTable()
                      .name("t")
                      .catalogName("c")
                      .schemaName("s")
                      .tableType(TableType.VIEW)
                      .viewDefinition("SELECT 1 AS c")
                      .columns(
                          List.of(
                              new ColumnInfo()
                                  .name("c")
                                  .typeName(ColumnTypeName.INT)
                                  .typeText("int")
                                  .typeJson(
                                      "{\"name\":\"c\",\"type\":\"integer\",\"nullable\":true,"
                                          + "\"metadata\":{}}")
                                  .position(0)
                                  .nullable(true))));
          repositories
              .getTagAssignmentRepository()
              .create(new TagEntity.Table("c", "s", "t"), Optional.empty(), "pii", "1");
        });
  }

  /** The five handlers, each called on the tag of {@code TABLE} under the request context. */
  private static Stream<Arguments> handlers() {
    return Stream.of(
        handler("create", s -> s.createEntityTagAssignment(create("other"))),
        handler("get", s -> s.getEntityTagAssignment("tables", TABLE, "pii")),
        handler(
            "update",
            s ->
                s.updateEntityTagAssignment(
                    "tables",
                    TABLE,
                    "pii",
                    Optional.of("tag_value"),
                    new EntityTagAssignment().tagValue("changed"))),
        handler("delete", s -> s.deleteEntityTagAssignment("tables", TABLE, "pii")),
        handler(
            "list",
            s -> s.listEntityTagAssignments("tables", TABLE, Optional.empty(), Optional.empty())));
  }

  private static Arguments handler(String name, Function<TagAssignmentService, Object> call) {
    return Arguments.of(name, call);
  }

  private static CreateEntityTagAssignment create(String key) {
    return new CreateEntityTagAssignment()
        .entityType("tables")
        .entityName(TABLE)
        .tagKey(key)
        .tagValue("v");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("handlers")
  void handlerWithAnAuthorizedIdOfTheCurrentTableActs(
      String name, Function<TagAssignmentService, Object> call) throws Exception {
    Map<SecurableType, UUID> ids = Map.of(SecurableType.TABLE, tableId());

    assertThat(inRequest(ids, () -> call.apply(service))).isNotNull();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("handlers")
  void handlerWithAStaleAuthorizedIdIsNotFoundAndChangesNothing(
      String name, Function<TagAssignmentService, Object> call) throws Exception {
    Map<SecurableType, UUID> ids = Map.of(SecurableType.TABLE, UUID.randomUUID());

    assertThatThrownBy(() -> inRequest(ids, () -> call.apply(service)))
        .isInstanceOfSatisfying(
            BaseException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));

    assertThat(tagRows()).as("only the tag from setUp").isEqualTo(1);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("handlers")
  void handlerWithoutAnAuthorizedIdIsPermissionDenied(
      String name, Function<TagAssignmentService, Object> call) {
    for (Map<SecurableType, UUID> ids :
        List.<Map<SecurableType, UUID>>of(
            Map.of(), Map.of(SecurableType.CATALOG, UUID.randomUUID()))) {
      assertThatThrownBy(() -> inRequest(ids, () -> call.apply(service)))
          .isInstanceOfSatisfying(
              BaseException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }
    assertThatThrownBy(() -> inRequest(null, () -> call.apply(service)))
        .isInstanceOfSatisfying(
            BaseException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    assertThat(tagRows()).isEqualTo(1);
  }

  @Test
  void theAuthorizedIdOfAnotherSecurableTypeDoesNotAuthorizeTheTable() {
    Map<SecurableType, UUID> ids = Map.of(SecurableType.VOLUME, tableId());

    assertThatThrownBy(
            () -> inRequest(ids, () -> service.getEntityTagAssignment("tables", TABLE, "pii")))
        .isInstanceOfSatisfying(
            BaseException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PERMISSION_DENIED));
  }

  private UUID tableId() {
    try (Session session = testDatabase.sessionFactory().openSession()) {
      return session
          .createSelectionQuery("SELECT id FROM TableInfoDAO WHERE name = 't'", UUID.class)
          .getSingleResult();
    }
  }

  private long tagRows() {
    try (Session session = testDatabase.sessionFactory().openSession()) {
      return session
          .createSelectionQuery("SELECT count(*) FROM TagAssignmentDAO", Long.class)
          .getSingleResult();
    }
  }

  /** Runs under a request context that carries the decorator's authorized ids, when given. */
  private static <T> T inRequest(
      Map<SecurableType, UUID> authorizedIds, java.util.concurrent.Callable<T> call)
      throws Exception {
    ServiceRequestContext ctx = ServiceRequestContext.of(HttpRequest.of(HttpMethod.POST, "/"));
    if (authorizedIds != null) {
      ctx.setAttr(UnityAccessDecorator.AUTHORIZED_RESOURCE_IDS, authorizedIds);
    }
    try (SafeCloseable ignored = ctx.push()) {
      return call.call();
    }
  }

  private static void inRequest(Map<SecurableType, UUID> authorizedIds, ThrowingRunnable run)
      throws Exception {
    inRequest(
        authorizedIds,
        () -> {
          run.run();
          return null;
        });
  }

  private interface ThrowingRunnable {
    void run() throws Exception;
  }
}
