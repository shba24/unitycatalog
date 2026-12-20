package io.unitycatalog.server.service.tags;

import io.unitycatalog.server.auth.decorator.AuthorizeValueExtractor;
import io.unitycatalog.server.model.CreateEntityTagAssignment;
import io.unitycatalog.server.model.SecurableType;
import java.util.Map;

/**
 * One resource-key extractor per securable type for the tag endpoints, each used with
 * {@code @AuthorizeResourceKey(type, extractor = ...)}. The entity is read from the create body or
 * from the {@code entity_type} and {@code entity_name} path parameters; an extractor returns the
 * entity's name when it is of its own type and null otherwise, so only the securable the request is
 * about is resolved. A column resolves its table.
 *
 * <p>Every extractor parses the entity, so a malformed request fails with INVALID_ARGUMENT at the
 * first of them, before any lookup.
 */
public final class TagEntityResourceExtractors {

  private TagEntityResourceExtractors() {}

  private abstract static class Extractor implements AuthorizeValueExtractor {
    private final SecurableType type;

    Extractor(SecurableType type) {
      this.type = type;
    }

    @Override
    public Object extract(Object body) {
      CreateEntityTagAssignment assignment = (CreateEntityTagAssignment) body;
      return keyOf(TagEntity.parse(assignment.getEntityType(), assignment.getEntityName()));
    }

    @Override
    public Object extractFromPath(Map<String, String> pathParams) {
      return keyOf(TagEntity.parse(pathParams.get("entity_type"), pathParams.get("entity_name")));
    }

    private String keyOf(TagEntity entity) {
      return entity.securableType() == type ? entity.securableName() : null;
    }
  }

  public static class CatalogKey extends Extractor {
    public CatalogKey() {
      super(SecurableType.CATALOG);
    }
  }

  public static class SchemaKey extends Extractor {
    public SchemaKey() {
      super(SecurableType.SCHEMA);
    }
  }

  public static class TableKey extends Extractor {
    public TableKey() {
      super(SecurableType.TABLE);
    }
  }

  public static class VolumeKey extends Extractor {
    public VolumeKey() {
      super(SecurableType.VOLUME);
    }
  }
}
