# EntityTagAssignment
## Properties

| Name | Type | Description | Notes |
|------------ | ------------- | ------------- | -------------|
| **entity\_type** | **String** | The entity type, one of &#x60;catalogs&#x60;, &#x60;schemas&#x60;, &#x60;tables&#x60;, &#x60;columns&#x60; or &#x60;volumes&#x60;. | [optional] [default to null] |
| **entity\_name** | **String** | The fully qualified name of the entity. | [optional] [default to null] |
| **tag\_key** | **String** | The tag key, 1 to 256 characters, none of &#x60;. , - &#x3D; / :&#x60;, without leading or trailing spaces. | [optional] [default to null] |
| **tag\_value** | **String** | The tag value, at most 256 characters, without leading or trailing spaces. Omitted or empty for a key-only tag. | [optional] [default to null] |
| **update\_time** | **String** | Output only; ignored in requests. The time of the last change, as an RFC 3339 timestamp in UTC. | [optional] [default to null] |
| **updated\_by** | **String** | Output only; ignored in requests. The principal that made the last change. | [optional] [default to null] |

[[Back to Model list]](../README.md#documentation-for-models) [[Back to API list]](../README.md#documentation-for-api-endpoints) [[Back to README]](../README.md)

