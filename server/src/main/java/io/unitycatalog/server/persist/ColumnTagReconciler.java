package io.unitycatalog.server.persist;

import com.linecorp.armeria.common.annotation.Nullable;
import io.unitycatalog.server.persist.dao.TagAssignmentDAO;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.hibernate.Session;

/**
 * Decides which column tags survive when a commit replaces a table's columns, and moves the tags of
 * a renamed column to its new name. The server stores no id for a column, so every path that
 * replaces the column list describes the old and the new list here, and this is the only place that
 * decides which tags stay.
 *
 * <p>Only top-level columns are matched, as those are the columns the server stores.
 *
 * <ul>
 *   <li><b>By id</b>, when at least one column on each side has a stable id (an Iceberg field id,
 *       or a Delta column mapping key). An old column with an id matches the new column with the
 *       same id, under whatever name it has now, case-only changes included. An old column whose id
 *       is gone is dropped, even when a new column took its name. An old column without an id
 *       matches the new column of its exact name that no id match has claimed.
 *   <li><b>By exact name</b>, otherwise. Such a commit cannot express a rename: a column whose name
 *       is gone is dropped.
 * </ul>
 *
 * <p>Dropped columns lose their tags and new columns start with none; reconciling never adds a tag,
 * so a commit cannot exceed the tag limits.
 */
public final class ColumnTagReconciler {

  /**
   * A top-level column of one schema.
   *
   * @param name the column's name
   * @param stableId an id that survives a rename, or null when the commit carries none for it
   */
  public record ColumnKey(String name, @Nullable String stableId) {
    /** A column of a commit that carries no stable ids, matched by its exact name. */
    public static ColumnKey named(String name) {
      return new ColumnKey(name, null);
    }
  }

  private ColumnTagReconciler() {}

  /**
   * Applies the tags of the columns in {@code before} to the columns in {@code after}. The caller
   * runs in the transaction that replaces the columns, holding the table's row lock.
   *
   * <p>The writes are bulk statements and locking reads, which see the latest committed rows on
   * every database; a plain read could return the snapshot of MySQL's REPEATABLE READ. Every moved
   * row is deleted before any is inserted, so a swap of two names, or a rename onto a dropped
   * column's name, cannot meet the unique key. Nothing is issued when no column is dropped or
   * renamed.
   *
   * @param session the session of the commit's transaction
   * @param tableId the id of the table whose columns are replaced
   * @param before the columns of the schema being replaced
   * @param after the columns of the new schema
   */
  public static void reconcile(
      Session session, UUID tableId, List<ColumnKey> before, List<ColumnKey> after) {
    Map<String, String> newNameByOldName = match(before, after);
    Set<String> dropped = new HashSet<>();
    Map<String, String> moved = new LinkedHashMap<>();
    for (ColumnKey column : before) {
      String newName = newNameByOldName.get(column.name());
      if (newName == null) {
        dropped.add(column.name());
      } else if (!newName.equals(column.name())) {
        moved.put(column.name(), newName);
      }
    }
    if (!dropped.isEmpty()) {
      deleteRows(session, tableId, dropped);
    }
    if (!moved.isEmpty()) {
      move(session, tableId, moved);
    }
  }

  /** The new name of each old column that has a match; an old column without one is absent. */
  private static Map<String, String> match(List<ColumnKey> before, List<ColumnKey> after) {
    Map<String, String> matches = new HashMap<>();
    boolean byId =
        before.stream().anyMatch(c -> c.stableId() != null)
            && after.stream().anyMatch(c -> c.stableId() != null);
    if (!byId) {
      Set<String> afterNames = new HashSet<>();
      after.forEach(c -> afterNames.add(c.name()));
      before.stream()
          .filter(c -> afterNames.contains(c.name()))
          .forEach(c -> matches.put(c.name(), c.name()));
      return matches;
    }
    Map<String, String> nameById = new HashMap<>();
    after.stream()
        .filter(c -> c.stableId() != null)
        .forEach(c -> nameById.put(c.stableId(), c.name()));
    Set<String> claimedNames = new HashSet<>();
    for (ColumnKey column : before) {
      if (column.stableId() != null && nameById.containsKey(column.stableId())) {
        String newName = nameById.get(column.stableId());
        matches.put(column.name(), newName);
        claimedNames.add(newName);
      }
    }
    Set<String> afterNames = new HashSet<>();
    after.forEach(c -> afterNames.add(c.name()));
    for (ColumnKey column : before) {
      if (column.stableId() == null
          && afterNames.contains(column.name())
          && !claimedNames.contains(column.name())) {
        matches.put(column.name(), column.name());
        claimedNames.add(column.name());
      }
    }
    return matches;
  }

  private static void deleteRows(Session session, UUID tableId, Set<String> columnNames) {
    session
        .createMutationQuery(
            "DELETE FROM TagAssignmentDAO WHERE entityId = :entityId"
                + " AND columnName IN (:columnNames)")
        .setParameter("entityId", tableId)
        .setParameterList("columnNames", columnNames)
        .executeUpdate();
  }

  /** Re-creates the rows of each renamed column under its new name, with their key and value. */
  private static void move(Session session, UUID tableId, Map<String, String> newNameByOldName) {
    List<TagAssignmentDAO> rows =
        session
            .createQuery(
                "FROM TagAssignmentDAO WHERE entityId = :entityId"
                    + " AND columnName IN (:columnNames)",
                TagAssignmentDAO.class)
            .setParameter("entityId", tableId)
            .setParameterList("columnNames", newNameByOldName.keySet())
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    List<TagAssignmentDAO> copies = new ArrayList<>();
    for (TagAssignmentDAO row : rows) {
      copies.add(
          TagAssignmentDAO.builder()
              .entityId(tableId)
              .columnName(newNameByOldName.get(row.getColumnName()))
              .tagKey(row.getTagKey())
              .tagValue(row.getTagValue())
              .updatedAt(row.getUpdatedAt())
              .updatedBy(row.getUpdatedBy())
              .build());
      session.detach(row);
    }
    deleteRows(session, tableId, newNameByOldName.keySet());
    copies.forEach(session::persist);
    session.flush();
  }
}
