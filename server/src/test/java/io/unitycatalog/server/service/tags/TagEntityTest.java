package io.unitycatalog.server.service.tags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.model.SecurableType;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

public class TagEntityTest {

  private static Stream<Arguments> validEntities() {
    return Stream.of(
        Arguments.of("catalogs", "main", SecurableType.CATALOG, "main", ""),
        Arguments.of("schemas", "main.hr", SecurableType.SCHEMA, "main.hr", ""),
        Arguments.of("tables", "main.hr.patients", SecurableType.TABLE, "main.hr.patients", ""),
        Arguments.of("volumes", "main.hr.docs", SecurableType.VOLUME, "main.hr.docs", ""),
        Arguments.of(
            "columns", "main.hr.patients.ssn", SecurableType.TABLE, "main.hr.patients", "ssn"),
        // The column name is everything after the third dot, and may itself contain dots.
        Arguments.of(
            "columns", "main.hr.patients.a.b", SecurableType.TABLE, "main.hr.patients", "a.b"),
        Arguments.of(
            "columns", "main.hr.patients.a/b c", SecurableType.TABLE, "main.hr.patients", "a/b c"));
  }

  @ParameterizedTest
  @MethodSource("validEntities")
  public void parsesValidNames(
      String type, String name, SecurableType securableType, String securableName, String column) {
    TagEntity entity = TagEntity.parse(type, name);

    assertThat(entity.securableType()).isEqualTo(securableType);
    assertThat(entity.securableName()).isEqualTo(securableName);
    assertThat(entity.columnName()).isEqualTo(column);
    assertThat(entity.entityType()).isEqualTo(type);
    assertThat(entity.entityName()).isEqualTo(name);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "NULL",
      value = {
        // unknown, unsupported and wrongly cased types
        "functions, main.hr.f",
        "model-versions, main.hr.m.1",
        "registered-models, main.hr.m",
        "Tables, main.hr.t",
        "foo, main",
        "NULL, main",
        "'', main",
        // missing, extra and empty parts
        "catalogs, NULL",
        "catalogs, ''",
        "catalogs, main.hr",
        "schemas, main",
        "schemas, main.hr.x",
        "tables, main.hr",
        "tables, main.hr.t.c",
        "tables, main..t",
        "volumes, main.hr",
        "volumes, main.hr.v.x",
        "columns, main.hr.t",
        "columns, main.hr.t.",
        "columns, .main.hr.t.c",
        "columns, main..t.c",
        "tables, .main.hr",
        "catalogs, .main",
      })
  public void rejectsMalformedEntitiesWithInvalidArgument(String type, String name) {
    assertThatThrownBy(() -> TagEntity.parse(type, name))
        .isInstanceOfSatisfying(
            BaseException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_ARGUMENT));
  }
}
