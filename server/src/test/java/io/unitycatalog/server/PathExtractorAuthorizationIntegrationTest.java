package io.unitycatalog.server;

import static io.unitycatalog.server.model.SecurableType.CATALOG;
import static io.unitycatalog.server.model.SecurableType.METASTORE;
import static io.unitycatalog.server.model.SecurableType.TABLE;
import static io.unitycatalog.server.utils.TestUtils.sendRawGet;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.util.BlockingTaskExecutor;
import com.linecorp.armeria.server.Server;
import com.linecorp.armeria.server.ServiceRequestContext;
import com.linecorp.armeria.server.annotation.Get;
import com.linecorp.armeria.server.annotation.Param;
import io.unitycatalog.client.api.CatalogsApi;
import io.unitycatalog.client.api.SchemasApi;
import io.unitycatalog.client.api.TablesApi;
import io.unitycatalog.client.model.ColumnInfo;
import io.unitycatalog.client.model.ColumnTypeName;
import io.unitycatalog.client.model.CreateCatalog;
import io.unitycatalog.client.model.CreateSchema;
import io.unitycatalog.client.model.CreateTable;
import io.unitycatalog.client.model.DataSourceFormat;
import io.unitycatalog.client.model.TableInfo;
import io.unitycatalog.client.model.TableType;
import io.unitycatalog.server.auth.JCasbinAuthorizer;
import io.unitycatalog.server.auth.annotation.AuthorizeExpression;
import io.unitycatalog.server.auth.annotation.AuthorizeKey;
import io.unitycatalog.server.auth.annotation.AuthorizeResourceKey;
import io.unitycatalog.server.auth.annotation.AuthorizeResourceKeys;
import io.unitycatalog.server.auth.decorator.AuthorizeValueExtractor;
import io.unitycatalog.server.auth.decorator.UnityAccessDecorator;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.persist.Repositories;
import io.unitycatalog.server.persist.model.Privileges;
import io.unitycatalog.server.sdk.access.SdkAccessControlBaseCRUDTest;
import io.unitycatalog.server.service.AuthDecorator;
import io.unitycatalog.server.service.UnityCatalogRestService;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.CatalogKey;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.TableKey;
import io.unitycatalog.server.utils.ServerProperties;
import io.unitycatalog.server.utils.TestUtils;
import java.net.URI;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The path-sourced extractors of the access decorator, end to end: an annotated probe endpoint on a
 * real server with authorization on, a real authorizer and real tokens. The decorator is shared by
 * every endpoint, so this is the evidence for its change, with the same extractors the tag
 * endpoints use.
 */
public class PathExtractorAuthorizationIntegrationTest extends SdkAccessControlBaseCRUDTest {

  private static final String CATALOG_NAME_UNDER_TEST = "probe_cat";
  private static final String TABLE_FULL_NAME = CATALOG_NAME_UNDER_TEST + ".probe_sch.probe_tbl";
  private static final String FULL_ACCESS = "full-access@localhost";
  private static final String CATALOG_ONLY = "catalog-only@localhost";

  /** A route whose resource keys come from the path through the tag endpoints' extractors. */
  public static class PathKeyProbeService implements UnityCatalogRestService {
    private final AtomicInteger calls = new AtomicInteger();

    @Get("/entities/{entity_type}/{entity_name}")
    @AuthorizeExpression(
        "#entity_type == 'catalogs' ? #authorizeAny(#principal, #catalog, OWNER, USE_CATALOG)"
            + " : #authorizeAny(#principal, #table, OWNER, SELECT)")
    @AuthorizeResourceKey(METASTORE)
    public HttpResponse probe(
        @Param("entity_type") @AuthorizeKey String entityType,
        @Param("entity_name")
            @AuthorizeResourceKeys({
              @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
              @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class)
            })
            String entityName) {
      calls.incrementAndGet();
      Map<String, String> authorized = new HashMap<>();
      ServiceRequestContext.current()
          .attr(UnityAccessDecorator.AUTHORIZED_RESOURCE_IDS)
          .forEach((type, id) -> authorized.put(type.getValue(), id.toString()));
      return HttpResponse.ofJson(authorized);
    }

