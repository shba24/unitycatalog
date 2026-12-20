package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.api.EntityTagAssignmentsApi;
import io.unitycatalog.client.delta.model.DeltaAddCommitUpdate;
import io.unitycatalog.client.delta.model.DeltaCreateTableRequest;
import io.unitycatalog.client.delta.model.DeltaDataType;
import io.unitycatalog.client.delta.model.DeltaPrimitiveType;
import io.unitycatalog.client.delta.model.DeltaProtocol;
import io.unitycatalog.client.delta.model.DeltaRenameTableRequest;
import io.unitycatalog.client.delta.model.DeltaSetPartitionColumnsUpdate;
import io.unitycatalog.client.delta.model.DeltaSetPropertiesUpdate;
import io.unitycatalog.client.delta.model.DeltaSetSchemaUpdate;
import io.unitycatalog.client.delta.model.DeltaStagingTableResponse;
import io.unitycatalog.client.delta.model.DeltaStructField;
import io.unitycatalog.client.delta.model.DeltaStructFieldMetadata;
import io.unitycatalog.client.delta.model.DeltaStructType;
import io.unitycatalog.client.delta.model.DeltaTableType;
import io.unitycatalog.client.delta.model.DeltaTableUpdate;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.server.base.ServerConfig;
import io.unitycatalog.server.base.catalog.CatalogOperations;
import io.unitycatalog.server.base.delta.DeltaBaseTableCRUDTestEnv;
import io.unitycatalog.server.base.schema.SchemaOperations;
import io.unitycatalog.server.base.table.TableOperations;
import io.unitycatalog.server.sdk.catalog.SdkCatalogOperations;
import io.unitycatalog.server.sdk.schema.SdkSchemaOperations;
import io.unitycatalog.server.sdk.tables.SdkTableOperations;
import io.unitycatalog.server.service.delta.DeltaConsts.TableFeature;
import io.unitycatalog.server.utils.TestUtils;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What happens to tags when a table is renamed or dropped through the UC Delta API, and which
 * column tags a {@code set-columns} update keeps. Each old column carries the tag {@code pii} whose
 * value is its old name, so the tags left show which old column each came from.
 */
public class SdkTagAssignmentDeltaLifecycleTest extends DeltaBaseTableCRUDTestEnv {

  private static final String TABLE = "tagged";
  private static final String TABLE_FULL_NAME = SCHEMA_FULL_NAME + "." + TABLE;

  private EntityTagAssignmentsApi tagsApi;

  @Override
  protected CatalogOperations createCatalogOperations(ServerConfig serverConfig) {
    return new SdkCatalogOperations(TestUtils.createApiClient(serverConfig));
  }

  @Override
  protected SchemaOperations createSchemaOperations(ServerConfig serverConfig) {
    return new SdkSchemaOperations(TestUtils.createApiClient(serverConfig));
  }

  @Override
  protected TableOperations createTableOperations(ServerConfig serverConfig) {
    return new SdkTableOperations(TestUtils.createApiClient(serverConfig));
  }

  @BeforeEach
  @Override
  public void setUp() {
    super.setUp();
    tagsApi = new EntityTagAssignmentsApi(TestUtils.createApiClient(serverConfig));
  }

  // ---- table rename and delete ---------------------------------------------------------------

  @Test
  public void renamedTableKeepsItsTagsAndItsColumnTags() throws Exception {
    createDeltaManaged(TABLE, Map.of());
    tag("tables", TABLE_FULL_NAME, "domain", "finance");
    tag("columns", TABLE_FULL_NAME + ".id", "pii", "id");

    deltaTablesApi.renameTable(
        CATALOG_NAME, SCHEMA_NAME, TABLE, new DeltaRenameTableRequest().newName("renamed"));

    String renamed = SCHEMA_FULL_NAME + ".renamed";
    assertThat(tagsApi.getEntityTagAssignment("tables", renamed, "domain").getTagValue())
        .isEqualTo("finance");
    assertThat(tagsApi.getEntityTagAssignment("columns", renamed + ".id", "pii").getTagValue())
        .isEqualTo("id");
  }

