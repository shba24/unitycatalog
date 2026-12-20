package io.unitycatalog.server.persist;

import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.EntityTagAssignment;
import io.unitycatalog.server.model.ListEntityTagAssignmentsResponse;
import io.unitycatalog.server.persist.dao.CatalogInfoDAO;
import io.unitycatalog.server.persist.dao.SchemaInfoDAO;
import io.unitycatalog.server.persist.dao.TableInfoDAO;
import io.unitycatalog.server.persist.dao.TagAssignmentDAO;
import io.unitycatalog.server.persist.dao.UuidEntity;
import io.unitycatalog.server.persist.dao.VolumeInfoDAO;
import io.unitycatalog.server.persist.utils.PagedListingHelper;
import io.unitycatalog.server.persist.utils.RepositoryUtils;
import io.unitycatalog.server.persist.utils.TransactionManager;
import io.unitycatalog.server.service.tags.TagEntity;
import io.unitycatalog.server.utils.IdentityUtils;
import java.sql.Connection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.DataException;
import org.hibernate.query.Query;

/**
 * Stores tag assignments on catalogs, schemas, tables, columns and volumes.
 *
 * <p>Every method takes the {@link TagEntity} the request named and the id of the object the access
 * decorator authorized for it, or empty when authorization is off. A request acts only on that
 * object: if the name now resolves to another one (dropped and re-created since the check), the
 * request fails with not found and writes nothing.
 *
 * <p>A write locks the entity's row, so concurrent writes on one entity run one at a time and the
 * duplicate check and the limits hold under them. A drop of the entity takes the same lock before
 * it deletes the entity's tags with {@link #deleteForEntity}.
 */
public class TagAssignmentRepository {
  static final int MAX_TAGS_PER_ENTITY = 50;
  static final int MAX_COLUMN_TAGS_PER_TABLE = 1000;
  private static final String FORBIDDEN_KEY_CHARACTERS = ".,-=/:";

  private final Repositories repositories;
  private final SessionFactory sessionFactory;

  public TagAssignmentRepository(Repositories repositories, SessionFactory sessionFactory) {
    this.repositories = repositories;
    this.sessionFactory = sessionFactory;
  }

  public EntityTagAssignment create(
      TagEntity entity, Optional<UUID> authorizedId, String key, String value) {
    return write(
        "Failed to create tag assignment",
        session -> {
          UUID entityId = resolveEntity(session, entity, authorizedId, /* lock= */ true);
          requireColumnExists(session, entityId, entity);
          validateKey(entity, key);
          validateValue(entity, key, value);
          if (findExact(session, entityId, entity, key) != null) {
            throw new BaseException(
                ErrorCode.ALREADY_EXISTS,
                "Tag '" + key + "' already exists on " + describe(entity) + ".");
          }
          requireCapacity(session, entityId, entity, key);
          TagAssignmentDAO dao =
              TagAssignmentDAO.builder()
                  .entityId(entityId)
                  .columnName(entity.columnName())
                  .tagKey(key)
                  .tagValue(value)
                  .updatedAt(new Date())
                  .updatedBy(IdentityUtils.findPrincipalEmailAddress())
                  .build();
          session.persist(dao);
          flushOrReject(session, entity, key);
          return dao.toEntityTagAssignment(entity);
        });
  }

  public EntityTagAssignment update(
      TagEntity entity, Optional<UUID> authorizedId, String key, String value) {
    return write(
        "Failed to update tag assignment",
        session -> {
          UUID entityId = resolveEntity(session, entity, authorizedId, /* lock= */ true);
          requireColumnExists(session, entityId, entity);
          validateValue(entity, key, value);
          TagAssignmentDAO dao = requireExact(session, entityId, entity, key);
          dao.setTagValue(value);
          dao.setUpdatedAt(new Date());
          dao.setUpdatedBy(IdentityUtils.findPrincipalEmailAddress());
          flushOrReject(session, entity, key);
          return dao.toEntityTagAssignment(entity);
        });
  }

  public void delete(TagEntity entity, Optional<UUID> authorizedId, String key) {
    write(
        "Failed to delete tag assignment",
        session -> {
          UUID entityId = resolveEntity(session, entity, authorizedId, /* lock= */ true);
          requireColumnExists(session, entityId, entity);
          session.remove(requireExact(session, entityId, entity, key));
          return null;
        });
  }

