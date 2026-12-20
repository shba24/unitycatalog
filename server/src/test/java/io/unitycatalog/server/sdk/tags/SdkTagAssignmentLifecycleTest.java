package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_NAME;
import static io.unitycatalog.server.utils.TestUtils.TABLE_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.TABLE_NAME;
import static io.unitycatalog.server.utils.TestUtils.VOLUME_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.VOLUME_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.api.DeltaCommitsApi;
import io.unitycatalog.client.api.VolumesApi;
import io.unitycatalog.client.model.ColumnInfo;
import io.unitycatalog.client.model.ColumnInfos;
import io.unitycatalog.client.model.ColumnTypeName;
import io.unitycatalog.client.model.CreateCatalog;
import io.unitycatalog.client.model.CreateSchema;
import io.unitycatalog.client.model.CreateTable;
import io.unitycatalog.client.model.CreateVolumeRequestContent;
import io.unitycatalog.client.model.DeltaCommit;
import io.unitycatalog.client.model.DeltaCommitInfo;
import io.unitycatalog.client.model.DeltaCommitMetadataProperties;
import io.unitycatalog.client.model.DeltaMetadata;
import io.unitycatalog.client.model.Dependency;
import io.unitycatalog.client.model.DependencyList;
import io.unitycatalog.client.model.TableDependency;
import io.unitycatalog.client.model.TableInfo;
import io.unitycatalog.client.model.TableType;
import io.unitycatalog.client.model.UpdateCatalog;
import io.unitycatalog.client.model.UpdateSchema;
import io.unitycatalog.client.model.UpdateTable;
import io.unitycatalog.client.model.UpdateVolumeRequestContent;
import io.unitycatalog.client.model.VolumeType;
import io.unitycatalog.server.base.table.BaseTableCRUDTestEnv;
import io.unitycatalog.server.sdk.tables.SdkTableOperations;
import io.unitycatalog.server.service.delta.DeltaConsts.TableProperties;
import io.unitycatalog.server.utils.TestUtils;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * What happens to tags when their entity, or one of its parents, is renamed or dropped through the
 * UC REST API, and which column tags a view update or a legacy Delta commit keeps.
 */
public class SdkTagAssignmentLifecycleTest extends SdkTagAssignmentTestEnv {

  // ---- renames -------------------------------------------------------------------------------

  private void tagEverything() throws ApiException {
    create("catalogs", CATALOG_NAME, "k", "catalog");
    create("schemas", SCHEMA_FULL_NAME, "k", "schema");
    create("tables", TABLE_FULL_NAME, "k", "table");
    create("columns", TABLE_FULL_NAME + ".as_int", "k", "column");
    create("volumes", VOLUME_FULL_NAME, "k", "volume");
  }

  @Test
  public void renamedCatalogKeepsItsTagsAndTheTagsOfWhatIsInsideIt() throws ApiException {
    tagEverything();

    catalogOperations.updateCatalog(CATALOG_NAME, new UpdateCatalog().newName("renamed_catalog"));

    String schema = "renamed_catalog." + SCHEMA_NAME;
    assertThat(get("catalogs", "renamed_catalog", "k").getTagValue()).isEqualTo("catalog");
    assertThat(get("schemas", schema, "k").getTagValue()).isEqualTo("schema");
    assertThat(get("tables", schema + "." + TABLE_NAME, "k").getTagValue()).isEqualTo("table");
    assertThat(get("columns", schema + "." + TABLE_NAME + ".as_int", "k").getTagValue())
        .isEqualTo("column");
    assertThat(get("volumes", schema + "." + VOLUME_NAME, "k").getTagValue()).isEqualTo("volume");
  }

