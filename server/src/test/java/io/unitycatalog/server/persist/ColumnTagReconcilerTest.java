package io.unitycatalog.server.persist;

import static org.assertj.core.api.Assertions.assertThat;

import io.unitycatalog.server.persist.ColumnTagReconciler.ColumnKey;
import io.unitycatalog.server.persist.dao.TagAssignmentDAO;
import io.unitycatalog.server.testdatabase.TempDatabase;
import io.unitycatalog.server.testdatabase.TestDatabase;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.Transaction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Which column tags survive a commit that replaces a table's columns. Each old column carries one
 * tag whose value is its own old name, so the rows left show which old column each tag came from.
 */
class ColumnTagReconcilerTest {

  @TempDatabase private TestDatabase testDatabase;

  private static ColumnKey col(String name, String id) {
    return new ColumnKey(name, id);
  }

  private static ColumnKey col(String name) {
    return new ColumnKey(name, null);
  }

  /** The expected rows are {@code newName=oldName}. */
  private static Stream<Arguments> commits() {
    return Stream.of(
        Arguments.of(
            "an id commit keeps a column that is still there",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "1"), col("b", "2"), col("c", "3")),
            Set.of("a=a", "b=b")),
        Arguments.of(
            "an id commit drops the tags of a column whose id is gone",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "1")),
            Set.of("a=a")),
        Arguments.of(
            "an id commit moves the tags of a renamed column",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "1"), col("c", "2")),
            Set.of("a=a", "c=b")),
        Arguments.of(
            "an id commit keeps the tags of a case-only rename",
            List.of(col("phone", "1")),
            List.of(col("Phone", "1")),
            Set.of("Phone=phone")),
        Arguments.of(
            "a dropped column re-added under its name with a new id has no tags",
            List.of(col("a", "1")),
            List.of(col("b", "2"), col("a", "3")),
            Set.of()),
        Arguments.of(
            "a rename onto a dropped column's name carries only the renamed column's tags",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "2")),
            Set.of("a=b")),
        Arguments.of(
            "a swap of two names moves each column's tags with its id",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "2"), col("b", "1")),
            Set.of("a=b", "b=a")),
        Arguments.of(
            "an old column without an id keeps its tags when no id match claimed its name",
            List.of(col("a"), col("b", "2")),
            List.of(col("a"), col("b", "2")),
            Set.of("a=a", "b=b")),
        Arguments.of(
            "an old column without an id loses its tags when an id match claimed its name",
            List.of(col("a"), col("b", "2")),
            List.of(col("a", "2")),
            Set.of("a=b")),
        Arguments.of(
            "an old column without an id keeps its tags on a new column of its name that has an id",
            List.of(col("a"), col("b", "2")),
            List.of(col("a", "9"), col("b", "2")),
            Set.of("a=a", "b=b")),
        Arguments.of(
            "without ids, a column whose exact name stays keeps its tags",
            List.of(col("a"), col("b"), col("c")),
            List.of(col("a"), col("c"), col("d")),
            Set.of("a=a", "c=c")),
        Arguments.of(
            "without ids, a rename is a drop", List.of(col("a")), List.of(col("b")), Set.of()),
        Arguments.of(
            "without ids, a case-only rename is a drop",
            List.of(col("phone")),
            List.of(col("Phone")),
            Set.of()),
        Arguments.of(
            "ids on one side only are not ids",
            List.of(col("a", "1")),
            List.of(col("a")),
            Set.of("a=a")),
        Arguments.of(
            "an unchanged schema changes nothing",
            List.of(col("a", "1"), col("b", "2")),
            List.of(col("a", "1"), col("b", "2")),
            Set.of("a=a", "b=b")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commits")
  void reconcilesTheTagsOfTheColumns(
      String description, List<ColumnKey> before, List<ColumnKey> after, Set<String> expected) {
    UUID tableId = UUID.randomUUID();
    UUID otherEntity = UUID.randomUUID();
    Date earlier = new Date(1_000_000L);
    try (Session session = testDatabase.sessionFactory().openSession()) {
      Transaction tx = session.beginTransaction();
      for (ColumnKey column : before) {
        session.persist(row(tableId, column.name(), "pii", column.name(), earlier));
        // Key-only tags and other keys move with the column too.
        session.persist(row(tableId, column.name(), "domain", "", earlier));
      }
      // The table's own tags and another table's tags are never touched.
      session.persist(row(tableId, "", "pii", "table", earlier));
      session.persist(row(otherEntity, before.get(0).name(), "pii", "other", earlier));
      tx.commit();
    }

    try (Session session = testDatabase.sessionFactory().openSession()) {
      Transaction tx = session.beginTransaction();
      ColumnTagReconciler.reconcile(session, tableId, before, after);
      tx.commit();
    }

    try (Session session = testDatabase.sessionFactory().openSession()) {
      List<TagAssignmentDAO> rows =
          session
              .createQuery(
                  "FROM TagAssignmentDAO WHERE entityId = :id AND columnName <> ''",
                  TagAssignmentDAO.class)
              .setParameter("id", tableId)
              .list();
      assertThat(
              rows.stream()
                  .filter(r -> r.getTagKey().equals("pii"))
                  .map(r -> r.getColumnName() + "=" + r.getTagValue())
                  .collect(Collectors.toSet()))
          .isEqualTo(expected);
      assertThat(
              rows.stream().filter(r -> r.getTagKey().equals("domain")).map(r -> r.getColumnName()))
          .containsExactlyInAnyOrderElementsOf(
              expected.stream().map(e -> e.substring(0, e.indexOf('='))).toList());
      assertThat(rows)
          .allSatisfy(r -> assertThat(r.getUpdatedAt().getTime()).isEqualTo(earlier.getTime()));
      assertThat(
              session
                  .createQuery(
                      "SELECT count(*) FROM TagAssignmentDAO WHERE entityId = :id", Long.class)
                  .setParameter("id", tableId)
                  .getSingleResult())
          .isEqualTo(rows.size() + 1);
      assertThat(
              session
                  .createQuery(
                      "SELECT count(*) FROM TagAssignmentDAO WHERE entityId = :id", Long.class)
                  .setParameter("id", otherEntity)
                  .getSingleResult())
          .isEqualTo(1);
    }
  }

  private static TagAssignmentDAO row(
      UUID entityId, String column, String key, String value, Date updatedAt) {
    return TagAssignmentDAO.builder()
        .entityId(entityId)
        .columnName(column)
        .tagKey(key)
        .tagValue(value)
        .updatedAt(updatedAt)
        .updatedBy("steward@example.com")
        .build();
  }
}
