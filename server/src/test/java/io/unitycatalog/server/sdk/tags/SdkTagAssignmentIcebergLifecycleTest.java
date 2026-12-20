package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.server.utils.IcebergRestClient;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.apache.iceberg.MetadataUpdate;
import org.apache.iceberg.Schema;
import org.apache.iceberg.UpdateRequirement;
import org.apache.iceberg.rest.requests.CreateTableRequest;
import org.apache.iceberg.rest.requests.UpdateTableRequest;
import org.apache.iceberg.types.Types;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What happens to tags when a table is renamed or dropped through the Iceberg REST catalog, and
 * which column tags a schema commit keeps. Each old column carries the tag {@code pii} whose value
 * is its old name, so the tags left show which old column each came from. Iceberg columns are
 * matched by field id.
 */
public class SdkTagAssignmentIcebergLifecycleTest extends SdkTagAssignmentTestEnv {

  private static final String TABLE = "ice";
  private static final String TABLE_FULL_NAME = SCHEMA_FULL_NAME + "." + TABLE;

  private IcebergRestClient icebergClient;
  private String tableUuid;

  @BeforeEach
  @Override
  public void setUp() {
    super.setUp();
    icebergClient = new IcebergRestClient(serverConfig);
  }

  private static Types.NestedField optional(int id, String name) {
    return Types.NestedField.optional(id, name, Types.StringType.get());
  }

  private static Schema schema(Types.NestedField... fields) {
    return new Schema(fields);
  }

  /** Creates the table with columns {@code id}, {@code a} and {@code b}, each tagged. */
  private void createTaggedTable() throws Exception {
    String location = Files.createTempDirectory(testDirectoryRoot, "iceberg").toUri().toString();
    tableUuid =
        icebergClient
            .createTable(
                CATALOG_NAME,
                SCHEMA_NAME,
                CreateTableRequest.builder()
                    .withName(TABLE)
                    .withSchema(
                        schema(
                            Types.NestedField.required(1, "id", Types.LongType.get()),
                            optional(2, "a"),
                            optional(3, "b")))
                    .withLocation(location)
                    .build())
            .tableMetadata()
            .uuid();
    for (String column : List.of("id", "a", "b")) {
      create("columns", TABLE_FULL_NAME + "." + column, "pii", column);
    }
  }

  private void commit(Schema schema) throws ApiException {
    icebergClient.updateTable(
        CATALOG_NAME,
        SCHEMA_NAME,
        TABLE,
        new UpdateTableRequest(
            List.of(new UpdateRequirement.AssertTableUUID(tableUuid)),
            List.of(
                new MetadataUpdate.AddSchema(schema), new MetadataUpdate.SetCurrentSchema(-1))));
  }

  private static Types.NestedField id() {
    return Types.NestedField.required(1, "id", Types.LongType.get());
  }

  /** The expected tags are {@code newName -> oldName}. */
  private static Stream<Arguments> commits() {
    return Stream.of(
        Arguments.of(
            "a kept column keeps its tags, and a new column has none",
            schema(id(), optional(2, "a"), optional(3, "b"), optional(4, "extra")),
            Map.of("id", "id", "a", "a", "b", "b")),
        Arguments.of(
            "a dropped column loses its tags",
            schema(id(), optional(2, "a")),
            Map.of("id", "id", "a", "a")),
        Arguments.of(
            "a renamed column keeps its tags under the new name",
            schema(id(), optional(2, "c"), optional(3, "b")),
            Map.of("id", "id", "c", "a", "b", "b")),
        Arguments.of(
            "a case-only rename keeps the tags under the new case",
            schema(id(), optional(2, "A"), optional(3, "b")),
            Map.of("id", "id", "A", "a", "b", "b")),
        Arguments.of(
            "a column dropped and re-added under its name with a new id has no tags",
            schema(id(), optional(2, "a"), optional(4, "b")),
            Map.of("id", "id", "a", "a")),
        Arguments.of(
            "a column dropped while another is renamed onto its name carries the renamed tags",
            schema(id(), optional(3, "a")),
            Map.of("id", "id", "a", "b")),
        Arguments.of(
            "two columns that swap names carry their tags with their ids",
            schema(id(), optional(2, "b"), optional(3, "a")),
            Map.of("id", "id", "b", "a", "a", "b")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commits")
  public void commitDecidesWhichColumnTagsStay(
      String description, Schema newSchema, Map<String, String> expected) throws Exception {
    createTaggedTable();

    commit(newSchema);

    Map<String, String> actual = new TreeMap<>();
    for (String column : List.of("id", "a", "b", "c", "A", "extra")) {
      try {
        tagsApi
            .listEntityTagAssignments("columns", TABLE_FULL_NAME + "." + column, null, null)
            .getTagAssignments()
            .forEach(t -> actual.put(column, t.getTagValue()));
      } catch (ApiException e) {
        assertThat(e.getCode()).isEqualTo(404);
      }
    }
    assertThat(actual).isEqualTo(new TreeMap<>(expected));
  }

  @Test
  public void renamedTableKeepsItsTagsAndItsColumnTags() throws Exception {
    createTaggedTable();
    create("tables", TABLE_FULL_NAME, "domain", "finance");

    icebergClient.renameTable(CATALOG_NAME, SCHEMA_NAME, TABLE, SCHEMA_NAME, "ice_renamed");

    String renamed = SCHEMA_FULL_NAME + ".ice_renamed";
    assertThat(get("tables", renamed, "domain").getTagValue()).isEqualTo("finance");
    assertThat(get("columns", renamed + ".a", "pii").getTagValue()).isEqualTo("a");
  }

  @Test
  public void droppedTableTakesItsTagsAndItsColumnTagsWithIt() throws Exception {
    createTaggedTable();
    create("tables", TABLE_FULL_NAME, "domain", "finance");

    icebergClient.dropTable(CATALOG_NAME, SCHEMA_NAME, TABLE);
    createTaggedTable();
    for (String column : List.of("id", "a", "b")) {
      // createTaggedTable tags the columns again: only the new table's own tag would fail
      assertThat(keys("columns", TABLE_FULL_NAME + "." + column)).containsExactly("pii");
    }

    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
  }
}