  public EntityTagAssignment get(TagEntity entity, Optional<UUID> authorizedId, String key) {
    return TransactionManager.executeWithTransaction(
        sessionFactory,
        session -> {
          UUID entityId = resolveEntity(session, entity, authorizedId, /* lock= */ false);
          requireColumnExists(session, entityId, entity);
          return requireExact(session, entityId, entity, key).toEntityTagAssignment(entity);
        },
        "Failed to get tag assignment",
        /* readOnly= */ true);
  }

  public ListEntityTagAssignmentsResponse list(
      TagEntity entity,
      Optional<UUID> authorizedId,
      Optional<Integer> maxResults,
      Optional<String> pageToken) {
    if (maxResults.isPresent() && maxResults.get() < 0) {
      throw new BaseException(
          ErrorCode.INVALID_ARGUMENT, "maxResults must be greater than or equal to 0");
    }
    int pageSize = PagedListingHelper.getPageSize(maxResults);
    return TransactionManager.executeWithTransaction(
        sessionFactory,
        session -> {
          UUID entityId = resolveEntity(session, entity, authorizedId, /* lock= */ false);
          requireColumnExists(session, entityId, entity);
          String hql =
              "FROM TagAssignmentDAO WHERE entityId = :entityId AND columnName = :columnName"
                  + (pageToken.isPresent() ? " AND tagKey > :pageToken" : "")
                  + " ORDER BY tagKey";
          Query<TagAssignmentDAO> query =
              session
                  .createQuery(hql, TagAssignmentDAO.class)
                  .setParameter("entityId", entityId)
                  .setParameter("columnName", entity.columnName());
          pageToken.ifPresent(token -> query.setParameter("pageToken", token));
          // One row more than a page tells whether another page follows.
          List<TagAssignmentDAO> rows = query.setMaxResults(pageSize + 1).getResultList();
          boolean hasMore = rows.size() > pageSize;
          List<TagAssignmentDAO> page = hasMore ? rows.subList(0, pageSize) : rows;
          return new ListEntityTagAssignmentsResponse()
              .tagAssignments(page.stream().map(r -> r.toEntityTagAssignment(entity)).toList())
              .nextPageToken(hasMore ? page.get(page.size() - 1).getTagKey() : null);
        },
        "Failed to list tag assignments",
        /* readOnly= */ true);
  }

  /**
   * Deletes every tag stored against {@code entityId}: the entity's own, and for a table those of
   * its columns. The caller holds the entity's row lock and runs in the transaction that drops it.
   * A bulk delete reads the latest rows, which a plain read on MySQL's REPEATABLE READ would not.
   */
  public static void deleteForEntity(Session session, UUID entityId) {
    session
        .createMutationQuery("DELETE FROM TagAssignmentDAO WHERE entityId = :entityId")
        .setParameter("entityId", entityId)
        .executeUpdate();
  }

  /**
   * Runs a write at READ COMMITTED, so the duplicate check and the counts made after the entity's
   * row lock see the rows that the lock's previous holder committed.
   */
  private <R> R write(String errorMessage, TransactionManager.DatabaseOperation<R> operation) {
    return TransactionManager.executeWithTransaction(
        sessionFactory,
        operation,
        errorMessage,
        /* readOnly= */ false,
        Optional.of(Connection.TRANSACTION_READ_COMMITTED));
  }

  /**
   * Finds the row of the entity named by {@code entity}, locks it for a write, and checks it is the
   * one the request was authorized on. Parents are read by name without a lock.
   */
  private UUID resolveEntity(
      Session session, TagEntity entity, Optional<UUID> authorizedId, boolean lock) {
    UUID id;
    if (entity instanceof TagEntity.Catalog catalog) {
      id = resolveCatalog(session, catalog, lock);
    } else if (entity instanceof TagEntity.Schema schema) {
      id = resolveSchema(session, schema, lock);
    } else if (entity instanceof TagEntity.Table table) {
      id = resolveTable(session, table.catalog(), table.schema(), table.table(), lock);
    } else if (entity instanceof TagEntity.Column column) {
      id = resolveTable(session, column.catalog(), column.schema(), column.table(), lock);
    } else if (entity instanceof TagEntity.Volume volume) {
      id = resolveVolume(session, volume, lock);
    } else {
      throw new IllegalArgumentException("Unsupported tag entity " + entity);
    }
    if (authorizedId.isPresent() && !authorizedId.get().equals(id)) {
      throw notFound(entity);
    }
    return id;
  }

