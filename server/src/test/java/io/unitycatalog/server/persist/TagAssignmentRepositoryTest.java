package io.unitycatalog.server.persist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.linecorp.armeria.common.HttpMethod;
import com.linecorp.armeria.common.HttpRequest;
import com.linecorp.armeria.common.util.SafeCloseable;
import com.linecorp.armeria.server.ServiceRequestContext;
import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.ColumnInfo;
import io.unitycatalog.server.model.ColumnTypeName;
import io.unitycatalog.server.model.CreateCatalog;
import io.unitycatalog.server.model.CreateSchema;
import io.unitycatalog.server.model.CreateTable;
import io.unitycatalog.server.model.CreateVolumeRequestContent;
import io.unitycatalog.server.model.EntityTagAssignment;
import io.unitycatalog.server.model.TableType;
import io.unitycatalog.server.model.VolumeType;
import io.unitycatalog.server.persist.dao.TagAssignmentDAO;
import io.unitycatalog.server.service.tags.TagEntity;
import io.unitycatalog.server.testdatabase.TempDatabase;
import io.unitycatalog.server.testdatabase.TestDatabase;
import io.unitycatalog.server.utils.ServerProperties;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A tag request acts only on the object the access decorator authorized. The race it guards, a drop
 * and re-create of the name between the check and the write, has no REST seam, so it is shown here
 * by passing the id of the dropped object.
 */
class TagAssignmentRepositoryTest {
  private static final String CATALOG = "c";
  private static final String SCHEMA = "s";
  private static final TagEntity TABLE = new TagEntity.Table(CATALOG, SCHEMA, "t");
  private static final TagEntity VOLUME = new TagEntity.Volume(CATALOG, SCHEMA, "v");

  @TempDatabase private TestDatabase testDatabase;

  private Repositories repositories;
  private TagAssignmentRepository tags;

  @BeforeEach
  void setUp() throws Exception {
    repositories =
        new Repositories(testDatabase.sessionFactory(), new ServerProperties(new Properties()));
    repositories.getMetastoreRepository().initMetastoreIfNeeded();
    tags = repositories.getTagAssignmentRepository();
    inRequest(
        () -> {
          repositories.getCatalogRepository().addCatalog(new CreateCatalog().name(CATALOG));
          repositories
              .getSchemaRepository()
              .createSchema(new CreateSchema().name(SCHEMA).catalogName(CATALOG));
          createTable();
          createVolume();
          return null;
        });
  }

