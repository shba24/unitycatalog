package io.unitycatalog.server.sdk.access;

import static io.unitycatalog.server.utils.TestUtils.assertApiException;
import static io.unitycatalog.server.utils.TestUtils.assertPermissionDenied;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.api.CatalogsApi;
import io.unitycatalog.client.api.EntityTagAssignmentsApi;
import io.unitycatalog.client.api.SchemasApi;
import io.unitycatalog.client.api.TablesApi;
import io.unitycatalog.client.api.VolumesApi;
import io.unitycatalog.client.model.ColumnInfo;
import io.unitycatalog.client.model.ColumnTypeName;
import io.unitycatalog.client.model.CreateCatalog;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.CreateSchema;
import io.unitycatalog.client.model.CreateTable;
import io.unitycatalog.client.model.CreateVolumeRequestContent;
import io.unitycatalog.client.model.DataSourceFormat;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.client.model.Privilege;
import io.unitycatalog.client.model.SecurableType;
import io.unitycatalog.client.model.TableType;
import io.unitycatalog.client.model.UpdateCatalog;
import io.unitycatalog.client.model.UpdateSchema;
import io.unitycatalog.client.model.UpdateTable;
import io.unitycatalog.client.model.UpdateVolumeRequestContent;
import io.unitycatalog.client.model.VolumeType;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.persist.model.Privileges;
import io.unitycatalog.server.utils.TestUtils;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Who may write and read tags: every entity type against each role. A role owns some of the objects
 * on the path to the tagged entity and holds some privileges on them. Each scenario gets its own
 * catalog, schema, table and volume, which an admin creates, tags and then hands to the role.
 */
public class SdkTagAssignmentAccessControlTest extends SdkAccessControlBaseCRUDTest {

  private enum Level {
    CATALOG,
    SCHEMA,
    TABLE,
    VOLUME
  }

  private record Grant(Level level, Privileges[] privileges) {}

  /**
   * One role on one entity type and whether it can then write ({@code create}, {@code update},
   * {@code delete}) and read ({@code get}, {@code list}) its tags.
   */
  private record Scenario(
      String entityType,
      String role,
      Set<Level> owns,
      List<Grant> grants,
      boolean canWrite,
      boolean canRead) {
    @Override
    public String toString() {
      return entityType + ": " + role;
    }
  }

  private static Grant on(Level level, Privileges... privileges) {
    return new Grant(level, privileges);
  }

  private static final Grant USE_CATALOG = on(Level.CATALOG, Privileges.USE_CATALOG);
  private static final Grant USE_SCHEMA = on(Level.SCHEMA, Privileges.USE_SCHEMA);

  /** The parts are the {@link Level}s the role owns and the {@link Grant}s it holds. */
  private static Scenario scenario(
      String entityType, String role, boolean canWrite, boolean canRead, Object... parts) {
    Set<Level> owns = EnumSet.noneOf(Level.class);
    List<Grant> grants = new ArrayList<>();
    for (Object part : parts) {
      if (part instanceof Level level) {
        owns.add(level);
      } else {
        grants.add((Grant) part);
      }
    }
    return new Scenario(entityType, role, owns, grants, canWrite, canRead);
  }

  private static Stream<Scenario> catalogScenarios() {
    String t = "catalogs";
    return Stream.of(
        scenario(t, "owner", true, true, Level.CATALOG),
        scenario(t, "APPLY TAG on it", true, false, on(Level.CATALOG, Privileges.APPLY_TAG)),
        scenario(t, "USE CATALOG only", false, true, USE_CATALOG),
        scenario(t, "MANAGE", false, true, on(Level.CATALOG, Privileges.MANAGE)),
        scenario(t, "BROWSE only", false, true, on(Level.CATALOG, Privileges.BROWSE)),
        scenario(t, "READ METADATA", false, true, on(Level.CATALOG, Privileges.READ_METADATA)),
        scenario(t, "no access", false, false));
  }

  private static Stream<Scenario> schemaScenarios() {
    String t = "schemas";
    Grant applyOnSchema = on(Level.SCHEMA, Privileges.APPLY_TAG);
    return Stream.of(
        scenario(t, "owner with USE CATALOG", true, true, Level.SCHEMA, USE_CATALOG),
        scenario(t, "owner without USE CATALOG", false, false, Level.SCHEMA),
        scenario(t, "APPLY TAG with USE CATALOG", true, false, applyOnSchema, USE_CATALOG),
        scenario(t, "APPLY TAG without USE CATALOG", false, false, applyOnSchema),
        scenario(
            t,
            "APPLY TAG on the catalog with USE CATALOG",
            true,
            false,
            on(Level.CATALOG, Privileges.APPLY_TAG),
            USE_CATALOG),
        scenario(t, "catalog owner without APPLY TAG", false, true, Level.CATALOG),
        scenario(
            t,
            "MANAGE with USE CATALOG",
            false,
            true,
            on(Level.SCHEMA, Privileges.MANAGE),
            USE_CATALOG),
        scenario(t, "usage only", false, true, USE_CATALOG, USE_SCHEMA),
        scenario(t, "USE CATALOG only", false, false, USE_CATALOG),
        scenario(t, "BROWSE only", false, true, on(Level.CATALOG, Privileges.BROWSE)));
  }

