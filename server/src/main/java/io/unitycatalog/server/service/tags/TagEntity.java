package io.unitycatalog.server.service.tags;

import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.SecurableType;

/**
 * The entity a tag assignment is attached to, parsed from the wire {@code (entity_type,
 * entity_name)} pair. A column is addressed by its table's full name plus the column name.
 */
public sealed interface TagEntity {

  record Catalog(String name) implements TagEntity {
    @Override
    public String entityType() {
      return "catalogs";
    }

    @Override
    public String entityName() {
      return name;
    }

    @Override
    public SecurableType securableType() {
      return SecurableType.CATALOG;
    }
  }

  record Schema(String catalog, String schema) implements TagEntity {
    @Override
    public String entityType() {
      return "schemas";
    }

    @Override
    public String entityName() {
      return catalog + "." + schema;
    }

    @Override
    public SecurableType securableType() {
      return SecurableType.SCHEMA;
    }
  }

  record Table(String catalog, String schema, String table) implements TagEntity {
    @Override
    public String entityType() {
      return "tables";
    }

    @Override
    public String entityName() {
      return catalog + "." + schema + "." + table;
    }

    @Override
    public SecurableType securableType() {
      return SecurableType.TABLE;
    }
  }

  record Column(String catalog, String schema, String table, String column) implements TagEntity {
    @Override
    public String entityType() {
      return "columns";
    }

    @Override
    public String entityName() {
      return catalog + "." + schema + "." + table + "." + column;
    }

    /**
     * A column has no privileges of its own: it is checked, and its tags are stored, on its table.
     */
    @Override
    public SecurableType securableType() {
      return SecurableType.TABLE;
    }

    @Override
    public String securableName() {
      return catalog + "." + schema + "." + table;
    }
  }

  record Volume(String catalog, String schema, String volume) implements TagEntity {
    @Override
    public String entityType() {
      return "volumes";
    }

    @Override
    public String entityName() {
      return catalog + "." + schema + "." + volume;
    }

    @Override
    public SecurableType securableType() {
      return SecurableType.VOLUME;
    }
  }

  /** The wire value of {@code entity_type}, echoed in responses. */
  String entityType();

  /** The wire value of {@code entity_name}, echoed in responses. */
  String entityName();

  /** The securable the access checks and the stored id refer to. A column uses its table. */
  SecurableType securableType();

  /** The full name of {@link #securableType()}'s object. A column returns its table's full name. */
  default String securableName() {
    return entityName();
  }

  /** The column name, or {@code ""} for an entity that is not a column. */
  default String columnName() {
    return this instanceof Column c ? c.column() : "";
  }

  /**
   * Parses an entity, failing closed on anything that is not exactly one of the five supported
   * types with a well-formed name.
   *
   * @throws BaseException with INVALID_ARGUMENT for an unknown type, or a name with a missing,
   *     extra or empty part. The message names the type and name and nothing stored.
   */
  static TagEntity parse(String entityType, String entityName) {
    if (entityType == null || entityName == null || entityName.isEmpty()) {
      throw malformed(entityType, entityName);
    }
    TagEntity entity =
        switch (entityType) {
          case "catalogs" -> parts(entityName, 1) == null ? null : new Catalog(entityName);
          case "schemas" -> {
            String[] p = parts(entityName, 2);
            yield p == null ? null : new Schema(p[0], p[1]);
          }
          case "tables" -> {
            String[] p = parts(entityName, 3);
            yield p == null ? null : new Table(p[0], p[1], p[2]);
          }
          case "volumes" -> {
            String[] p = parts(entityName, 3);
            yield p == null ? null : new Volume(p[0], p[1], p[2]);
          }
          case "columns" -> {
            String[] p = parts(entityName, 4);
            yield p == null ? null : new Column(p[0], p[1], p[2], p[3]);
          }
          default -> null;
        };
    if (entity == null) {
      throw malformed(entityType, entityName);
    }
    return entity;
  }

  /**
   * Splits at the first {@code count - 1} dots. Only a column's last part may contain dots, because
   * catalog, schema, table and volume names cannot. Returns null for the wrong number of parts or
   * an empty part.
   */
  private static String[] parts(String name, int count) {
    String[] parts = name.split("\\.", count);
    if (parts.length != count) {
      return null;
    }
    for (String part : parts) {
      if (part.isEmpty()) {
        return null;
      }
    }
    // A name with a dot in a part that cannot have one splits into more parts than it should.
    if (count < 4 && parts[count - 1].indexOf('.') >= 0) {
      return null;
    }
    return parts;
  }

  private static BaseException malformed(String entityType, String entityName) {
    return new BaseException(
        ErrorCode.INVALID_ARGUMENT,
        "Invalid tag entity: entity_type '" + entityType + "', entity_name '" + entityName + "'.");
  }
}
