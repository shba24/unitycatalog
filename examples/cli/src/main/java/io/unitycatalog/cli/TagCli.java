package io.unitycatalog.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.unitycatalog.cli.utils.CliParams;
import io.unitycatalog.cli.utils.CliUtils;
import io.unitycatalog.cli.utils.Pagination;
import io.unitycatalog.client.ApiClient;
import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.api.EntityTagAssignmentsApi;
import io.unitycatalog.client.model.CreateEntityTagAssignment;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.client.model.ListEntityTagAssignmentsResponse;
import org.apache.commons.cli.CommandLine;
import org.json.JSONObject;

/** The {@code uc tag} commands, which manage the tag assignments of an entity. */
public class TagCli {
  private static final String UPDATE_MASK = "tag_value";
  private static ObjectWriter objectWriter;

  public static void handle(CommandLine cmd, ApiClient apiClient)
      throws JsonProcessingException, ApiException {
    EntityTagAssignmentsApi tagsApi = new EntityTagAssignmentsApi(apiClient);
    String[] subArgs = cmd.getArgs();
    objectWriter = CliUtils.getObjectWriter(cmd);
    String subCommand = subArgs[1];
    JSONObject json = CliUtils.createJsonFromOptions(cmd);
    String output = CliUtils.EMPTY;
    switch (subCommand) {
      case CliUtils.CREATE:
        output = createTag(tagsApi, json);
        break;
      case CliUtils.GET:
        output = getTag(tagsApi, json);
        break;
      case CliUtils.UPDATE:
        output = updateTag(tagsApi, json);
        break;
      case CliUtils.DELETE:
        output = deleteTag(tagsApi, json);
        break;
      case CliUtils.LIST:
        output = listTags(tagsApi, json);
        break;
      default:
        CliUtils.printEntityHelp(CliUtils.TAG);
    }
    CliUtils.postProcessAndPrintOutput(cmd, output, subCommand);
  }

  private static String createTag(EntityTagAssignmentsApi tagsApi, JSONObject json)
      throws JsonProcessingException, ApiException {
    return objectWriter.writeValueAsString(tagsApi.createEntityTagAssignment(assignment(json)));
  }

  private static String getTag(EntityTagAssignmentsApi tagsApi, JSONObject json)
      throws JsonProcessingException, ApiException {
    return objectWriter.writeValueAsString(
        tagsApi.getEntityTagAssignment(entityType(json), entityName(json), tagKey(json)));
  }

  /** Always updates {@code tag_value}, so a missing {@code --tag_value} makes the tag key-only. */
  private static String updateTag(EntityTagAssignmentsApi tagsApi, JSONObject json)
      throws JsonProcessingException, ApiException {
    return objectWriter.writeValueAsString(
        tagsApi.updateEntityTagAssignment(
            entityType(json),
            entityName(json),
            tagKey(json),
            UPDATE_MASK,
            new EntityTagAssignment().tagValue(json.optString(tagValueParam(), null))));
  }

  private static String deleteTag(EntityTagAssignmentsApi tagsApi, JSONObject json)
      throws ApiException {
    tagsApi.deleteEntityTagAssignment(entityType(json), entityName(json), tagKey(json));
    return CliUtils.EMPTY;
  }

  private static String listTags(EntityTagAssignmentsApi tagsApi, JSONObject json)
      throws JsonProcessingException, ApiException {
    return objectWriter.writeValueAsString(
        new ListEntityTagAssignmentsResponse()
            .tagAssignments(
                Pagination.listAllPages(
                    json,
                    (maxResults, pageToken) ->
                        tagsApi.listEntityTagAssignments(
                            entityType(json), entityName(json), maxResults, pageToken),
                    ListEntityTagAssignmentsResponse::getTagAssignments,
                    ListEntityTagAssignmentsResponse::getNextPageToken)));
  }

  private static CreateEntityTagAssignment assignment(JSONObject json) {
    return new CreateEntityTagAssignment()
        .entityType(entityType(json))
        .entityName(entityName(json))
        .tagKey(tagKey(json))
        .tagValue(json.optString(tagValueParam(), null));
  }

  private static String entityType(JSONObject json) {
    return json.getString(CliParams.ENTITY_TYPE.getServerParam());
  }

  private static String entityName(JSONObject json) {
    return json.getString(CliParams.ENTITY_NAME.getServerParam());
  }

  private static String tagKey(JSONObject json) {
    return json.getString(CliParams.TAG_KEY.getServerParam());
  }

  private static String tagValueParam() {
    return CliParams.TAG_VALUE.getServerParam();
  }
}
