package io.unitycatalog.cli.tag;

import static io.unitycatalog.server.utils.TestUtils.TABLE_FULL_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.unitycatalog.cli.catalog.CliCatalogOperations;
import io.unitycatalog.cli.schema.CliSchemaOperations;
import io.unitycatalog.cli.table.CliTableOperations;
import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.server.base.ServerConfig;
import io.unitycatalog.server.base.catalog.CatalogOperations;
import io.unitycatalog.server.base.schema.SchemaOperations;
import io.unitycatalog.server.base.table.BaseTableCRUDTestEnv;
import io.unitycatalog.server.base.table.TableOperations;
import io.unitycatalog.server.exception.ErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class CliTagCRUDTest extends BaseTableCRUDTestEnv {
  private static final String TABLES = "tables";

  private CliTagOperations tags;

  @Override
  protected CatalogOperations createCatalogOperations(ServerConfig serverConfig) {
    return new CliCatalogOperations(serverConfig);
  }

  @Override
  protected SchemaOperations createSchemaOperations(ServerConfig serverConfig) {
    return new CliSchemaOperations(serverConfig);
  }

  @Override
  protected TableOperations createTableOperations(ServerConfig serverConfig) {
    return new CliTableOperations(serverConfig);
  }

  @BeforeEach
  @Override
  public void setUp() {
    super.setUp();
    tags = new CliTagOperations(serverConfig);
    createAndVerifyExternalTable();
  }

  @Test
  public void testTagCRUD() throws ApiException {
    EntityTagAssignment created = tags.create(TABLES, TABLE_FULL_NAME, "pii", "ssn");
    assertThat(created.getEntityType()).isEqualTo(TABLES);
    assertThat(created.getEntityName()).isEqualTo(TABLE_FULL_NAME);
    assertThat(created.getTagKey()).isEqualTo("pii");
    assertThat(created.getTagValue()).isEqualTo("ssn");
    assertThat(Instant.parse(created.getUpdateTime())).isNotNull();

    EntityTagAssignment fetched = tags.get(TABLES, TABLE_FULL_NAME, "pii");
    assertThat(fetched.getTagKey()).isEqualTo("pii");
    assertThat(fetched.getTagValue()).isEqualTo("ssn");

    assertThat(tags.update(TABLES, TABLE_FULL_NAME, "pii", "x").getTagValue()).isEqualTo("x");
    tags.create(TABLES, TABLE_FULL_NAME, "domain", "finance");
    assertThat(tags.list(TABLES, TABLE_FULL_NAME).getTagAssignments())
        .extracting(EntityTagAssignment::getTagKey, EntityTagAssignment::getTagValue)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("pii", "x"),
            org.assertj.core.groups.Tuple.tuple("domain", "finance"));

    tags.delete(TABLES, TABLE_FULL_NAME, "pii");
    assertThatThrownBy(() -> tags.get(TABLES, TABLE_FULL_NAME, "pii"))
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo(ErrorCode.NOT_FOUND.getHttpStatus().code()));
  }

  @Test
  public void testKeyOnlyTagAndColumnTag() throws ApiException {
    String column = TABLE_FULL_NAME + ".as_int";

    assertThat(tags.create("columns", column, "contains_pii", null).getTagValue()).isEmpty();
    tags.create("columns", column, "pii", "ssn");
    assertThat(tags.update("columns", column, "pii", null).getTagValue()).isEmpty();

    assertThat(tags.list("columns", column).getTagAssignments()).hasSize(2);
    assertThat(tags.list(TABLES, TABLE_FULL_NAME).getTagAssignments()).isEmpty();
  }

  @Test
  public void testInvalidKeyIsRejectedByTheServer() {
    assertThatThrownBy(() -> tags.create(TABLES, TABLE_FULL_NAME, "a.b", "v"))
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> {
              assertThat(e.getCode()).isEqualTo(ErrorCode.INVALID_ARGUMENT.getHttpStatus().code());
              assertThat(e.getResponseBody()).contains("tag_key must not contain");
            });
  }
}
