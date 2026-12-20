package io.unitycatalog.server.sdk.tags;

import static io.unitycatalog.server.utils.TestUtils.CATALOG_NAME;
import static io.unitycatalog.server.utils.TestUtils.SCHEMA_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.TABLE_FULL_NAME;
import static io.unitycatalog.server.utils.TestUtils.VOLUME_FULL_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.client.model.ListEntityTagAssignmentsResponse;
import io.unitycatalog.client.model.TableInfo;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.persist.dao.TagAssignmentDAO;
import io.unitycatalog.server.utils.TestUtils;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.Transaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class SdkTagAssignmentCRUDTest extends SdkTagAssignmentTestEnv {

  private static final String VIEW_NAME = "uc_testview";
  private static final int BAD_REQUEST = 400;
  private static final int NOT_FOUND = 404;
  private static final int CONFLICT = 409;
  private static final String BASE_PATH = "/api/2.1/unity-catalog/entity-tag-assignments";

  // ---- create, get and the stored shape ------------------------------------------------------

  @ParameterizedTest
  @MethodSource("entities")
  public void createdTagIsReturnedByGetOnEveryEntityType(String type, String name)
      throws ApiException {
    EntityTagAssignment created = create(type, name, "pii", "ssn");

    assertThat(created.getEntityType()).isEqualTo(type);
    assertThat(created.getEntityName()).isEqualTo(name);
    assertThat(created.getTagKey()).isEqualTo("pii");
    assertThat(created.getTagValue()).isEqualTo("ssn");
    assertThat(Instant.parse(created.getUpdateTime())).isBefore(Instant.now().plusSeconds(5));
    assertThat(get(type, name, "pii")).isEqualTo(created);
  }

  @Test
  public void viewIsATable() throws Exception {
    tableOperations.createTable(
        new io.unitycatalog.client.model.CreateTable()
            .name(VIEW_NAME)
            .catalogName(CATALOG_NAME)
            .schemaName(io.unitycatalog.server.utils.TestUtils.SCHEMA_NAME)
            .columns(table.getColumns())
            .tableType(io.unitycatalog.client.model.TableType.VIEW)
            .viewDefinition("SELECT as_int FROM " + TABLE_FULL_NAME)
            .viewDependencies(
                new io.unitycatalog.client.model.DependencyList()
                    .dependencies(
                        List.of(
                            new io.unitycatalog.client.model.Dependency()
                                .table(
                                    new io.unitycatalog.client.model.TableDependency()
                                        .tableFullName(TABLE_FULL_NAME))))));
    String view = SCHEMA_FULL_NAME + "." + VIEW_NAME;

    create("tables", view, "pii", "ssn");

    assertThat(get("tables", view, "pii").getTagValue()).isEqualTo("ssn");
    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
  }

  @Test
  public void keyOnlyTagHasAnEmptyValue() throws ApiException {
    EntityTagAssignment created = create("tables", TABLE_FULL_NAME, "contains_pii", null);

    assertThat(created.getTagValue()).isEmpty();
    assertThat(get("tables", TABLE_FULL_NAME, "contains_pii").getTagValue()).isEmpty();
  }

  @Test
  public void columnNamesMayContainDots() throws Exception {
    String dotted = createExternalTable("dotted", "a.b", "a").getName();
    String name = SCHEMA_FULL_NAME + "." + dotted + ".a.b";

    create("columns", name, "pii", "x");

    assertThat(get("columns", name, "pii").getEntityName()).isEqualTo(name);
    assertThat(keys("columns", name)).containsExactly("pii");
    assertThat(keys("columns", SCHEMA_FULL_NAME + "." + dotted + ".a")).isEmpty();
  }

  /**
   * The typed create body has no output-only fields, so a client echoing a response sends raw JSON.
   */
  @Test
  public void outputOnlyFieldsOfTheRequestAreIgnored() throws Exception {
    String body =
        "{\"entity_type\":\"tables\",\"entity_name\":\""
            + TABLE_FULL_NAME
            + "\",\"tag_key\":\"pii\",\"tag_value\":\"ssn\","
            + "\"update_time\":\"2001-01-01T00:00:00Z\",\"updated_by\":\"someone-else\"}";

    HttpResponse<String> response =
        TestUtils.sendRaw(serverConfig, "POST", BASE_PATH, Optional.of(body));

    assertThat(response.statusCode()).isEqualTo(200);
    EntityTagAssignment created = get("tables", TABLE_FULL_NAME, "pii");
    assertThat(Instant.parse(created.getUpdateTime()))
        .isAfter(Instant.parse("2020-01-01T00:00:00Z"));
    assertThat(created.getUpdatedBy()).isNotEqualTo("someone-else");
    assertThat(response.body()).contains(created.getUpdateTime());
  }

  /** The create model is the contract clients compile against, so its field set is pinned. */
  @Test
  public void createModelHasNoOutputOnlyFields() {
    List<String> names = new ArrayList<>();
    for (Class<?> c = CreateEntityTagAssignment.class; c != Object.class; c = c.getSuperclass()) {
      for (java.lang.reflect.Field field : c.getDeclaredFields()) {
        names.add(field.getName());
      }
    }

    assertThat(names).contains("entityType", "entityName", "tagKey", "tagValue");
    assertThat(names).doesNotContain("updateTime", "updatedBy");
  }

  @Test
  public void duplicateCreateIsRejectedAndKeepsTheOriginal() throws ApiException {
    create("tables", TABLE_FULL_NAME, "pii", "secret-original");

    ApiException e =
        org.junit.jupiter.api.Assertions.assertThrows(
            ApiException.class, () -> create("tables", TABLE_FULL_NAME, "pii", "other"));

    assertThat(e.getCode()).isEqualTo(CONFLICT);
    assertThat(e.getResponseBody())
        .contains("ALREADY_EXISTS", "pii", TABLE_FULL_NAME)
        .doesNotContain("secret-original");
    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEqualTo("secret-original");
  }

  @Test
  public void keysAreCaseSensitive() throws ApiException {
    create("tables", TABLE_FULL_NAME, "Sales", "1");
    create("tables", TABLE_FULL_NAME, "sales", "2");

    assertThat(keys("tables", TABLE_FULL_NAME)).containsExactlyInAnyOrder("Sales", "sales");
    assertThat(get("tables", TABLE_FULL_NAME, "Sales").getTagValue()).isEqualTo("1");
    assertThat(get("tables", TABLE_FULL_NAME, "sales").getTagValue()).isEqualTo("2");
  }

  @Test
  public void getOfAMissingKeyIsNotFound() {
    assertStatus(() -> get("tables", TABLE_FULL_NAME, "absent"), NOT_FOUND);
  }

  private static Stream<Arguments> incompleteCreates() {
    return Stream.of(
        Arguments.of(
            new CreateEntityTagAssignment().entityType("tables").entityName(TABLE_FULL_NAME)),
        Arguments.of(new CreateEntityTagAssignment().entityName(TABLE_FULL_NAME).tagKey("k")),
        Arguments.of(new CreateEntityTagAssignment().entityType("tables").tagKey("k")));
  }

  @ParameterizedTest
  @MethodSource("incompleteCreates")
  public void createWithoutARequiredFieldIsRejected(CreateEntityTagAssignment request) {
    assertStatus(() -> tagsApi.createEntityTagAssignment(request), BAD_REQUEST);
  }

  // ---- key and value rules -------------------------------------------------------------------

  @ParameterizedTest
  @ValueSource(
      strings = {"", "a.b", "a,b", "a-b", "a=b", "a/b", "a:b", " lead", "trail ", "\tlead"})
  public void invalidKeysAreRejectedAndNothingIsStored(String key) throws ApiException {
    assertStatus(() -> create("tables", TABLE_FULL_NAME, key, "v"), BAD_REQUEST);

    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
  }

  @Test
  public void keyOfMoreThan256CharactersIsRejected() throws ApiException {
    assertStatus(() -> create("tables", TABLE_FULL_NAME, "k".repeat(257), "v"), BAD_REQUEST);
    create("tables", TABLE_FULL_NAME, "k".repeat(256), "v".repeat(256));

    assertThat(get("tables", TABLE_FULL_NAME, "k".repeat(256)).getTagValue())
        .isEqualTo("v".repeat(256));
  }

  @ParameterizedTest
  @MethodSource("invalidValues")
  public void invalidValuesAreRejectedAndNothingIsStored(String value) throws ApiException {
    assertStatus(() -> create("tables", TABLE_FULL_NAME, "k", value), BAD_REQUEST);

    assertThat(keys("tables", TABLE_FULL_NAME)).isEmpty();
  }

  private static Stream<String> invalidValues() {
    return Stream.of(" lead", "trail ", "x".repeat(257));
  }

  @Test
  public void rejectionMessageNamesTheEntityAndKeyButNotTheValue() {
    ApiException e =
        org.junit.jupiter.api.Assertions.assertThrows(
            ApiException.class, () -> create("tables", TABLE_FULL_NAME, "k", "secret-value "));

    assertThat(e.getResponseBody())
        .contains("INVALID_ARGUMENT", TABLE_FULL_NAME, "'k'")
        .doesNotContain("secret-value");
  }

  // ---- limits --------------------------------------------------------------------------------

  private void createTags(String type, String name, int count) throws ApiException {
    for (int i = 0; i < count; i++) {
      create(type, name, "key" + i, "");
    }
  }

  @ParameterizedTest
  @MethodSource("entities")
  public void anEntityHoldsAtMost50Tags(String type, String name) throws ApiException {
    createTags(type, name, 50);

    assertStatus(() -> create(type, name, "one_more", ""), BAD_REQUEST);
    assertThat(keys(type, name)).hasSize(50);
  }

  @Test
  public void tableHoldsAtMost1000ColumnTags() throws Exception {
    String[] columns = IntStream.range(0, 21).mapToObj(i -> "c" + i).toArray(String[]::new);
    TableInfo wide = createExternalTable("wide", columns);
    UUID tableId = UUID.fromString(wide.getTableId());
    // 20 columns with 50 tags each is the limit; seeded directly, as 1,000 requests are slow.
    try (Session session = hibernateConfigurator.getSessionFactory().openSession()) {
      Transaction tx = session.beginTransaction();
      for (int c = 0; c < 20; c++) {
        for (int k = 0; k < 50; k++) {
          session.persist(
              TagAssignmentDAO.builder()
                  .entityId(tableId)
                  .columnName("c" + c)
                  .tagKey("k" + k)
                  .tagValue("")
                  .updatedAt(new Date())
                  .build());
        }
      }
      tx.commit();
    }
    String name = SCHEMA_FULL_NAME + ".wide.c20";

    ApiException e =
        org.junit.jupiter.api.Assertions.assertThrows(
            ApiException.class, () -> create("columns", name, "k", ""));

    assertThat(e.getCode()).isEqualTo(BAD_REQUEST);
    assertThat(e.getResponseBody()).contains("1000");
    assertThat(keys("columns", name)).isEmpty();
    // The table's own tags are counted apart from its column tags.
    create("tables", SCHEMA_FULL_NAME + ".wide", "k", "");
  }

  // ---- entity type and name ------------------------------------------------------------------

  @ParameterizedTest
  @ValueSource(strings = {"functions", "model-versions", "Tables", "foo"})
  public void unknownOrUnsupportedEntityTypeIsRejectedOnEveryOperation(String type) {
    assertStatus(() -> create(type, TABLE_FULL_NAME, "k", "v"), BAD_REQUEST);
    assertStatus(() -> get(type, TABLE_FULL_NAME, "k"), BAD_REQUEST);
    assertStatus(
        () ->
            tagsApi.updateEntityTagAssignment(
                type, TABLE_FULL_NAME, "k", "tag_value", tag(null, null, null, "v")),
        BAD_REQUEST);
    assertStatus(() -> tagsApi.deleteEntityTagAssignment(type, TABLE_FULL_NAME, "k"), BAD_REQUEST);
    assertStatus(
        () -> tagsApi.listEntityTagAssignments(type, TABLE_FULL_NAME, null, null), BAD_REQUEST);
  }

  @ParameterizedTest
  @MethodSource("malformedNames")
  public void malformedEntityNameIsRejected(String type, String name) {
    assertStatus(() -> create(type, name, "k", "v"), BAD_REQUEST);
    assertStatus(() -> tagsApi.listEntityTagAssignments(type, name, null, null), BAD_REQUEST);
  }

  private static Stream<Arguments> malformedNames() {
    return Stream.of(
        Arguments.of("tables", CATALOG_NAME + ".s"),
        Arguments.of("tables", CATALOG_NAME + "..t"),
        Arguments.of("catalogs", "a.b"),
        Arguments.of("columns", CATALOG_NAME + ".s.t"),
        Arguments.of("schemas", CATALOG_NAME + ".s.x"));
  }

  @ParameterizedTest
  @MethodSource("missingEntities")
  public void missingEntityIsNotFoundOnEveryOperation(String type, String name) {
    assertStatus(() -> create(type, name, "k", "v"), NOT_FOUND);
    assertStatus(() -> get(type, name, "k"), NOT_FOUND);
    assertStatus(
        () ->
            tagsApi.updateEntityTagAssignment(
                type, name, "k", "tag_value", tag(null, null, null, "v")),
        NOT_FOUND);
    assertStatus(() -> tagsApi.deleteEntityTagAssignment(type, name, "k"), NOT_FOUND);
    assertStatus(() -> tagsApi.listEntityTagAssignments(type, name, null, null), NOT_FOUND);
  }

  private static Stream<Arguments> missingEntities() {
    return Stream.of(
        Arguments.of("catalogs", "missing"),
        Arguments.of("schemas", CATALOG_NAME + ".missing"),
        Arguments.of("tables", SCHEMA_FULL_NAME + ".missing"),
        Arguments.of("volumes", SCHEMA_FULL_NAME + ".missing"),
        Arguments.of("columns", TABLE_FULL_NAME + ".missing"),
        // The schema, or the table, of the name is missing.
        Arguments.of("tables", CATALOG_NAME + ".missing.t"),
        Arguments.of("columns", SCHEMA_FULL_NAME + ".missing.c"));
  }

  @Test
  public void columnNamesAreCaseSensitive() throws ApiException {
    assertStatus(() -> create("columns", TABLE_FULL_NAME + ".AS_INT", "k", "v"), NOT_FOUND);
    create("columns", TABLE_FULL_NAME + ".as_int", "k", "v");
    assertStatus(() -> get("columns", TABLE_FULL_NAME + ".AS_INT", "k"), NOT_FOUND);
  }

  // ---- update --------------------------------------------------------------------------------

  private EntityTagAssignment update(String mask, String value) throws ApiException {
    return tagsApi.updateEntityTagAssignment(
        "tables", TABLE_FULL_NAME, "pii", mask, new EntityTagAssignment().tagValue(value));
  }

  @ParameterizedTest
  @ValueSource(strings = {"tag_value", "*"})
  public void updateChangesTheValue(String mask) throws ApiException {
    EntityTagAssignment created = create("tables", TABLE_FULL_NAME, "pii", "ssn");

    EntityTagAssignment updated = update(mask, "national_id");

    assertThat(updated.getTagValue()).isEqualTo("national_id");
    assertThat(updated.getTagKey()).isEqualTo("pii");
    EntityTagAssignment fetched = get("tables", TABLE_FULL_NAME, "pii");
    assertThat(fetched).isEqualTo(updated);
    assertThat(Instant.parse(fetched.getUpdateTime()))
        .isAfterOrEqualTo(Instant.parse(created.getUpdateTime()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "-"})
  public void updateWithoutAValueMakesTheTagKeyOnly(String value) throws ApiException {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");

    EntityTagAssignment updated =
        tagsApi.updateEntityTagAssignment(
            "tables",
            TABLE_FULL_NAME,
            "pii",
            "tag_value",
            value.equals("-") ? new EntityTagAssignment() : new EntityTagAssignment().tagValue(""));

    assertThat(updated.getTagValue()).isEmpty();
    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEmpty();
  }

  @Test
  public void updateWithAMissingOrUnsupportedMaskIsRejected() throws Exception {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");
    String path = BASE_PATH + "/tables/" + TABLE_FULL_NAME + "/tags/pii";

    HttpResponse<String> noMask =
        TestUtils.sendRaw(serverConfig, "PATCH", path, Optional.of("{\"tag_value\":\"x\"}"));
    TestUtils.assertHttpApiException(noMask, ErrorCode.INVALID_ARGUMENT);
    for (String mask : List.of("tag_key", "foo", "tag_value,foo", "")) {
      assertStatus(() -> update(mask, "x"), BAD_REQUEST);
    }
    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEqualTo("ssn");
  }

  /** The spec declares the update body required, so a bodyless update is a client error. */
  @Test
  public void updateWithoutABodyIsRejectedAndChangesNothing() throws Exception {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");
    String path = BASE_PATH + "/tables/" + TABLE_FULL_NAME + "/tags/pii?update_mask=tag_value";

    HttpResponse<String> response =
        TestUtils.sendRaw(serverConfig, "PATCH", path, Optional.empty());

    TestUtils.assertHttpApiException(response, ErrorCode.INVALID_ARGUMENT);
    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEqualTo("ssn");
  }

  private static Stream<EntityTagAssignment> mismatchedIdentities() {
    return Stream.of(
        new EntityTagAssignment().entityType("columns"),
        new EntityTagAssignment().entityName(SCHEMA_FULL_NAME + ".other"),
        new EntityTagAssignment().tagKey("other"));
  }

  @ParameterizedTest
  @MethodSource("mismatchedIdentities")
  public void updateWithAnIdentityDifferentFromThePathIsRejected(EntityTagAssignment body)
      throws ApiException {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");

    assertStatus(
        () ->
            tagsApi.updateEntityTagAssignment(
                "tables", TABLE_FULL_NAME, "pii", "tag_value", body.tagValue("x")),
        BAD_REQUEST);

    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEqualTo("ssn");
  }

  @Test
  public void updateAcceptsABodyThatRepeatsThePathIdentity() throws ApiException {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");

    EntityTagAssignment updated =
        tagsApi.updateEntityTagAssignment(
            "tables",
            TABLE_FULL_NAME,
            "pii",
            "tag_value",
            tag("tables", TABLE_FULL_NAME, "pii", "national_id")
                .updateTime("2001-01-01T00:00:00Z")
                .updatedBy("someone-else"));

    assertThat(updated.getTagValue()).isEqualTo("national_id");
    assertThat(Instant.parse(updated.getUpdateTime()))
        .isAfter(Instant.parse("2020-01-01T00:00:00Z"));
    assertThat(updated.getUpdatedBy()).isNotEqualTo("someone-else");
  }

  @Test
  public void updateOfAMissingKeyIsNotFound() {
    assertStatus(() -> update("tag_value", "x"), NOT_FOUND);
  }

  @Test
  public void updateWithAnInvalidValueIsRejectedAndKeepsTheValue() throws ApiException {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");

    assertStatus(() -> update("tag_value", "x".repeat(257)), BAD_REQUEST);

    assertThat(get("tables", TABLE_FULL_NAME, "pii").getTagValue()).isEqualTo("ssn");
  }

  // ---- delete and list -----------------------------------------------------------------------

  @Test
  public void deleteRemovesTheTagAndReturnsAnEmptyObject() throws Exception {
    create("tables", TABLE_FULL_NAME, "pii", "ssn");

    HttpResponse<String> response =
        TestUtils.sendRaw(
            serverConfig,
            "DELETE",
            BASE_PATH + "/tables/" + TABLE_FULL_NAME + "/tags/pii",
            Optional.empty());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{}");
    assertStatus(() -> get("tables", TABLE_FULL_NAME, "pii"), NOT_FOUND);
  }

  @Test
  public void deleteOfAMissingKeyIsNotFound() throws ApiException {
    assertStatus(
        () -> tagsApi.deleteEntityTagAssignment("tables", TABLE_FULL_NAME, "pii"), NOT_FOUND);
    create("tables", TABLE_FULL_NAME, "pii", "ssn");
    tagsApi.deleteEntityTagAssignment("tables", TABLE_FULL_NAME, "pii");
    assertStatus(
        () -> tagsApi.deleteEntityTagAssignment("tables", TABLE_FULL_NAME, "pii"), NOT_FOUND);
  }

  @Test
  public void listReturnsOnlyTheTagsSetOnTheEntity() throws ApiException {
    create("catalogs", CATALOG_NAME, "on_catalog", "");
    create("schemas", SCHEMA_FULL_NAME, "on_schema", "");
    create("tables", TABLE_FULL_NAME, "on_table", "");
    create("columns", TABLE_FULL_NAME + ".as_int", "on_column", "");
    create("volumes", VOLUME_FULL_NAME, "on_volume", "");

    assertThat(keys("tables", TABLE_FULL_NAME)).containsExactly("on_table");
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_int")).containsExactly("on_column");
    assertThat(keys("columns", TABLE_FULL_NAME + ".as_string")).isEmpty();
  }

  @Test
  public void listPagesReturnEveryTagOnce() throws ApiException {
    createTags("tables", TABLE_FULL_NAME, 3);

    List<String> seen = new ArrayList<>();
    String token = null;
    int pages = 0;
    do {
      ListEntityTagAssignmentsResponse page =
          tagsApi.listEntityTagAssignments("tables", TABLE_FULL_NAME, 1, token);
      assertThat(page.getTagAssignments()).hasSizeLessThanOrEqualTo(1);
      page.getTagAssignments().forEach(a -> seen.add(a.getTagKey()));
      token = page.getNextPageToken();
      pages++;
    } while (token != null);

    assertThat(seen).containsExactlyInAnyOrder("key0", "key1", "key2");
    assertThat(pages).isEqualTo(3);
  }

  @Test
  public void maxResultsOfZeroUsesTheDefaultPageSize() throws ApiException {
    createTags("tables", TABLE_FULL_NAME, 50);

    ListEntityTagAssignmentsResponse page =
        tagsApi.listEntityTagAssignments("tables", TABLE_FULL_NAME, 0, null);

    assertThat(page.getTagAssignments()).hasSize(50);
    assertThat(page.getNextPageToken()).isNull();
  }

  @Test
  public void negativeMaxResultsIsRejected() {
    assertStatus(
        () -> tagsApi.listEntityTagAssignments("tables", TABLE_FULL_NAME, -1, null), BAD_REQUEST);
  }

  // ---- column names with a slash -------------------------------------------------------------

  @Test
  public void columnNamesWithASlashAreAddressedPercentEncoded() throws Exception {
    createExternalTable("slashed", "a/b");
    String name = SCHEMA_FULL_NAME + ".slashed.a/b";

    create("columns", name, "pii", "x");

    assertThat(get("columns", name, "pii").getEntityName()).isEqualTo(name);
    assertThat(
            tagsApi
                .updateEntityTagAssignment(
                    "columns", name, "pii", "tag_value", new EntityTagAssignment().tagValue("y"))
                .getTagValue())
        .isEqualTo("y");
    assertThat(keys("columns", name)).containsExactly("pii");
    tagsApi.deleteEntityTagAssignment("columns", name, "pii");
    assertStatus(() -> get("columns", name, "pii"), NOT_FOUND);
  }

  @Test
  public void everyEntityTypeHasItsOwnNamespaceOfKeys() throws ApiException {
    List<String> names = entities().map(e -> e[0] + ":" + e[1]).collect(Collectors.toList());
    for (String[] entity : (Iterable<String[]>) entities()::iterator) {
      create(entity[0], entity[1], "same", entity[0]);
    }

    for (String[] entity : (Iterable<String[]>) entities()::iterator) {
      assertThat(get(entity[0], entity[1], "same").getTagValue()).isEqualTo(entity[0]);
    }
    assertThat(names).hasSize(5);
  }
}