    @Get("/body-only/{name}")
    @AuthorizeExpression("true")
    public HttpResponse bodyOnly(
        @Param("name") @AuthorizeResourceKey(value = TABLE, extractor = BodyOnlyExtractor.class)
            String name) {
      calls.incrementAndGet();
      return HttpResponse.ofJson(Map.of());
    }
  }

  /** An extractor that reads only the body, so it cannot sit on a path parameter. */
  public static class BodyOnlyExtractor implements AuthorizeValueExtractor {
    @Override
    public Object extract(Object body) {
      return null;
    }
  }

  @Test
  public void pathSourcedExtractorKeysTheAuthorizationOfARealRequest() throws Exception {
    TableInfo table = createFixture();
    PathKeyProbeService probe = new PathKeyProbeService();
    ServerProperties properties = new ServerProperties(serverProperties);
    String catalogId =
        new CatalogsApi(adminApiClient).getCatalog(CATALOG_NAME_UNDER_TEST, false).getId();

    // Reuse the fixture's database and port with a server that has only the probe service.
    unityCatalogServer.stop();
    int apiPort = URI.create(serverConfig.getServerUrl()).getPort();
    Repositories repositories =
        new Repositories(hibernateConfigurator.getSessionFactory(), properties);
    BlockingTaskExecutor executor = BlockingTaskExecutor.builder().numThreads(1).build();
    try (JCasbinAuthorizer authorizer = new JCasbinAuthorizer(hibernateConfigurator, properties);
        Server server =
            new ArmeriaServerBuilder(apiPort, "/api/", "/control/", properties, executor)
                .annotate("probe", probe)
                .withSecurityDecorators(
                    new UnityAccessDecorator(authorizer, repositories, properties),
                    new AuthDecorator(securityContext, repositories))
                .build()) {
      server.start().join();
      var full = createTestUserServerConfig(FULL_ACCESS);
      var catalogOnly = createTestUserServerConfig(CATALOG_ONLY);

      // 188: access to the table, keyed from the path, runs the handler with the authorized id.
      var allowed = sendRawGet(full, "/api/probe/entities/tables/" + TABLE_FULL_NAME);
      assertThat(allowed.statusCode()).isEqualTo(200);
      assertThat(json(allowed).path("table").asText()).isEqualTo(table.getTableId());
      assertThat(probe.calls.get()).isEqualTo(1);

      // 189: no SELECT, no handler.
      var denied = sendRawGet(catalogOnly, "/api/probe/entities/tables/" + TABLE_FULL_NAME);
      TestUtils.assertHttpApiException(denied, ErrorCode.PERMISSION_DENIED, "Access denied.");
      assertThat(probe.calls.get()).isEqualTo(1);

      // 190: the table extractor returns null for a catalog, so no table is resolved at all.
      var catalogRequest =
          sendRawGet(catalogOnly, "/api/probe/entities/catalogs/" + CATALOG_NAME_UNDER_TEST);
      assertThat(catalogRequest.statusCode()).isEqualTo(200);
      JsonNode authorized = json(catalogRequest);
      assertThat(authorized.path("catalog").asText()).isEqualTo(catalogId);
      assertThat(authorized.has("table")).isFalse();
      assertThat(probe.calls.get()).isEqualTo(2);

      // 191: a malformed name fails in the extractor, before any lookup or the handler.
      var malformed =
          sendRawGet(full, "/api/probe/entities/tables/" + CATALOG_NAME_UNDER_TEST + "..t");
      TestUtils.assertHttpApiException(malformed, ErrorCode.INVALID_ARGUMENT);
      // 192: a well-formed name of nothing is not found, and the handler does not run.
      var missing =
          sendRawGet(
              full, "/api/probe/entities/tables/" + CATALOG_NAME_UNDER_TEST + ".probe_sch.missing");
      assertThat(missing.statusCode()).isEqualTo(404);
      assertThat(probe.calls.get()).isEqualTo(2);

      // 193: an extractor that cannot read path parameters is still rejected on a @Param, at
      // request time, and the handler does not run.
      var bodyOnly = sendRawGet(full, "/api/probe/body-only/x");
      assertThat(bodyOnly.statusCode()).isEqualTo(500);
      assertThat(probe.calls.get()).isEqualTo(2);
    } finally {
      executor.shutdown();
    }
  }

  private static JsonNode json(java.net.http.HttpResponse<String> response) throws Exception {
    return new ObjectMapper().readTree(response.body());
  }

  /** A table, a user with access to it, and a user with only USE CATALOG on its catalog. */
  private TableInfo createFixture() throws Exception {
    new CatalogsApi(adminApiClient)
        .createCatalog(new CreateCatalog().name(CATALOG_NAME_UNDER_TEST));
    new SchemasApi(adminApiClient)
        .createSchema(new CreateSchema().name("probe_sch").catalogName(CATALOG_NAME_UNDER_TEST));
    TableInfo table =
        new TablesApi(adminApiClient)
            .createTable(
                new CreateTable()
                    .name("probe_tbl")
                    .catalogName(CATALOG_NAME_UNDER_TEST)
                    .schemaName("probe_sch")
                    .tableType(TableType.EXTERNAL)
                    .dataSourceFormat(DataSourceFormat.DELTA)
                    .storageLocation(
                        Files.createTempDirectory(testDirectoryRoot, "table").toString())
                    .columns(
                        List.of(
                            new ColumnInfo()
                                .name("c")
                                .typeText("INTEGER")
                                .typeJson(
                                    "{\"name\":\"c\",\"type\":\"integer\",\"nullable\":true,"
                                        + "\"metadata\":{}}")
                                .typeName(ColumnTypeName.INT)
                                .position(0)
                                .nullable(true))));
    createTestUser(FULL_ACCESS);
    createTestUser(CATALOG_ONLY);
    grantPermissions(
        FULL_ACCESS,
        io.unitycatalog.client.model.SecurableType.CATALOG,
        CATALOG_NAME_UNDER_TEST,
        Privileges.USE_CATALOG);
    grantPermissions(
        FULL_ACCESS,
        io.unitycatalog.client.model.SecurableType.SCHEMA,
        CATALOG_NAME_UNDER_TEST + ".probe_sch",
        Privileges.USE_SCHEMA);
    grantPermissions(
        FULL_ACCESS,
        io.unitycatalog.client.model.SecurableType.TABLE,
        TABLE_FULL_NAME,
        Privileges.SELECT);
    grantPermissions(
        CATALOG_ONLY,
        io.unitycatalog.client.model.SecurableType.CATALOG,
        CATALOG_NAME_UNDER_TEST,
        Privileges.USE_CATALOG);
    return table;
  }
}
