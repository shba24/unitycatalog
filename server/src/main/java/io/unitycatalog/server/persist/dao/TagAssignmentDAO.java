package io.unitycatalog.server.persist.dao;

import io.unitycatalog.server.model.EntityTagAssignment;
import io.unitycatalog.server.service.tags.TagEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.Date;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;

/**
 * One tag on one catalog, schema, table or volume, or on a column of a table. It is stored against
 * the id of that object, so it stays with the object through renames. A column has no id of its
 * own: its tags use the table's id and the column's exact name. Other entities use {@code ""} as
 * the column name.
 */
@Entity
@Table(
    name = "uc_tag_assignments",
    uniqueConstraints = {
      @UniqueConstraint(
          name = "uc_tag_assignments_key",
          columnNames = {"entity_id", "column_name", "tag_key"})
    })
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TagAssignmentDAO implements UuidEntity {
  public static final int MAX_LENGTH = 256;

  /** The column name of an assignment on an entity that is not a column. */
  public static final String NO_COLUMN = "";

  @Id
  @UuidGenerator
  @Column(name = "id", updatable = false, nullable = false)
  private UUID id;

  @Column(name = "entity_id", nullable = false)
  private UUID entityId;

  @Column(name = "column_name", nullable = false)
  private String columnName;

  @Column(name = "tag_key", nullable = false, length = MAX_LENGTH)
  private String tagKey;

  @Column(name = "tag_value", nullable = false, length = MAX_LENGTH)
  private String tagValue;

  @Column(name = "updated_at", nullable = false)
  private Date updatedAt;

  @Column(name = "updated_by")
  private String updatedBy;

  /** The assignment as the API returns it, naming {@code entity} as the request did. */
  public EntityTagAssignment toEntityTagAssignment(TagEntity entity) {
    return new EntityTagAssignment()
        .entityType(entity.entityType())
        .entityName(entity.entityName())
        .tagKey(tagKey)
        .tagValue(tagValue)
        .updateTime(updatedAt.toInstant().toString())
        .updatedBy(updatedBy);
  }
}
