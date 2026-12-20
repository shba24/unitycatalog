# How to work with Tags using the REST API

Use the `/entity-tag-assignments` endpoint to work with the tags of catalogs, schemas, tables, columns and volumes.
See [Tags](../tags.md) for what tags are, the rules for keys and values, and who may write and read them.

An object is named by its `entity_type` (`catalogs`, `schemas`, `tables`, `columns` or `volumes`) and its full
`entity_name`, such as `catalog.schema.table.column` for a column. A column name that contains `/` must be sent
percent-encoded in a path, as `%2F`.

| Method | Description                       | Endpoint                                                              |
| ------ | --------------------------------- | --------------------------------------------------------------------- |
| POST   | Create a tag on an object         | /entity-tag-assignments                                               |
| GET    | Retrieve one tag of an object     | /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key}    |
| PATCH  | Change the value of a tag         | /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key}    |
| DELETE | Remove a tag                      | /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key}    |
| GET    | List the tags set on an object    | /entity-tag-assignments/{entity_type}/{entity_name}/tags              |

Examples are demonstrated using Python and the `requests` library.

<!-- prettier-ignore -->
!!! note "Unity Catalog server"
    The examples assume a local Unity Catalog server running at the default location `http://localhost:8080`. Update the `BASE_URL` if your server is running somewhere else.

## How to create a tag

Send the object and the tag in the body of a `POST`. `tag_value` is optional: leave it out for a tag with a key only.
The response returns the tag, with `update_time` and `updated_by`, which the server sets. A key the object already
has fails with `ALREADY_EXISTS` (409).

```python
BASE_URL = "http://localhost:8080/api/2.1/unity-catalog"
URL = f"{BASE_URL}/entity-tag-assignments"

response = requests.post(URL, headers=headers, json={
    "entity_type": "columns",
    "entity_name": "unity.default.marksheet.id",
    "tag_key": "pii",
    "tag_value": "ssn",
})
response.json()
```

```
{'entity_type': 'columns',
 'entity_name': 'unity.default.marksheet.id',
 'tag_key': 'pii',
 'tag_value': 'ssn',
 'update_time': '2026-12-11T10:15:30Z',
 'updated_by': 'steward@example.com'}
```

## How to get a tag

```python
URL = f"{BASE_URL}/entity-tag-assignments/columns/unity.default.marksheet.id/tags/pii"
response = requests.get(URL, headers=headers)
response.json()
```

A key the object does not have fails with `NOT_FOUND` (404).

## How to update a tag

A `PATCH` changes the value of a tag. The `update_mask` query parameter is required: use
`tag_value` or `*`. Leaving `tag_value` out of the body, or sending `""`, makes the tag a tag with a key only.

```python
URL = f"{BASE_URL}/entity-tag-assignments/columns/unity.default.marksheet.id/tags/pii"
response = requests.patch(URL, headers=headers, params={"update_mask": "tag_value"},
                          json={"tag_value": "national_id"})
response.json()
```

## How to delete a tag

```python
URL = f"{BASE_URL}/entity-tag-assignments/columns/unity.default.marksheet.id/tags/pii"
response = requests.delete(URL, headers=headers)
response.json()
```

This returns `{}`. Deleting a key the object does not have fails with `NOT_FOUND` (404).

## How to list the tags of an object

The list holds the tags set on the object itself, not those of its parents or of its columns. It is paginated with
`max_results` and `page_token`, as the other list endpoints are. Read pages until `next_page_token` is absent.

```python
URL = f"{BASE_URL}/entity-tag-assignments/tables/unity.default.marksheet/tags"
response = requests.get(URL, headers=headers, params={"max_results": 100})
response.json()
```

```
{'tag_assignments': [{'entity_type': 'tables',
   'entity_name': 'unity.default.marksheet',
   'tag_key': 'domain',
   'tag_value': 'people',
   'update_time': '2026-12-11T10:18:00Z',
   'updated_by': 'steward@example.com'}]}
```