  @Test
  public void renamedSchemaKeepsItsTagsAndTheTagsOfWhatIsInsideIt() throws ApiException {
    tagEverything();

    schemaOperations.updateSchema(SCHEMA_FULL_NAME, new UpdateSchema().newName("renamed_schema"));

    String schema = CATALOG_NAME + ".renamed_schema";
    assertThat(get("schemas", schema, "k").getTagValue()).isEqualTo("schema");
    assertThat(get("tables", schema + "." + TABLE_NAME, "k").getTagValue()).isEqualTo("table");
    assertThat(get("columns", schema + "." + TABLE_NAME + ".as_int", "k").getTagValue())
        .isEqualTo("column");
  }

  @Test
  public void renamedVolumeKeepsItsTags() throws Exception {
    tagEverything();

    new VolumesApi(TestUtils.createApiClient(serverConfig))
        .updateVolume(VOLUME_FULL_NAME, new UpdateVolumeRequestContent().newName("renamed_volume"));

    assertThat(get("volumes", SCHEMA_FULL_NAME + ".renamed_volume", "k").getTagValue())
        .isEqualTo("volume");
  }

  // ---- drops ---------------------------------------------------------------------------------

  @Test
  public void droppedTableTakesItsTagsAndItsColumnTagsWithIt() throws Exception {
    tagEverything();

    tableOperations.deleteTable(TABLE_FULL_NAME);
    createExternalTable(TABLE_NAME, "as_int", "as_string");

    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_int")).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_string")).isEmpty();
  }

  @Test
  public void droppedVolumeTakesItsTagsWithIt() throws Exception {
    tagEverything();
    VolumesApi volumes = new VolumesApi(TestUtils.createApiClient(serverConfig));

    volumes.deleteVolume(VOLUME_FULL_NAME);
    volumes.createVolume(volume(VOLUME_NAME));

    assertThat(keys("volumes", VOLUME_FULL_NAME)).isEmpty();
  }

  private CreateVolumeRequestContent volume(String name) throws Exception {
    return new CreateVolumeRequestContent()
        .name(name)
        .catalogName(CATALOG_NAME)
        .schemaName(SCHEMA_NAME)
        .volumeType(VolumeType.EXTERNAL)
        .storageLocation(Files.createTempDirectory(testDirectoryRoot, "volume").toString());
  }

  @Test
  public void droppedEmptySchemaTakesItsTagsWithIt() throws Exception {
    String name = CATALOG_NAME + ".empty_schema";
    schemaOperations.createSchema(
        new CreateSchema().name("empty_schema").catalogName(CATALOG_NAME));
    create("schemas", name, "k", "v");

    schemaOperations.deleteSchema(name, Optional.empty());
    schemaOperations.createSchema(
        new CreateSchema().name("empty_schema").catalogName(CATALOG_NAME));

    assertThat(keys("schemas", name)).isEmpty();
  }

  @Test
  public void schemaDroppedWithForceTakesTheTagsOfEverythingInsideIt() throws Exception {
    tagEverything();

    schemaOperations.deleteSchema(SCHEMA_FULL_NAME, Optional.of(true));
    schemaOperations.createSchema(new CreateSchema().name(SCHEMA_NAME).catalogName(CATALOG_NAME));
    createExternalTable(TABLE_NAME, "as_int", "as_string");

    assertThat(keys("schemas", SCHEMA_FULL_NAME)).isEmpty();
    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_int")).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_string")).isEmpty();
  }

  @Test
  public void droppedEmptyCatalogTakesItsTagsWithIt() throws Exception {
    catalogOperations.createCatalog(new CreateCatalog().name("empty_catalog"));
    create("catalogs", "empty_catalog", "k", "v");

    catalogOperations.deleteCatalog("empty_catalog", Optional.empty());
    catalogOperations.createCatalog(new CreateCatalog().name("empty_catalog"));

    assertThat(keys("catalogs", "empty_catalog")).isEmpty();
  }

  @Test
  public void catalogDroppedWithForceTakesTheTagsOfEverythingInsideIt() throws Exception {
    tagEverything();

    catalogOperations.deleteCatalog(CATALOG_NAME, Optional.of(true));
    catalogOperations.createCatalog(new CreateCatalog().name(CATALOG_NAME));
    schemaOperations.createSchema(new CreateSchema().name(SCHEMA_NAME).catalogName(CATALOG_NAME));
    createExternalTable(TABLE_NAME, "as_int", "as_string");
    new VolumesApi(TestUtils.createApiClient(serverConfig)).createVolume(volume(VOLUME_NAME));

    assertThat(keys("catalogs", CATALOG_NAME)).isEmpty();
    assertThat(keys("schemas", SCHEMA_FULL_NAME)).isEmpty();
    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_int")).isEmpty();
    assertThat(keys("volumes", VOLUME_FULL_NAME)).isEmpty();
  }

  // ---- views and legacy Delta commits --------------------------------------------------------

  private static ColumnInfo column(String name, int position) {
    return new ColumnInfo()
        .name(name)
        .typeText("int")
        .typeJson(
            "{\"name\":\"" + name + "\",\"type\":\"integer\",\"nullable\":true,\"metadata\":{}}")
        .typeName(ColumnTypeName.INT)
        .position(position)
        .nullable(true);
  }

  /** The {@code pii} tag value of each of the named columns of {@code table} that has one. */
  private Map<String, String> columnTags(String table, String... columns) throws ApiException {
    Map<String, String> tags = new TreeMap<>();
    for (String column : columns) {
      try {
        tagsApi
            .listEntityTagAssignments("columns", table + "." + column, null, null)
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

  @Test
  public void viewUpdateKeepsTheTagsOfColumnsWhoseExactNamesStay() throws Exception {
    String view = SCHEMA_FULL_NAME + ".tagged_view";
    tableOperations.createTable(
        new CreateTable()
            .name("tagged_view")
            .catalogName(CATALOG_NAME)
            .schemaName(SCHEMA_NAME)
            .columns(List.of(column("a", 0), column("b", 1)))
            .tableType(TableType.VIEW)
            .viewDefinition("SELECT a, b FROM " + TABLE_FULL_NAME)
            .viewDependencies(
                new DependencyList()
                    .dependencies(
                        List.of(
                            new Dependency()
                                .table(new TableDependency().tableFullName(TABLE_FULL_NAME))))));
    create("columns", view + ".a", "pii", "a");
    create("columns", view + ".b", "pii", "b");

    ((SdkTableOperations) tableOperations)
        .updateTable(view, new UpdateTable().columns(List.of(column("a", 0), column("c", 1))));

    assertThat(columnTags(view, "a", "b", "c")).containsExactly(Map.entry("a", "a"));
  }

  @Test
  public void legacyDeltaCommitKeepsTheTagsOfColumnsWhoseNamesStayAndDropsTheRest()
      throws Exception {
    TableInfo managed =
        BaseTableCRUDTestEnv.createTestingTable(
            "managed_tagged", TableType.MANAGED, Optional.empty(), tableOperations);
    String name = SCHEMA_FULL_NAME + ".managed_tagged";
    create("columns", name + ".as_int", "pii", "as_int");
    create("columns", name + ".as_string", "pii", "as_string");

    // A renamed column is an unknown name here, as this path carries no stable column ids.
    new DeltaCommitsApi(TestUtils.createApiClient(serverConfig))
        .commit(
            new DeltaCommit()
                .tableId(managed.getTableId())
                .tableUri(managed.getStorageLocation())
                .commitInfo(
                    new DeltaCommitInfo()
                        .version(1L)
                        .fileName("file1")
                        .fileSize(100L)
                        .timestamp(1700000001L)
                        .fileModificationTimestamp(1700000001L))
                .metadata(
                    new DeltaMetadata()
                        .properties(
                            new DeltaCommitMetadataProperties()
                                .properties(
                                    Map.of(TableProperties.UC_TABLE_ID, managed.getTableId())))
                        .schema(
                            new ColumnInfos()
                                .columns(List.of(column("as_int", 0), column("renamed", 1))))));

    assertThat(columnTags(name, "as_int", "as_string", "renamed"))
        .containsExactly(Map.entry("as_int", "as_int"));
  }
}