  private void createTable() {
    repositories
        .getTableRepository()
        .createTable(
            new CreateTable()
                .name("t")
                .catalogName(CATALOG)
                .schemaName(SCHEMA)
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
  }

  private void createVolume() {
    repositories
        .getVolumeRepository()
        .createVolume(
            new CreateVolumeRequestContent()
                .name("v")
                .catalogName(CATALOG)
                .schemaName(SCHEMA)
                .volumeType(VolumeType.EXTERNAL)
                .storageLocation("s3://bucket/volume"));
  }

  private UUID idOf(TagEntity entity) {
    try (Session session = testDatabase.sessionFactory().openSession()) {
      String hql =
          entity instanceof TagEntity.Volume
              ? "SELECT id FROM VolumeInfoDAO WHERE name = 'v'"
              : "SELECT id FROM TableInfoDAO WHERE name = 't'";
      return session.createSelectionQuery(hql, UUID.class).getSingleResult();
    }
  }

  /** Drops the entity and creates another under the same name; returns the new id. */
  private UUID dropAndRecreate(TagEntity entity) throws Exception {
    return inRequest(
        () -> {
          if (entity instanceof TagEntity.Volume) {
            repositories.getVolumeRepository().deleteVolume("c.s.v");
            createVolume();
          } else {
            repositories.getTableRepository().deleteTable("c.s.t");
            createTable();
          }
          return idOf(entity);
        });
  }

  private long rows(UUID entityId) {
    try (Session session = testDatabase.sessionFactory().openSession()) {
      return session
          .createQuery("SELECT count(*) FROM TagAssignmentDAO WHERE entityId = :id", Long.class)
          .setParameter("id", entityId)
          .getSingleResult();
    }
  }

  private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BaseException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  @Test
  void requestAuthorizedOnADroppedTableActsOnNothing() throws Exception {
    UUID oldId = idOf(TABLE);
    UUID newId = dropAndRecreate(TABLE);
    assertThat(newId).isNotEqualTo(oldId);
    inRequest(() -> tags.create(TABLE, Optional.of(newId), "pii", "new"));
    Optional<UUID> stale = Optional.of(oldId);

    assertNotFound(() -> inRequest(() -> tags.create(TABLE, stale, "other", "x")));
    assertNotFound(() -> inRequest(() -> tags.update(TABLE, stale, "pii", "changed")));
    assertNotFound(
        () ->
            inRequest(
                () -> {
                  tags.delete(TABLE, stale, "pii");
                  return null;
                }));
    assertNotFound(() -> tags.get(TABLE, stale, "pii"));
    assertNotFound(() -> tags.list(TABLE, stale, Optional.empty(), Optional.empty()));

    assertThat(rows(newId)).isEqualTo(1);
    assertThat(tags.get(TABLE, Optional.of(newId), "pii").getTagValue()).isEqualTo("new");
  }

  @Test
  void createAuthorizedOnADroppedVolumeWritesNothing() throws Exception {
    UUID oldId = idOf(VOLUME);
    UUID newId = dropAndRecreate(VOLUME);

    assertNotFound(() -> inRequest(() -> tags.create(VOLUME, Optional.of(oldId), "pii", "x")));

    assertThat(rows(newId)).isZero();
    assertThat(rows(oldId)).isZero();
  }

  @Test
  void requestAuthorizedOnTheCurrentObjectOrOnNothingActsOnTheName() throws Exception {
    UUID id = idOf(TABLE);

    EntityTagAssignment authorized = inRequest(() -> tags.create(TABLE, Optional.of(id), "a", "1"));
    EntityTagAssignment unchecked = inRequest(() -> tags.create(TABLE, Optional.empty(), "b", "2"));

    assertThat(authorized.getTagValue()).isEqualTo("1");
    assertThat(unchecked.getTagValue()).isEqualTo("2");
    assertThat(rows(id)).isEqualTo(2);
  }

  @Test
  void droppingAnEntityDeletesItsTagsAndItsColumnTags() throws Exception {
    UUID id = idOf(TABLE);
    inRequest(() -> tags.create(TABLE, Optional.of(id), "a", "1"));
    inRequest(
        () ->
            tags.create(
                new TagEntity.Column(CATALOG, SCHEMA, "t", "c"), Optional.of(id), "pii", "1"));
    assertThat(rows(id)).isEqualTo(2);

    dropAndRecreate(TABLE);

    assertThat(rows(id)).isZero();
    try (Session session = testDatabase.sessionFactory().openSession()) {
      assertThat(session.createQuery("FROM TagAssignmentDAO", TagAssignmentDAO.class).list())
          .isEmpty();
    }
  }

  private UUID idOf(String entity, String name) {
    try (Session session = testDatabase.sessionFactory().openSession()) {
      return session
          .createSelectionQuery("SELECT id FROM " + entity + " WHERE name = :name", UUID.class)
          .setParameter("name", name)
          .getSingleResult();
    }
  }

  private void tag(TagEntity entity, UUID id) throws Exception {
    inRequest(() -> tags.create(entity, Optional.of(id), "pii", "1"));
  }

  @Test
  void forceDroppingACatalogDeletesTheTagsOfEverythingInIt() throws Exception {
    UUID catalog = idOf("CatalogInfoDAO", CATALOG);
    UUID schema = idOf("SchemaInfoDAO", SCHEMA);
    UUID table = idOf(TABLE);
    UUID volume = idOf(VOLUME);
    tag(new TagEntity.Catalog(CATALOG), catalog);
    tag(new TagEntity.Schema(CATALOG, SCHEMA), schema);
    tag(TABLE, table);
    tag(new TagEntity.Column(CATALOG, SCHEMA, "t", "c"), table);
    tag(VOLUME, volume);
    assertThat(rows(catalog) + rows(schema) + rows(table) + rows(volume)).isEqualTo(5);

    inRequest(() -> repositories.getCatalogRepository().deleteCatalog(CATALOG, true));

    assertThat(rows(catalog)).as("catalog").isZero();
    assertThat(rows(schema)).as("schema").isZero();
    assertThat(rows(table)).as("table and its columns").isZero();
    assertThat(rows(volume)).as("volume").isZero();
  }

  @Test
  void droppingAnEmptyCatalogOrSchemaOrAVolumeDeletesItsTags() throws Exception {
    inRequest(
        () -> {
          repositories.getCatalogRepository().addCatalog(new CreateCatalog().name("c2"));
          repositories
              .getSchemaRepository()
              .createSchema(new CreateSchema().name("s2").catalogName("c2"));
          return null;
        });
    UUID catalog = idOf("CatalogInfoDAO", "c2");
    UUID schema = idOf("SchemaInfoDAO", "s2");
    UUID volume = idOf(VOLUME);
    tag(new TagEntity.Catalog("c2"), catalog);
    tag(new TagEntity.Schema("c2", "s2"), schema);
    tag(VOLUME, volume);

    inRequest(
        () -> {
          repositories.getVolumeRepository().deleteVolume("c.s.v");
          return null;
        });
    inRequest(() -> repositories.getSchemaRepository().deleteSchema("c2.s2", false));
    inRequest(() -> repositories.getCatalogRepository().deleteCatalog("c2", false));

    assertThat(rows(volume)).as("volume").isZero();
    assertThat(rows(schema)).as("schema").isZero();
    assertThat(rows(catalog)).as("catalog").isZero();
  }

  private <T> T inRequest(Callable<T> call) throws Exception {
    try (SafeCloseable ignored =
        ServiceRequestContext.of(HttpRequest.of(HttpMethod.POST, "/")).push()) {
      return call.call();
    }
  }
}
