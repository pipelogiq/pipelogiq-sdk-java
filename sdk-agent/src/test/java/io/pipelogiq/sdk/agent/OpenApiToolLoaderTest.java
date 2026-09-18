package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.tools.*;
import java.util.*;
import org.junit.jupiter.api.*;

class OpenApiToolLoaderTest {
  static final String SPEC =
      """
      openapi: 3.0.3
      paths:
        /items/{id}:
          parameters:
            - name: id
              in: path
              required: true
              schema: {type: integer}
            - name: verbose
              in: query
              schema: {type: boolean}
          post:
            operationId: updateItem
            summary: Update an item
            tags: [items]
            parameters:
              - name: verbose
                in: query
                required: true
                schema: {type: string, enum: ['yes', 'no']}
            requestBody:
              content:
                application/json:
                  schema:
                    $ref: '#/components/schemas/Update'
            responses:
              '200':
                content:
                  application/json:
                    schema: {type: object, properties: {id: {type: integer}}}
        /internal/reset:
          delete:
            operationId: reset
            responses: {}
      components:
        schemas:
          Update:
            type: object
            required: [name]
            properties:
              name: {type: string}
              tags:
                type: array
                items: {type: string}
              nested:
                allOf:
                  - type: object
                    properties: {count: {type: integer}}
      """;

  @Test
  void yamlReferencesInheritanceArraysAndExamples() throws Exception {
    var options = new OpenApiToolLoader.Options();
    options.targetApiName = "domain";
    var tools = OpenApiToolLoader.parse(SPEC, options);
    assertEquals(2, tools.size());
    var tool = tools.get(0);
    assertEquals("domain", tool.targetApiName);
    assertTrue(tool.mutating());
    assertEquals("string", tool.params.get("verbose").type);
    assertTrue(tool.params.get("verbose").required);
    assertEquals(List.of("yes", "no"), tool.params.get("verbose").enumValues);
    assertEquals("path", tool.params.get("id").in);
    assertEquals("string", tool.params.get("tags").itemsType);
    assertEquals("integer", tool.params.get("nested").properties.get("count").type);
    assertNotNull(tool.responseExample);
  }

  @Test
  void filtersAreCaseInsensitiveAndCompose() throws Exception {
    var options = new OpenApiToolLoader.Options();
    options.includeTags.add("ITEMS");
    options.excludePathPrefixes.add("/internal");
    options.includeOperations.add("UPDATEITEM");
    assertEquals(1, OpenApiToolLoader.parse(SPEC, options).size());
    options.excludeOperations.add("updateitem");
    assertTrue(OpenApiToolLoader.parse(SPEC, options).isEmpty());
  }

  @Test
  void swaggerTwoBodyAndInlinePrimitiveParameters() throws Exception {
    String spec =
        """
        {"swagger":"2.0","paths":{"/x":{"post":{"parameters":[{"name":"q","in":"query","type":"integer"},{"name":"body","in":"body","schema":{"type":"object","required":["ok"],"properties":{"ok":{"type":"boolean"}}}}],"responses":{"200":{"schema":{"type":"string"}}}}}}}
        """;
    var tool = OpenApiToolLoader.parse(spec, new OpenApiToolLoader.Options()).get(0);
    assertEquals("integer", tool.params.get("q").type);
    assertTrue(tool.params.get("ok").required);
  }

  @Test
  void multipartAndUnionBodiesAreExplicitlyRejected() {
    String multipart =
        "{\"openapi\":\"3.0.0\",\"paths\":{\"/x\":{\"post\":{\"requestBody\":{\"content\":{\"multipart/form-data\":{\"schema\":{\"type\":\"object\"}}}}}}}}";
    assertThrows(
        IllegalArgumentException.class,
        () -> OpenApiToolLoader.parse(multipart, new OpenApiToolLoader.Options()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OpenApiToolLoader.parse(
                SPEC.replace("required: [name]", "oneOf: []"), new OpenApiToolLoader.Options()));
  }

  @Test
  void remoteReferencesAndCyclesAreRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OpenApiToolLoader.parse(
                SPEC.replace("#/components/schemas/Update", "https://example.invalid/schema.json"),
                new OpenApiToolLoader.Options()));
    String cycle = "{\"openapi\":\"3.0.0\",\"paths\":{\"/x\":{\"$ref\":\"#/paths/~1x\"}}}";
    assertThrows(
        IllegalArgumentException.class,
        () -> OpenApiToolLoader.parse(cycle, new OpenApiToolLoader.Options()));
  }

  @Test
  void specFetchHeadersDoNotLeakIntoToolDefinition() throws Exception {
    try (var http = new HttpFixture(r -> new HttpFixture.Response(200, SPEC))) {
      var options = new OpenApiToolLoader.Options();
      options.specFetchHeaders.put("Authorization", "Bearer fixture-spec-key");
      var tools =
          OpenApiToolLoader.load(
              http.url() + "/schema", options, java.net.http.HttpClient.newHttpClient());
      assertEquals(
          List.of("Bearer fixture-spec-key"), http.requests.get(0).headers().get("Authorization"));
      assertTrue(
          tools.stream().allMatch(t -> t.authentication == null && t.staticHeaders.isEmpty()));
    }
  }

  @Test
  void maxExampleDepthLimitsGeneratedExample() throws Exception {
    var options = new OpenApiToolLoader.Options();
    options.maxExampleDepth = 0;
    var tool = OpenApiToolLoader.parse(SPEC, options).get(0);
    assertNull(tool.responseExample);
    assertNull(((Map<?, ?>) tool.bodyExample).get("name"));
  }
}
