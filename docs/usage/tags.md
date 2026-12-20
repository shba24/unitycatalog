# Tags

A tag is a key/value annotation on a catalog, schema, table, column or volume. Tags classify objects, for example
`sensitivity=restricted` on a table or `pii=email` on a column, so that everyone who reads the catalog sees the
same classification. They are stored only in Unity Catalog, apart from the object's `properties`, and they never
change how a table behaves. A tag does not grant or deny access.

See [Limits](#limits) for what the API does not cover.

## Tag an object

Use the [REST API](api/tags.md) or the [CLI](cli.md#tag-management-cli-usage). Both name the tagged object by its
type and its full name.

| `entity_type` | `entity_name`                                                                              |
| ------------- | ------------------------------------------------------------------------------------------ |
| `catalogs`    | `catalog`                                                                                  |
| `schemas`     | `catalog.schema`                                                                           |
| `tables`      | `catalog.schema.table`; a view is a table                                                  |
| `columns`     | `catalog.schema.table.column`; the column name is everything after the third `.` and may contain `.` |
| `volumes`     | `catalog.schema.volume`                                                                    |

Functions, registered models and model versions cannot be tagged yet.

```sh
bin/uc tag create --entity_type columns --entity_name unity.default.marksheet.id \
  --tag_key pii --tag_value ssn
bin/uc tag list --entity_type columns --entity_name unity.default.marksheet.id
```

## Keys, values and limits

- A key has 1 to 256 characters, and a value at most 256. A key cannot contain any of `. , - = / :`.
- Neither a key nor a value can have leading or trailing spaces.
- Keys are case sensitive: `Sales` and `sales` are two tags. On MySQL this needs the binary collation
  `utf8mb4_0900_bin` that the [deployment guide](../server/deployment.md) already requires. With a case-insensitive
  collation, creating a key that differs from an existing one only in case fails with `ALREADY_EXISTS`.
- The value is optional. A tag without one is returned with the value `""`.
- An object holds at most 50 tags, and a table at most 1,000 column tags across its columns.
- An object has at most one tag per key. Creating a key twice fails with `ALREADY_EXISTS`; update the tag instead.
  Deleting or updating a key the object does not have fails with `NOT_FOUND`.

A request that breaks a rule fails with `INVALID_ARGUMENT` and changes nothing. On H2 a key or value with
characters outside the Basic Multilingual Plane can be rejected before it reaches 256 characters, because H2
counts UTF-16 units.

## Who can tag and who can read tags

Writing a tag needs ownership of the object, or the `APPLY TAG` privilege on it or on a parent, together with
`USE CATALOG` on its catalog and `USE SCHEMA` on its schema. Owning the catalog or the schema counts as holding its
usage privilege. Tagging a schema needs only `USE CATALOG`, and tagging a catalog needs neither. A column has no
privileges of its own: its tags are checked on its table.

`MANAGE` and owning a parent catalog or schema do not allow tagging by themselves. A principal with either can
grant `APPLY TAG`. See [Users and Privileges](../server/users-privileges.md) for granting it.

Reading tags needs the same access as reading the object's metadata, `BROWSE` on its catalog included, so a
caller who can only browse an object can read its tags. A caller without the access gets `PERMISSION_DENIED`
whatever the column or key, so the error does not reveal which columns or tags exist.

## What happens to tags

- **Renaming** a catalog, schema, volume or table keeps its tags, and those of what is inside it. Tags are stored
  against the object's id.
- **Dropping** an object deletes its tags. Dropping a table also deletes the tags of its columns, so an object that
  is created again under the same name starts without tags.
- **Changing the columns of a table** keeps the tags of the columns that stay. The server stores no id for a
  column, so what stays depends on how the change reaches it:

  | Change                                                                                 | A column keeps its tags                                  |
  | -------------------------------------------------------------------------------------- | -------------------------------------------------------- |
  | An Iceberg REST catalog commit                                                         | when its Iceberg field id stays, also under a new name   |
  | A UC Delta API update of a table with column mapping                                   | when its column mapping id (id mode) or physical name (name mode) stays, also under a new name |
  | A UC Delta API update of a table without column mapping, or one that enables column mapping | when its exact name stays                           |
  | A view update                                                                          | when its exact name stays                                |
  | A Delta commit through the legacy `DeltaCommitsService`                                | when its exact name stays                                |

  **A column's tags follow it through a rename only on the UC Delta API (for tables with column mapping) and on
  the Iceberg REST catalog.** On every other path a renamed column counts as dropped, and its tags are deleted.
  A column that is dropped and added again under the same name has no tags. Column names are case sensitive, so
  `Phone` and `phone` are two columns, except where a commit identifies a column by id: renaming `phone` to
  `Phone` there keeps the tags.

## Limits

- Only catalogs, schemas, tables, columns and volumes can be tagged.
- There is no `source_type` field. `update_time` and `updated_by` are kept, and `updated_by` is absent when the
  server runs without authentication.
- Updating a tag without a `tag_value` makes it a tag with a key only. The body's identity fields must equal the
  path when present, and `update_mask` is required. Only `tag_value` can be updated.
- Listing returns only the tags set on the object, not those of its parents.