  @Test
  public void deletedTableTakesItsTagsAndItsColumnTagsWithIt() throws Exception {
    createDeltaManaged(TABLE, Map.of());
    tag("tables", TABLE_FULL_NAME, "domain", "finance");
    tag("columns", TABLE_FULL_NAME + ".id", "pii", "id");
    tag("columns", TABLE_FULL_NAME + ".amount", "pii", "amount");

    deltaTablesApi.deleteTable(CATALOG_NAME, SCHEMA_NAME, TABLE);
    createDeltaManaged(TABLE, Map.of());

    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".id")).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".amount")).isEmpty();
  }

  // ---- set-columns on a column-mapped table --------------------------------------------------

  private static final String ID_MODE = "id";
  private static final String NAME_MODE = "name";

  /** Two columns, {@code a} (id 1, "col-1") and {@code b} (id 2, "col-2"), each tagged. */
  private void createMappedTable(String mode) throws Exception {
    createManaged(
        mode,
        2,
        fld("a", prim("long"), false, 1, "col-1"),
        fld("b", prim("string"), true, 2, "col-2"));
    tagColumns("a", "b");
  }

  @Test
  public void renamedColumnKeepsItsTagsInIdMode() throws Exception {
    createMappedTable(ID_MODE);

    update(
        setColumns(
            fld("a2", prim("long"), false, 1, "col-1"),
            fld("b", prim("string"), true, 2, "col-2")));

    assertThat(columnTags("a", "a2", "b"))
        .containsExactly(Map.entry("a2", "a"), Map.entry("b", "b"));
  }

  @Test
  public void renamedColumnKeepsItsTagsInNameMode() throws Exception {
    createMappedTable(NAME_MODE);

    update(
        setColumns(
            fld("a2", prim("long"), false, 1, "col-1"),
            fld("b", prim("string"), true, 2, "col-2")));

    assertThat(columnTags("a", "a2", "b"))
        .containsExactly(Map.entry("a2", "a"), Map.entry("b", "b"));
  }

  @Test
  public void droppedColumnLosesItsTags() throws Exception {
    createMappedTable(NAME_MODE);

    update(setColumns(fld("b", prim("string"), true, 2, "col-2")));

    assertThat(columnTags("b")).containsExactly(Map.entry("b", "b"));
    assertStatus(() -> keys("columns", TABLE_FULL_NAME + ".a"), 404);
  }

  @Test
  public void droppedColumnReaddedUnderItsNameWithANewIdHasNoTags() throws Exception {
    createMappedTable(ID_MODE);

    update(
        setColumns(
            fld("b", prim("string"), true, 2, "col-2"), fld("a", prim("long"), false, 3, "col-3")));

    assertThat(columnTags("a", "b")).containsExactly(Map.entry("b", "b"));
  }

  @Test
  public void caseOnlyRenameKeepsTheTagsUnderTheNewCase() throws Exception {
    createMappedTable(ID_MODE);

    update(
        setColumns(
            fld("A", prim("long"), false, 1, "col-1"), fld("b", prim("string"), true, 2, "col-2")));

    assertThat(columnTags("A", "b")).containsExactly(Map.entry("A", "a"), Map.entry("b", "b"));
  }

  // ---- set-columns without column mapping ----------------------------------------------------

  private void createUnmappedTable() throws Exception {
    String location = Files.createTempDirectory(testDirectoryRoot, "external_").toString();
    deltaTablesApi.createTable(
        CATALOG_NAME,
        SCHEMA_NAME,
        new DeltaCreateTableRequest()
            .name(TABLE)
            .location(location)
            .tableType(DeltaTableType.EXTERNAL)
            .columns(
                struct(
                    fld("a", prim("long"), false, null, null),
                    fld("b", prim("string"), true, null, null)))
            .protocol(
                new DeltaProtocol()
                    .minReaderVersion(3)
                    .minWriterVersion(7)
                    .readerFeatures(List.of(TableFeature.DELETION_VECTORS.specName()))
                    .writerFeatures(List.of(TableFeature.DELETION_VECTORS.specName())))
            .lastCommitTimestampMs(PLACEHOLDER_LAST_COMMIT_TIMESTAMP_MS)
            .properties(Map.of("delta.enableDeletionVectors", "true")));
    tagColumns("a", "b");
  }

  @Test
  public void columnWhoseExactNameStaysKeepsItsTagsWithoutColumnMapping() throws Exception {
    createUnmappedTable();

    update(
        setColumns(
            fld("a", prim("long"), false, null, null), fld("c", prim("string"), true, null, null)));

    assertThat(columnTags("a", "b", "c")).containsExactly(Map.entry("a", "a"));
  }

  @Test
  public void renamedColumnLosesItsTagsWithoutColumnMapping() throws Exception {
    createUnmappedTable();

    update(
        setColumns(
            fld("a2", prim("long"), false, null, null),
            fld("b", prim("string"), true, null, null)));

    assertThat(columnTags("a", "a2", "b")).containsExactly(Map.entry("b", "b"));
  }

  // ---- a commit that enables column mapping --------------------------------------------------

  private void updateEnablingColumnMapping(DeltaStructField... fields) throws Exception {
    createDeltaManaged(TABLE, Map.of());
    tagColumns("id", "amount");
    update(
        new DeltaSetPropertiesUpdate().updates(Map.of("delta.columnMapping.mode", "name")),
        setColumns(fields),
        new DeltaAddCommitUpdate().commit(commit(1L, "00000001.json")));
  }

  @Test
  public void enablingColumnMappingKeepsTheTagsOfColumnsWhoseNamesStay() throws Exception {
    updateEnablingColumnMapping(
        fld("id", prim("long"), false, 1, "id"),
        fld("amount", prim("double"), true, 2, "amount"),
        fld("extra", prim("long"), true, 3, "col-extra"));

    assertThat(columnTags("id", "amount", "extra"))
        .containsExactly(Map.entry("amount", "amount"), Map.entry("id", "id"));
  }

  @Test
  public void enablingColumnMappingDeletesTheTagsOfColumnNamesThatAreGone() throws Exception {
    updateEnablingColumnMapping(
        fld("id", prim("long"), false, 1, "id"), fld("extra", prim("long"), true, 3, "col-extra"));

    assertThat(columnTags("id", "amount", "extra")).containsExactly(Map.entry("id", "id"));
  }

  // ---- partition-only updates ----------------------------------------------------------------

  @Test
  public void updateThatChangesOnlyPartitionColumnsLeavesEveryColumnTag() throws Exception {
    createDeltaManaged(TABLE, Map.of());
    tagColumns("id", "amount");

    update(new DeltaSetPartitionColumnsUpdate().partitionColumns(List.of("id")));

    assertThat(columnTags("id", "amount"))
        .containsExactly(Map.entry("amount", "amount"), Map.entry("id", "id"));
  }

  // ---- helpers -------------------------------------------------------------------------------

  private void tag(String type, String name, String key, String value) throws ApiException {
    tagsApi.createEntityTagAssignment(
        new CreateEntityTagAssignment()
            .entityType(type)
            .entityName(name)
            .tagKey(key)
            .tagValue(value));
  }

  private void tagColumns(String... columns) throws ApiException {
    for (String column : columns) {
      tag("columns", TABLE_FULL_NAME + "." + column, "pii", column);
    }
  }

  private List<String> keys(String type, String name) throws ApiException {
    return tagsApi.listEntityTagAssignments(type, name, null, null).getTagAssignments().stream()
        .map(EntityTagAssignment::getTagKey)
        .toList();
  }

  private static void assertStatus(org.junit.jupiter.api.function.Executable call, int status) {
    assertThat(org.junit.jupiter.api.Assertions.assertThrows(ApiException.class, call).getCode())
        .isEqualTo(status);
  }

  /**
   * The {@code pii} tag value of each of the named columns that has one, by column name, ordered by
   * name. A column the table no longer has is skipped.
   */
  private Map<String, String> columnTags(String... columns) throws ApiException {
    Map<String, String> tags = new TreeMap<>();
    for (String column : columns) {
      try {
        tagsApi
            .listEntityTagAssignments("columns", TABLE_FULL_NAME + "." + column, null, null)
            .getTagAssignments()
            .forEach(t -> tags.put(column, t.getTagValue()));
      } catch (ApiException e) {
        if (e.getCode() != 404) {
          throw e;
        }
      }
    }
    return tags;
  }

  private void update(DeltaTableUpdate... updates) throws Exception {
    TableHandle table = handle();
    updateTable(TABLE, requestWith(table.id(), updates));
  }

  private record TableHandle(java.util.UUID id) {}

  private TableHandle handle() throws ApiException {
    return new TableHandle(
        deltaTablesApi.loadTable(CATALOG_NAME, SCHEMA_NAME, TABLE).getMetadata().getTableUuid());
  }

  /** Creates a managed table in {@code mode} whose columns are {@code fields}. */
  private void createManaged(String mode, int maxColumnId, DeltaStructField... fields)
      throws ApiException {
    DeltaStagingTableResponse staging = createDeltaStaging(TABLE);
    Map<String, String> properties =
        new HashMap<>(managedContractProperties(staging.getTableId().toString()));
    properties.put("delta.columnMapping.mode", mode);
    properties.put("delta.columnMapping.maxColumnId", Integer.toString(maxColumnId));
    deltaTablesApi.createTable(
        CATALOG_NAME,
        SCHEMA_NAME,
        new DeltaCreateTableRequest()
            .name(TABLE)
            .location(staging.getLocation())
            .tableType(DeltaTableType.MANAGED)
            .columns(struct(fields))
            .protocol(managedProtocol())
            .lastCommitTimestampMs(PLACEHOLDER_LAST_COMMIT_TIMESTAMP_MS)
            .properties(properties));
  }

  private static DeltaStructField fld(
      String name, DeltaDataType type, boolean nullable, Object id, Object physicalName) {
    DeltaStructFieldMetadata meta = new DeltaStructFieldMetadata();
    if (id != null) {
      meta.put("delta.columnMapping.id", id);
    }
    if (physicalName != null) {
      meta.put("delta.columnMapping.physicalName", physicalName);
    }
    return new DeltaStructField().name(name).type(type).nullable(nullable).metadata(meta);
  }

  private static DeltaPrimitiveType prim(String type) {
    return new DeltaPrimitiveType().type(type);
  }

  private static DeltaStructType struct(DeltaStructField... fields) {
    return new DeltaStructType().type("struct").fields(List.of(fields));
  }

  private static DeltaSetSchemaUpdate setColumns(DeltaStructField... fields) {
    return new DeltaSetSchemaUpdate().columns(struct(fields));
  }
}