  private UUID resolveCatalog(Session session, TagEntity.Catalog catalog, boolean lock) {
    CatalogInfoDAO dao =
        repositories.getCatalogRepository().getCatalogDaoOrThrow(session, catalog.name());
    if (lock) {
      lockRow(
          session,
          CatalogInfoDAO.class,
          dao.getId(),
          Map.of("name", catalog.name()),
          "catalog '" + catalog.name() + "'",
          () -> notFound(catalog));
    }
    return dao.getId();
  }

  private UUID resolveSchema(Session session, TagEntity.Schema schema, boolean lock) {
    CatalogInfoDAO catalog =
        repositories.getCatalogRepository().getCatalogDaoOrThrow(session, schema.catalog());
    SchemaInfoDAO dao =
        repositories
            .getSchemaRepository()
            .getSchemaDaoOrThrow(session, catalog.getId(), schema.catalog(), schema.schema());
    if (lock) {
      lockRow(
          session,
          SchemaInfoDAO.class,
          dao.getId(),
          Map.of("name", schema.schema(), "catalogId", catalog.getId()),
          "schema '" + schema.catalog() + "." + schema.schema() + "'",
          () -> notFound(schema));
    }
    return dao.getId();
  }

  private UUID resolveTable(
      Session session, String catalog, String schema, String table, boolean lock) {
    UUID schemaId = repositories.getSchemaRepository().getSchemaIdOrThrow(session, catalog, schema);
    String fullName = catalog + "." + schema + "." + table;
    TableInfoDAO dao =
        repositories.getTableRepository().findBySchemaIdAndName(session, schemaId, table);
    if (dao == null) {
      throw new BaseException(ErrorCode.TABLE_NOT_FOUND, "Table not found: " + fullName);
    }
    if (lock) {
      lockRow(
          session,
          TableInfoDAO.class,
          dao.getId(),
          Map.of("name", table, "schemaId", schemaId),
          "table " + fullName,
          () -> new BaseException(ErrorCode.TABLE_NOT_FOUND, "Table not found: " + fullName));
    }
    return dao.getId();
  }

  private UUID resolveVolume(Session session, TagEntity.Volume volume, boolean lock) {
    UUID schemaId =
        repositories
            .getSchemaRepository()
            .getSchemaIdOrThrow(session, volume.catalog(), volume.schema());
    VolumeInfoDAO dao =
        repositories.getVolumeRepository().getVolumeDAO(session, schemaId, volume.volume());
    if (dao == null) {
      throw notFound(volume);
    }
    if (lock) {
      lockRow(
          session,
          VolumeInfoDAO.class,
          dao.getId(),
          Map.of("name", volume.volume(), "schemaId", schemaId),
          "volume " + volume.entityName(),
          () -> notFound(volume));
    }
    return dao.getId();
  }

  private static <T extends UuidEntity> void lockRow(
      Session session,
      Class<T> type,
      UUID id,
      Map<String, Object> key,
      String description,
      Supplier<BaseException> notFound) {
    RepositoryUtils.lockByKey(session, type, id, key, description, notFound);
  }

  /**
   * A column is in the table's stored column list by its exact name. The comparison is in Java, not
   * in the database, whose collation may fold case.
   */
  private static void requireColumnExists(Session session, UUID tableId, TagEntity entity) {
    if (!(entity instanceof TagEntity.Column column)) {
      return;
    }
    List<String> names =
        session
            .createQuery("SELECT c.name FROM ColumnInfoDAO c WHERE c.table.id = :id", String.class)
            .setParameter("id", tableId)
            .getResultList();
    if (!names.contains(column.column())) {
      throw new BaseException(ErrorCode.NOT_FOUND, "Column not found: " + column.entityName());
    }
  }

  private static void validateKey(TagEntity entity, String key) {
    if (key == null || key.isEmpty()) {
      throw invalid(entity, key, "tag_key is required");
    }
    if (key.codePointCount(0, key.length()) > TagAssignmentDAO.MAX_LENGTH) {
      throw invalid(entity, key, "tag_key is longer than " + TagAssignmentDAO.MAX_LENGTH);
    }
    if (key.chars().anyMatch(ch -> FORBIDDEN_KEY_CHARACTERS.indexOf(ch) >= 0)) {
      throw invalid(entity, key, "tag_key must not contain any of . , - = / :");
    }
    if (!key.equals(key.strip())) {
      throw invalid(entity, key, "tag_key must not have leading or trailing spaces");
    }
  }