  /** The roles for a table, whose columns are checked on it. */
  private static Stream<Scenario> tableScenarios(String t) {
    Grant applyOnTable = on(Level.TABLE, Privileges.APPLY_TAG);
    return Stream.of(
        scenario(t, "owner with usage", true, true, Level.TABLE, USE_CATALOG, USE_SCHEMA),
        scenario(t, "owner without USE SCHEMA", false, false, Level.TABLE, USE_CATALOG),
        scenario(t, "owner without USE CATALOG", false, false, Level.TABLE, USE_SCHEMA),
        scenario(t, "APPLY TAG with usage", true, false, applyOnTable, USE_CATALOG, USE_SCHEMA),
        scenario(
            t,
            "APPLY TAG on the catalog with usage",
            true,
            false,
            on(Level.CATALOG, Privileges.APPLY_TAG),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(
            t,
            "APPLY TAG on the schema with usage",
            true,
            false,
            on(Level.SCHEMA, Privileges.APPLY_TAG),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(t, "APPLY TAG without USE SCHEMA", false, false, applyOnTable, USE_CATALOG),
        scenario(t, "APPLY TAG without USE CATALOG", false, false, applyOnTable, USE_SCHEMA),
        scenario(
            t, "schema owner with APPLY TAG", true, true, Level.SCHEMA, applyOnTable, USE_CATALOG),
        scenario(t, "catalog owner without APPLY TAG", false, true, Level.CATALOG),
        scenario(t, "schema owner without APPLY TAG", false, true, Level.SCHEMA, USE_CATALOG),
        scenario(
            t,
            "MANAGE with usage",
            false,
            true,
            on(Level.TABLE, Privileges.MANAGE),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(
            t,
            "SELECT with usage",
            false,
            true,
            on(Level.TABLE, Privileges.SELECT),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(t, "usage only", false, false, USE_CATALOG, USE_SCHEMA),
        scenario(t, "BROWSE only", false, true, on(Level.CATALOG, Privileges.BROWSE)),
        scenario(
            t,
            "READ METADATA on the catalog",
            false,
            true,
            on(Level.CATALOG, Privileges.READ_METADATA)));
  }

  private static Stream<Scenario> volumeScenarios() {
    String t = "volumes";
    Grant applyOnVolume = on(Level.VOLUME, Privileges.APPLY_TAG);
    return Stream.of(
        scenario(t, "APPLY TAG with usage", true, false, applyOnVolume, USE_CATALOG, USE_SCHEMA),
        scenario(t, "owner with usage", true, true, Level.VOLUME, USE_CATALOG, USE_SCHEMA),
        scenario(t, "usage only", false, false, USE_CATALOG, USE_SCHEMA),
        scenario(
            t,
            "MANAGE with usage",
            false,
            true,
            on(Level.VOLUME, Privileges.MANAGE),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(t, "APPLY TAG without USE CATALOG", false, false, applyOnVolume, USE_SCHEMA),
        scenario(t, "APPLY TAG without USE SCHEMA", false, false, applyOnVolume, USE_CATALOG),
        scenario(t, "catalog owner without APPLY TAG", false, true, Level.CATALOG),
        scenario(
            t,
            "APPLY TAG on the catalog with usage",
            true,
            false,
            on(Level.CATALOG, Privileges.APPLY_TAG),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(
            t,
            "APPLY TAG on the schema with usage",
            true,
            false,
            on(Level.SCHEMA, Privileges.APPLY_TAG),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(
            t,
            "READ VOLUME with usage",
            false,
            true,
            on(Level.VOLUME, Privileges.READ_VOLUME),
            USE_CATALOG,
            USE_SCHEMA),
        scenario(t, "BROWSE only", false, true, on(Level.CATALOG, Privileges.BROWSE)));
  }

  private static Stream<Arguments> scenarios() {
    return Stream.of(
            catalogScenarios(),
            schemaScenarios(),
            tableScenarios("tables"),
            tableScenarios("columns"),
            volumeScenarios())
        .flatMap(s -> s)
        .map(Arguments::of);
  }

  /** The names of one scenario's objects. */
  private record Fixture(String catalog, String schema, String table, String volume) {
    String name(Level level) {
      return switch (level) {
        case CATALOG -> catalog;
        case SCHEMA -> catalog + "." + schema;
        case TABLE -> catalog + "." + schema + "." + table;
        case VOLUME -> catalog + "." + schema + "." + volume;
      };
    }

    SecurableType type(Level level) {
      return switch (level) {
        case CATALOG -> SecurableType.CATALOG;
        case SCHEMA -> SecurableType.SCHEMA;
        case TABLE -> SecurableType.TABLE;
        case VOLUME -> SecurableType.VOLUME;
      };
    }

    /** The name the tag API gives {@code entityType}'s entity. */
    String entityName(String entityType) {
      return switch (entityType) {
        case "catalogs" -> name(Level.CATALOG);
        case "schemas" -> name(Level.SCHEMA);
        case "tables" -> name(Level.TABLE);
        case "columns" -> name(Level.TABLE) + ".col";
        case "volumes" -> name(Level.VOLUME);
        default -> throw new IllegalArgumentException(entityType);
      };
    }
  }

  private int fixtures = 0;

  /** Creates the catalog, schema, table and volume with the admin, who owns them. */
  private Fixture createFixture() throws Exception {
    int n = fixtures++;
    Fixture fixture = new Fixture("tag_cat_" + n, "tag_sch", "tag_tbl", "tag_vol");
    new CatalogsApi(adminApiClient).createCatalog(new CreateCatalog().name(fixture.catalog()));
    new SchemasApi(adminApiClient)
        .createSchema(new CreateSchema().name(fixture.schema()).catalogName(fixture.catalog()));
    new TablesApi(adminApiClient)
        .createTable(
            new CreateTable()
                .name(fixture.table())
                .catalogName(fixture.catalog())
                .schemaName(fixture.schema())
                .tableType(TableType.EXTERNAL)
                .dataSourceFormat(DataSourceFormat.DELTA)
                .storageLocation(Files.createTempDirectory(testDirectoryRoot, "table").toString())
                .columns(
                    List.of(
                        new ColumnInfo()
                            .name("col")
                            .typeText("INTEGER")
                            .typeJson(
                                "{\"name\":\"col\",\"type\":\"integer\",\"nullable\":true,"
                                    + "\"metadata\":{}}")
                            .typeName(ColumnTypeName.INT)
                            .position(0)
                            .nullable(true))));
    new VolumesApi(adminApiClient)
        .createVolume(
            new CreateVolumeRequestContent()
                .name(fixture.volume())
                .catalogName(fixture.catalog())
                .schemaName(fixture.schema())
                .volumeType(VolumeType.EXTERNAL)
                .storageLocation(
                    Files.createTempDirectory(testDirectoryRoot, "volume").toString()));
    return fixture;
  }

  private void transferOwnership(Fixture fixture, Level level, String email) throws Exception {
    switch (level) {
      case CATALOG ->
          new CatalogsApi(adminApiClient)
              .updateCatalog(fixture.name(level), new UpdateCatalog().owner(email));
      case SCHEMA ->
          new SchemasApi(adminApiClient)
              .updateSchema(fixture.name(level), new UpdateSchema().owner(email));
      case TABLE ->
          new TablesApi(adminApiClient)
              .updateTable(fixture.name(level), new UpdateTable().owner(email));
      case VOLUME ->
          new VolumesApi(adminApiClient)
              .updateVolume(fixture.name(level), new UpdateVolumeRequestContent().owner(email));
    }
  }

  private static CreateEntityTagAssignment tag(String type, String name, String key) {
    return new CreateEntityTagAssignment()
        .entityType(type)
        .entityName(name)
        .tagKey(key)
        .tagValue("v");
  }

  private EntityTagAssignmentsApi apiOf(String email) {
    return new EntityTagAssignmentsApi(
        TestUtils.createApiClient(createTestUserServerConfig(email)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("scenarios")
  public void roleCanWriteAndReadTagsAsExpected(Scenario scenario) throws Exception {
    Fixture fixture = createFixture();
    String type = scenario.entityType();
    String name = fixture.entityName(type);
    EntityTagAssignmentsApi admin = new EntityTagAssignmentsApi(adminApiClient);
    admin.createEntityTagAssignment(tag(type, name, "k_update"));
    admin.createEntityTagAssignment(tag(type, name, "k_delete"));
    String email = "role" + fixtures + "@localhost";
    createTestUser(email);
    for (Level level : scenario.owns()) {
      transferOwnership(fixture, level, email);
    }
    for (Grant grant : scenario.grants()) {
      grantPermissions(
          email, fixture.type(grant.level()), fixture.name(grant.level()), grant.privileges());
    }
    EntityTagAssignmentsApi user = apiOf(email);

    if (scenario.canWrite()) {
      EntityTagAssignment created = user.createEntityTagAssignment(tag(type, name, "k_new"));
      assertThat(created.getTagKey()).isEqualTo("k_new");
      assertThat(created.getUpdatedBy()).isEqualTo(email);
      assertThat(
              user.updateEntityTagAssignment(
                      type, name, "k_update", "tag_value", new EntityTagAssignment().tagValue("w"))
                  .getTagValue())
          .isEqualTo("w");
      user.deleteEntityTagAssignment(type, name, "k_delete");
    } else {
      assertPermissionDenied(() -> user.createEntityTagAssignment(tag(type, name, "k_new")));
      assertPermissionDenied(
          () ->
              user.updateEntityTagAssignment(
                  type, name, "k_update", "tag_value", new EntityTagAssignment().tagValue("w")));
      assertPermissionDenied(() -> user.deleteEntityTagAssignment(type, name, "k_delete"));
    }
    if (scenario.canRead()) {
      assertThat(user.getEntityTagAssignment(type, name, "k_update").getTagKey())
          .isEqualTo("k_update");
      assertThat(user.listEntityTagAssignments(type, name, null, null).getTagAssignments())
          .isNotEmpty();
    } else {
      assertPermissionDenied(() -> user.getEntityTagAssignment(type, name, "k_update"));
      assertPermissionDenied(() -> user.listEntityTagAssignments(type, name, null, null));
    }
  }

  // ---- access is checked before anything is looked up ----------------------------------------

  @Test
  public void callerWithoutAccessGetsPermissionDeniedWhateverTheColumnOrKey() throws Exception {
    Fixture fixture = createFixture();
    String table = fixture.name(Level.TABLE);
    EntityTagAssignmentsApi admin = new EntityTagAssignmentsApi(adminApiClient);
    for (int i = 0; i < 50; i++) {
      admin.createEntityTagAssignment(tag("tables", table, "full" + i));
    }
    createTestUser(PRINCIPAL_1);
    // Read access to the table is not enough to write, and no access is not enough to read.
    EntityTagAssignmentsApi nobody = apiOf(PRINCIPAL_1);
    CreateEntityTagAssignment valid = tag("columns", table + ".col", "k");

    // Writes: a missing column, a missing key, an invalid key and a full entity all reach 403.
    assertPermissionDenied(
        () -> nobody.createEntityTagAssignment(tag("columns", table + ".missing", "k")));
    assertPermissionDenied(
        () ->
            nobody.updateEntityTagAssignment(
                "tables", table, "absent", "tag_value", new EntityTagAssignment().tagValue("v")));
    assertPermissionDenied(() -> nobody.deleteEntityTagAssignment("tables", table, "absent"));
    assertPermissionDenied(() -> nobody.createEntityTagAssignment(tag("tables", table, "a.b")));
    assertPermissionDenied(
        () -> nobody.createEntityTagAssignment(tag("tables", table, "one_more")));
    assertPermissionDenied(() -> nobody.createEntityTagAssignment(valid));
    // Reads: a missing column and a missing key reach 403 as well.
    assertPermissionDenied(() -> nobody.getEntityTagAssignment("columns", table + ".missing", "k"));
    assertPermissionDenied(() -> nobody.getEntityTagAssignment("tables", table, "absent"));
    // A name that names nothing is still a lookup of the table, as for every other endpoint.
    assertApiException(
        () -> nobody.getEntityTagAssignment("tables", fixture.catalog() + ".tag_sch.nothing", "k"),
        ErrorCode.TABLE_NOT_FOUND,
        "nothing");
  }

  // ---- granting APPLY TAG --------------------------------------------------------------------

  @Test
  public void applyTagCanBeGrantedOnCatalogSchemaTableAndVolumeAndNowhereElse() throws Exception {
    Fixture fixture = createFixture();
    createTestUser(REGULAR_1);
    for (Level level : Level.values()) {
      grantPermissions(REGULAR_1, fixture.type(level), fixture.name(level), Privileges.APPLY_TAG);

      assertThat(
              grantsApi
                  .get(fixture.type(level), fixture.name(level), REGULAR_1)
                  .getPrivilegeAssignments())
          .anySatisfy(
              assignment -> {
                assertThat(assignment.getPrincipal()).isEqualTo(REGULAR_1);
                assertThat(assignment.getPrivileges()).contains(Privilege.APPLY_TAG);
              });
    }
    assertApiException(
        () ->
            grantsApi.update(
                SecurableType.METASTORE,
                METASTORE_NAME,
                new io.unitycatalog.client.model.UpdatePermissions()
                    .changes(
                        List.of(
                            new io.unitycatalog.client.model.PermissionsChange()
                                .principal(REGULAR_1)
                                .add(List.of(Privilege.APPLY_TAG))
                                .remove(List.of())))),
        ErrorCode.INVALID_ARGUMENT,
        "APPLY TAG cannot be granted on metastore");
    assertThat(Arrays.asList(Level.values())).hasSize(4);
  }
}
