package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_NAME;
import static io.unitycatalog.server.utils.TestUtils.TABLE_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.TABLE_NAME;
import static io.unitycatalog.server.utils.TestUtils.VOLUME_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.VOLUME_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.api.EntityTagAssignmentsApi;
import io.unitycatalog.client.api.VolumesApi;
import io.unitycatalog.client.model.ColumnInfo;
import io.unitycatalog.client.model.ColumnTypeName;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.CreateTable;
import io.unitycatalog.client.model.CreateVolumeRequestContent;
import io.unitycatalog.client.model.DataSourceFormat;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.client.model.ListEntityTagAssignmentsResponse;
import io.unitycatalog.client.model.TableInfo;
import io.unitycatalog.client.model.TableType;
import io.unitycatalog.client.model.VolumeType;
import io.unitycatalog.server.base.ServerConfig;
import io.unitycatalog.server.base.catalog.CatalogOperations;
import io.unitycatalog.server.base.schema.SchemaOperations;
import io.unitycatalog.server.base.table.BaseTableCRUDTestEnv;
import io.unitycatalog.server.base.table.TableOperations;
import io.unitycatalog.server.sdk.catalog.SdkCatalogOperations;
import io.unitycatalog.server.sdk.schema.SdkSchemaOperations;
import io.unitycatalog.server.sdk.tables.SdkTableOperations;
import io.unitycatalog.server.utils.TestUtils;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.function.Executable;

/**
 * A server with a catalog, a schema, a table with the columns {@code as_int} and {@code as_string},
 * and a volume, and a client for the tag assignment API, with authorization off.
 */
public abstract class SdkTagAssignmentTestEnv extends BaseTableCRUDTestEnv {

  protected static final String COLUMN_FULL_NAME = TABLE_FULL_NAME + ".as_int";

  /** Every entity type, with the name of the entity the fixture creates for it. */
  protected static Stream<String[]> entities() {
    return Stream.of(
        new String[] {"catalogs", CATALOG_NAME},
        new String[] {"schemas", SCHEMA_FULL_NAME},
        new String[] {"tables", TABLE_FULL_NAME},
        new String[] {"columns", COLUMN_FULL_NAME},
        new String[] {"volumes", VOLUME_FULL_NAME});
  }

  protected EntityTagAssignmentsApi tagsApi;
  protected TableInfo table;

  @Override
  protected CatalogOperations createCatalogOperations(ServerConfig config) {
    return new SdkCatalogOperations(TestUtils.createApiClient(config));
  }

  @Override
  protected SchemaOperations createSchemaOperations(ServerConfig config) {
    return new SdkSchemaOperations(TestUtils.createApiClient(config));
  }

  @Override
  protected TableOperations createTableOperations(ServerConfig config) {
    return new SdkTableOperations(TestUtils.createApiClient(config));
  }

  @BeforeEach
  @Override
  public void setUp() {
    super.setUp();
    tagsApi = new EntityTagAssignmentsApi(TestUtils.createApiClient(serverConfig));
    try {
      table = createExternalTable(TABLE_NAME, "as_int", "as_string");
      new VolumesApi(TestUtils.createApiClient(serverConfig))
          .createVolume(
              new CreateVolumeRequestContent()
                  .name(VOLUME_NAME)
                  .catalogName(CATALOG_NAME)
                  .schemaName(SCHEMA_NAME)
                  .volumeType(VolumeType.EXTERNAL)
                  .storageLocation(
                      Files.createTempDirectory(testDirectoryRoot, "volume").toString()));
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  /** Creates an external table in the test schema with columns of the given names. */
  protected TableInfo createExternalTable(String name, String... columnNames) throws Exception {
    List<ColumnInfo> columns = new ArrayList<>();
    for (String columnName : columnNames) {
      columns.add(
          new ColumnInfo()
              .name(columnName)
              .typeText("INTEGER")
              .typeJson(
                  "{\"name\":\""
                      + columnName
                      + "\",\"type\":\"integer\",\"nullable\":true,"
                      + "\"metadata\":{}}")
              .typeName(ColumnTypeName.INT)
              .position(columns.size())
              .nullable(true));
    }
    return tableOperations.createTable(
        new CreateTable()
            .name(name)
            .catalogName(CATALOG_NAME)
            .schemaName(SCHEMA_NAME)
            .columns(columns)
            .tableType(TableType.EXTERNAL)
            .dataSourceFormat(DataSourceFormat.DELTA)
            .storageLocation(Files.createTempDirectory(testDirectoryRoot, "table").toString()));
  }

  /** Asserts the call fails with an error response of this HTTP status. */
  protected static void assertStatus(Executable call, int status) {
    assertThat(assertThrows(ApiException.class, call).getCode()).isEqualTo(status);
  }

  protected EntityTagAssignment tag(String type, String name, String key, String value) {
    return new EntityTagAssignment().entityType(type).entityName(name).tagKey(key).tagValue(value);
  }

  protected CreateEntityTagAssignment createRequest(
      String type, String name, String key, String value) {
    return new CreateEntityTagAssignment()
        .entityType(type)
        .entityName(name)
        .tagKey(key)
        .tagValue(value);
  }

  protected EntityTagAssignment create(String type, String name, String key, String value)
      throws ApiException {
    return tagsApi.createEntityTagAssignment(createRequest(type, name, key, value));
  }

  protected EntityTagAssignment get(String type, String name, String key) throws ApiException {
    return tagsApi.getEntityTagAssignment(type, name, key);
  }

  /** The keys of every tag on the entity, following {@code next_page_token} to the end. */
  protected List<String> keys(String type, String name) throws ApiException {
    List<String> keys = new ArrayList<>();
    String pageToken = null;
    do {
      ListEntityTagAssignmentsResponse page =
          tagsApi.listEntityTagAssignments(type, name, null, pageToken);
      page.getTagAssignments().forEach(a -> keys.add(a.getTagKey()));
      pageToken = page.getNextPageToken();
    } while (pageToken != null);
    return keys;
  }
}