  private static void validateValue(TagEntity entity, String key, String value) {
    if (value.codePointCount(0, value.length()) > TagAssignmentDAO.MAX_LENGTH) {
      throw invalid(entity, key, "tag_value is longer than " + TagAssignmentDAO.MAX_LENGTH);
    }
    if (!value.equals(value.strip())) {
      throw invalid(entity, key, "tag_value must not have leading or trailing spaces");
    }
  }

  /** Rejects a create past 50 tags on the entity, or past 1,000 column tags on a table. */
  private static void requireCapacity(
      Session session, UUID entityId, TagEntity entity, String key) {
    if (count(session, entityId, "columnName = :columnName", entity.columnName())
        >= MAX_TAGS_PER_ENTITY) {
      throw invalid(entity, key, "an entity holds at most " + MAX_TAGS_PER_ENTITY + " tags");
    }
    if (entity instanceof TagEntity.Column
        && count(session, entityId, "columnName <> :columnName", TagAssignmentDAO.NO_COLUMN)
            >= MAX_COLUMN_TAGS_PER_TABLE) {
      throw invalid(
          entity,
          key,
          "a table holds at most " + MAX_COLUMN_TAGS_PER_TABLE + " column tags across its columns");
    }
  }

  private static long count(Session session, UUID entityId, String condition, String columnName) {
    return session
        .createQuery(
            "SELECT count(*) FROM TagAssignmentDAO WHERE entityId = :entityId AND " + condition,
            Long.class)
        .setParameter("entityId", entityId)
        .setParameter("columnName", columnName)
        .getSingleResult();
  }

  /** The row with exactly this key, or null. The database's collation may also return near keys. */
  private static TagAssignmentDAO findExact(
      Session session, UUID entityId, TagEntity entity, String key) {
    return session
        .createQuery(
            "FROM TagAssignmentDAO WHERE entityId = :entityId AND columnName = :columnName"
                + " AND tagKey = :tagKey",
            TagAssignmentDAO.class)
        .setParameter("entityId", entityId)
        .setParameter("columnName", entity.columnName())
        .setParameter("tagKey", key)
        .getResultList()
        .stream()
        .filter(row -> row.getTagKey().equals(key))
        .findFirst()
        .orElse(null);
  }

  private static TagAssignmentDAO requireExact(
      Session session, UUID entityId, TagEntity entity, String key) {
    TagAssignmentDAO dao = findExact(session, entityId, entity, key);
    if (dao == null) {
      throw new BaseException(
          ErrorCode.NOT_FOUND, "Tag '" + key + "' not found on " + describe(entity) + ".");
    }
    return dao;
  }

  /**
   * Flushes so that a rejection by the database is reported here. A unique violation on a key that
   * the database treats as equal to another (a case-insensitive collation) is a duplicate; a value
   * the database cannot store, such as one past its length counted in its own units, is invalid.
   */
  private static void flushOrReject(Session session, TagEntity entity, String key) {
    try {
      session.flush();
    } catch (RuntimeException e) {
      for (Throwable cause = e; cause != null; cause = cause.getCause()) {
        if (cause instanceof ConstraintViolationException) {
          throw new BaseException(
              ErrorCode.ALREADY_EXISTS,
              "Tag '" + key + "' already exists on " + describe(entity) + ".",
              e);
        }
        if (cause instanceof DataException) {
          throw invalid(entity, key, "the database cannot store this key or value");
        }
      }
      throw e;
    }
  }

  private static BaseException invalid(TagEntity entity, String key, String reason) {
    return new BaseException(
        ErrorCode.INVALID_ARGUMENT,
        "Invalid tag '" + key + "' on " + describe(entity) + ": " + reason + ".");
  }

  private static String describe(TagEntity entity) {
    return entity.entityType() + " " + entity.entityName();
  }

  private static BaseException notFound(TagEntity entity) {
    return new BaseException(ErrorCode.NOT_FOUND, "Not found: " + describe(entity) + ".");
  }
}
