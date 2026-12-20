package io.unitycatalog.cli.tag;

import io.unitycatalog.cli.BaseCliOperations;
import io.unitycatalog.client.ApiException;
import io.unitycatalog.client.model.EntityTagAssignment;
import io.unitycatalog.client.model.ListEntityTagAssignmentsResponse;
import io.unitycatalog.server.base.ServerConfig;
import java.util.ArrayList;
import java.util.List;

/** Runs the {@code uc tag} commands the way a user does, and parses their JSON output. */
public class CliTagOperations extends BaseCliOperations {

  public CliTagOperations(ServerConfig config) {
    super("tag", config);
  }

  private static List<String> entity(String type, String name) {
    return new ArrayList<>(List.of("--entity_type", type, "--entity_name", name));
  }

  private static List<String> tag(String type, String name, String key, String value) {
    List<String> args = entity(type, name);
    args.addAll(List.of("--tag_key", key));
    if (value != null) {
      args.addAll(List.of("--tag_value", value));
    }
    return args;
  }

  public EntityTagAssignment create(String type, String name, String key, String value)
      throws ApiException {
    return execute(EntityTagAssignment.class, "create", tag(type, name, key, value));
  }

  public EntityTagAssignment get(String type, String name, String key) throws ApiException {
    return execute(EntityTagAssignment.class, "get", tag(type, name, key, null));
  }

  /** A null value makes the tag key-only. */
  public EntityTagAssignment update(String type, String name, String key, String value)
      throws ApiException {
    return execute(EntityTagAssignment.class, "update", tag(type, name, key, value));
  }

  public void delete(String type, String name, String key) throws ApiException {
    execute(void.class, "delete", tag(type, name, key, null));
  }

  public ListEntityTagAssignmentsResponse list(String type, String name) throws ApiException {
    return execute(ListEntityTagAssignmentsResponse.class, "list", entity(type, name));
  }
}
