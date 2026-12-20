package io.unitycatalog.server.service;

import static io.unitycatalog.server.model.SecurableType.CATALOG;
import static io.unitycatalog.server.model.SecurableType.METASTORE;
import static io.unitycatalog.server.model.SecurableType.SCHEMA;
import static io.unitycatalog.server.model.SecurableType.TABLE;
import static io.unitycatalog.server.model.SecurableType.VOLUME;

import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.server.ServiceRequestContext;
import com.linecorp.armeria.server.annotation.Delete;
import com.linecorp.armeria.server.annotation.Get;
import com.linecorp.armeria.server.annotation.Param;
import com.linecorp.armeria.server.annotation.Patch;
import com.linecorp.armeria.server.annotation.Post;
import io.unitycatalog.server.auth.AuthorizeExpressions;
import io.unitycatalog.server.auth.UnityCatalogAuthorizer;
import io.unitycatalog.server.auth.annotation.AuthorizeExpression;
import io.unitycatalog.server.auth.annotation.AuthorizeKey;
import io.unitycatalog.server.auth.annotation.AuthorizeResourceKey;
import io.unitycatalog.server.auth.annotation.AuthorizeResourceKeys;
import io.unitycatalog.server.auth.decorator.UnityAccessDecorator;
import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.CreateEntityTagAssignment;
import io.unitycatalog.server.model.EntityTagAssignment;
import io.unitycatalog.server.model.SecurableType;
import io.unitycatalog.server.persist.Repositories;
import io.unitycatalog.server.persist.TagAssignmentRepository;
import io.unitycatalog.server.service.tags.TagEntity;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.CatalogKey;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.SchemaKey;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.TableKey;
import io.unitycatalog.server.service.tags.TagEntityResourceExtractors.VolumeKey;
import io.unitycatalog.server.utils.ServerProperties;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The {@code entity-tag-assignments} API: key/value tags on catalogs, schemas, tables, columns and
 * volumes.
 *
 * <p>The five routes serve every entity type. The access decorator resolves the securable named by
 * {@code entity_type} and {@code entity_name} with the extractors in {@link
 * io.unitycatalog.server.service.tags.TagEntityResourceExtractors}, and checks {@link
 * AuthorizeExpressions#TAG_WRITE} or {@link AuthorizeExpressions#TAG_READ}. Key and value
 * validation, column lookups and limits run in the repository after that check, so a caller without
 * access learns nothing about which columns or tags exist.
 */
public class TagAssignmentService extends AuthorizedService implements UnityCatalogRestService {
  private static final String UPDATE_MASK_FIELD = "tag_value";
  private static final String UPDATE_MASK_ALL = "*";

  private final TagAssignmentRepository tagAssignmentRepository;

  public TagAssignmentService(
      UnityCatalogAuthorizer authorizer,
      Repositories repositories,
      ServerProperties serverProperties) {
    super(authorizer, repositories, serverProperties);
    this.tagAssignmentRepository = repositories.getTagAssignmentRepository();
  }

  @Post("")
  @AuthorizeExpression(AuthorizeExpressions.TAG_WRITE)
  @AuthorizeResourceKey(METASTORE)
  public HttpResponse createEntityTagAssignment(
      @AuthorizeResourceKeys({
            @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
            @AuthorizeResourceKey(value = SCHEMA, extractor = SchemaKey.class),
            @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class),
            @AuthorizeResourceKey(value = VOLUME, extractor = VolumeKey.class)
          })
          @AuthorizeKey(key = "entity_type")
          CreateEntityTagAssignment assignment) {
    TagEntity entity = TagEntity.parse(assignment.getEntityType(), assignment.getEntityName());
    return HttpResponse.ofJson(
        tagAssignmentRepository.create(
            entity,
            authorizedId(entity),
            assignment.getTagKey(),
            valueOrEmpty(assignment.getTagValue())));
  }

  @Get("/{entity_type}/{entity_name}/tags/{tag_key}")
  @AuthorizeExpression(AuthorizeExpressions.TAG_READ)
  @AuthorizeResourceKey(METASTORE)
  public HttpResponse getEntityTagAssignment(
      @Param("entity_type") @AuthorizeKey String entityType,
      @Param("entity_name")
          @AuthorizeResourceKeys({
            @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
            @AuthorizeResourceKey(value = SCHEMA, extractor = SchemaKey.class),
            @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class),
            @AuthorizeResourceKey(value = VOLUME, extractor = VolumeKey.class)
          })
          String entityName,
      @Param("tag_key") String tagKey) {
    TagEntity entity = TagEntity.parse(entityType, entityName);
    return HttpResponse.ofJson(tagAssignmentRepository.get(entity, authorizedId(entity), tagKey));
  }

  @Patch("/{entity_type}/{entity_name}/tags/{tag_key}")
  @AuthorizeExpression(AuthorizeExpressions.TAG_WRITE)
  @AuthorizeResourceKey(METASTORE)
  public HttpResponse updateEntityTagAssignment(
      @Param("entity_type") @AuthorizeKey String entityType,
      @Param("entity_name")
          @AuthorizeResourceKeys({
            @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
            @AuthorizeResourceKey(value = SCHEMA, extractor = SchemaKey.class),
            @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class),
            @AuthorizeResourceKey(value = VOLUME, extractor = VolumeKey.class)
          })
          String entityName,
      @Param("tag_key") String tagKey,
      @Param("update_mask") Optional<String> updateMask,
      EntityTagAssignment assignment) {
    TagEntity entity = TagEntity.parse(entityType, entityName);
    validateUpdateMask(updateMask);
    requireSameIdentity("entity_type", assignment.getEntityType(), entityType);
    requireSameIdentity("entity_name", assignment.getEntityName(), entityName);
    requireSameIdentity("tag_key", assignment.getTagKey(), tagKey);
    return HttpResponse.ofJson(
        tagAssignmentRepository.update(
            entity, authorizedId(entity), tagKey, valueOrEmpty(assignment.getTagValue())));
  }

  @Delete("/{entity_type}/{entity_name}/tags/{tag_key}")
  @AuthorizeExpression(AuthorizeExpressions.TAG_WRITE)
  @AuthorizeResourceKey(METASTORE)
  public HttpResponse deleteEntityTagAssignment(
      @Param("entity_type") @AuthorizeKey String entityType,
      @Param("entity_name")
          @AuthorizeResourceKeys({
            @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
            @AuthorizeResourceKey(value = SCHEMA, extractor = SchemaKey.class),
            @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class),
            @AuthorizeResourceKey(value = VOLUME, extractor = VolumeKey.class)
          })
          String entityName,
      @Param("tag_key") String tagKey) {
    TagEntity entity = TagEntity.parse(entityType, entityName);
    tagAssignmentRepository.delete(entity, authorizedId(entity), tagKey);
    return HttpResponse.ofJson(Map.of());
  }

  @Get("/{entity_type}/{entity_name}/tags")
  @AuthorizeExpression(AuthorizeExpressions.TAG_READ)
  @AuthorizeResourceKey(METASTORE)
  public HttpResponse listEntityTagAssignments(
      @Param("entity_type") @AuthorizeKey String entityType,
      @Param("entity_name")
          @AuthorizeResourceKeys({
            @AuthorizeResourceKey(value = CATALOG, extractor = CatalogKey.class),
            @AuthorizeResourceKey(value = SCHEMA, extractor = SchemaKey.class),
            @AuthorizeResourceKey(value = TABLE, extractor = TableKey.class),
            @AuthorizeResourceKey(value = VOLUME, extractor = VolumeKey.class)
          })
          String entityName,
      @Param("max_results") Optional<Integer> maxResults,
      @Param("page_token") Optional<String> pageToken) {
    TagEntity entity = TagEntity.parse(entityType, entityName);
    return HttpResponse.ofJson(
        tagAssignmentRepository.list(entity, authorizedId(entity), maxResults, pageToken));
  }

  /**
   * The id the access decorator authorized for the entity's securable, which the repository checks
   * the name still resolves to. Empty when authorization is disabled, as the decorator is not
   * installed then. With authorization enabled, a missing id means the check did not run, so the
   * request fails closed.
   */
  private Optional<UUID> authorizedId(TagEntity entity) {
    if (!serverProperties.isAuthorizationEnabled()) {
      return Optional.empty();
    }
    Map<SecurableType, UUID> ids =
        ServiceRequestContext.current().attr(UnityAccessDecorator.AUTHORIZED_RESOURCE_IDS);
    UUID id = ids == null ? null : ids.get(entity.securableType());
    if (id == null) {
      throw new BaseException(
          ErrorCode.PERMISSION_DENIED, UnityAccessDecorator.ERR_AUTH_NOT_EXECUTED);
    }
    return Optional.of(id);
  }

  private static String valueOrEmpty(String value) {
    return value == null ? "" : value;
  }

  /** Only {@code tag_value} is updatable; {@code *} stands for every updatable field. */
  private static void validateUpdateMask(Optional<String> updateMask) {
    if (updateMask.isEmpty() || updateMask.get().isEmpty()) {
      throw new BaseException(ErrorCode.INVALID_ARGUMENT, "update_mask is required.");
    }
    Arrays.stream(updateMask.get().split(",", -1))
        .filter(field -> !field.equals(UPDATE_MASK_FIELD) && !field.equals(UPDATE_MASK_ALL))
        .findFirst()
        .ifPresent(
            field -> {
              throw new BaseException(
                  ErrorCode.INVALID_ARGUMENT,
                  "update_mask field '"
                      + field
                      + "' is not updatable. Only tag_value can be updated.");
            });
  }

  /** The identity fields of an update body are optional, but must equal the path when present. */
  private static void requireSameIdentity(String field, String bodyValue, String pathValue) {
    if (bodyValue != null && !bodyValue.equals(pathValue)) {
      throw new BaseException(
          ErrorCode.INVALID_ARGUMENT,
          "The body's " + field + " must equal the " + field + " in the path.");
    }
  }
}
