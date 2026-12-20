# EntityTagAssignmentsApi

All URIs are relative to *http://localhost:8080/api/2.1/unity-catalog*

| Method | HTTP request | Description |
|------------- | ------------- | -------------|
| [**createEntityTagAssignment**](EntityTagAssignmentsApi.md#createEntityTagAssignment) | **POST** /entity-tag-assignments | Create a tag assignment |
| [**deleteEntityTagAssignment**](EntityTagAssignmentsApi.md#deleteEntityTagAssignment) | **DELETE** /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key} | Delete a tag assignment |
| [**getEntityTagAssignment**](EntityTagAssignmentsApi.md#getEntityTagAssignment) | **GET** /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key} | Get a tag assignment |
| [**listEntityTagAssignments**](EntityTagAssignmentsApi.md#listEntityTagAssignments) | **GET** /entity-tag-assignments/{entity_type}/{entity_name}/tags | List tag assignments |
| [**updateEntityTagAssignment**](EntityTagAssignmentsApi.md#updateEntityTagAssignment) | **PATCH** /entity-tag-assignments/{entity_type}/{entity_name}/tags/{tag_key} | Update a tag assignment |


<a name="createEntityTagAssignment"></a>
# **createEntityTagAssignment**
> EntityTagAssignment createEntityTagAssignment(CreateEntityTagAssignment)

Create a tag assignment

    Creates one tag assignment on a catalog, schema, table, column or volume. It fails with 409 when the entity already has an assignment with this key; use update to change its value. &#x60;update_time&#x60; and &#x60;updated_by&#x60; in the request are ignored. 

### Parameters

|Name | Type | Description  | Notes |
|------------- | ------------- | ------------- | -------------|
| **CreateEntityTagAssignment** | [**CreateEntityTagAssignment**](../Models/CreateEntityTagAssignment.md)|  | |

### Return type

[**EntityTagAssignment**](../Models/EntityTagAssignment.md)

### Authorization

No authorization required

### HTTP request headers

- **Content-Type**: application/json
- **Accept**: application/json

<a name="deleteEntityTagAssignment"></a>
# **deleteEntityTagAssignment**
> oas_any_type_not_mapped deleteEntityTagAssignment(entity\_type, entity\_name, tag\_key)

Delete a tag assignment

    Deletes one tag assignment. It is not idempotent: deleting an absent key fails with 404. 

### Parameters

|Name | Type | Description  | Notes |
|------------- | ------------- | ------------- | -------------|
| **entity\_type** | **String**| The entity type, one of &#x60;catalogs&#x60;, &#x60;schemas&#x60;, &#x60;tables&#x60;, &#x60;columns&#x60; or &#x60;volumes&#x60; | [default to null] |
| **entity\_name** | **String**| The fully qualified name of the entity: &#x60;catalog&#x60;, &#x60;catalog.schema&#x60;, &#x60;catalog.schema.table&#x60;, &#x60;catalog.schema.table.column&#x60; or &#x60;catalog.schema.volume&#x60;. A column name may contain &#x60;.&#x60;.  | [default to null] |
| **tag\_key** | **String**| The tag key | [default to null] |

### Return type

[**oas_any_type_not_mapped**](../Models/AnyType.md)

### Authorization

No authorization required

### HTTP request headers

- **Content-Type**: Not defined
- **Accept**: application/json

<a name="getEntityTagAssignment"></a>
# **getEntityTagAssignment**
> EntityTagAssignment getEntityTagAssignment(entity\_type, entity\_name, tag\_key)

Get a tag assignment

    Gets one tag assignment. It fails with 404 when the entity has no assignment with this key. 

### Parameters

|Name | Type | Description  | Notes |
|------------- | ------------- | ------------- | -------------|
| **entity\_type** | **String**| The entity type, one of &#x60;catalogs&#x60;, &#x60;schemas&#x60;, &#x60;tables&#x60;, &#x60;columns&#x60; or &#x60;volumes&#x60; | [default to null] |
| **entity\_name** | **String**| The fully qualified name of the entity: &#x60;catalog&#x60;, &#x60;catalog.schema&#x60;, &#x60;catalog.schema.table&#x60;, &#x60;catalog.schema.table.column&#x60; or &#x60;catalog.schema.volume&#x60;. A column name may contain &#x60;.&#x60;.  | [default to null] |
| **tag\_key** | **String**| The tag key | [default to null] |

### Return type

[**EntityTagAssignment**](../Models/EntityTagAssignment.md)

### Authorization

No authorization required

### HTTP request headers

- **Content-Type**: Not defined
- **Accept**: application/json

<a name="listEntityTagAssignments"></a>
# **listEntityTagAssignments**
> ListEntityTagAssignmentsResponse listEntityTagAssignments(entity\_type, entity\_name, max\_results, page\_token)

List tag assignments

    Lists the tag assignments made directly on one entity. Tags of the entity&#39;s parents or columns are not included. There is no guarantee of a specific ordering of the elements in the array. 

### Parameters

|Name | Type | Description  | Notes |
|------------- | ------------- | ------------- | -------------|
| **entity\_type** | **String**| The entity type, one of &#x60;catalogs&#x60;, &#x60;schemas&#x60;, &#x60;tables&#x60;, &#x60;columns&#x60; or &#x60;volumes&#x60; | [default to null] |
| **entity\_name** | **String**| The fully qualified name of the entity: &#x60;catalog&#x60;, &#x60;catalog.schema&#x60;, &#x60;catalog.schema.table&#x60;, &#x60;catalog.schema.table.column&#x60; or &#x60;catalog.schema.volume&#x60;. A column name may contain &#x60;.&#x60;.  | [default to null] |
| **max\_results** | **Integer**| Maximum number of assignments to return (page length).  If not set, the page length is set to a server configured value. - when set to a value greater than 0, the page length is the minimum of this value and a server configured value; - when set to 0, the page length is set to a server configured value; - when set to a value less than 0, an invalid parameter error is returned;  Note: a page may be empty while &#x60;next_page_token&#x60; is present.  | [optional] [default to null] |
| **page\_token** | **String**| Opaque token returned by a previous request. It must be included in the request to retrieve the next page of results (pagination). | [optional] [default to null] |

### Return type

[**ListEntityTagAssignmentsResponse**](../Models/ListEntityTagAssignmentsResponse.md)

### Authorization

No authorization required

### HTTP request headers

- **Content-Type**: Not defined
- **Accept**: application/json

<a name="updateEntityTagAssignment"></a>
# **updateEntityTagAssignment**
> EntityTagAssignment updateEntityTagAssignment(entity\_type, entity\_name, tag\_key, update\_mask, EntityTagAssignment)

Update a tag assignment

    Updates the value of one tag assignment. &#x60;tag_value&#x60; is the only updatable field. When the body omits &#x60;tag_value&#x60; or sends an empty one, the tag becomes key-only. The identity fields of the body, when present, must equal the path values. 

### Parameters

|Name | Type | Description  | Notes |
|------------- | ------------- | ------------- | -------------|
| **entity\_type** | **String**| The entity type, one of &#x60;catalogs&#x60;, &#x60;schemas&#x60;, &#x60;tables&#x60;, &#x60;columns&#x60; or &#x60;volumes&#x60; | [default to null] |
| **entity\_name** | **String**| The fully qualified name of the entity: &#x60;catalog&#x60;, &#x60;catalog.schema&#x60;, &#x60;catalog.schema.table&#x60;, &#x60;catalog.schema.table.column&#x60; or &#x60;catalog.schema.volume&#x60;. A column name may contain &#x60;.&#x60;.  | [default to null] |
| **tag\_key** | **String**| The tag key | [default to null] |
| **update\_mask** | **String**| Comma-separated names of the fields to update, without spaces; &#x60;*&#x60; replaces all updatable fields. Only &#x60;tag_value&#x60; is updatable.  | [default to null] |
| **EntityTagAssignment** | [**EntityTagAssignment**](../Models/EntityTagAssignment.md)|  | |

### Return type

[**EntityTagAssignment**](../Models/EntityTagAssignment.md)

### Authorization

No authorization required

### HTTP request headers

- **Content-Type**: application/json
- **Accept**: application/json

