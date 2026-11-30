package com.agentos.knowledge.application;

import com.agentos.auth.HumanIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeGithubTree {
  public record File(String path, String url) {}

  public record Result(List<File> files, boolean limited) {}

  private static final int DISPLAY_LIMIT = 200;
  private static final Set<String> REGULAR_FILE_MODES = Set.of("100644", "100755");
  private static final ObjectMapper JSON = new ObjectMapper();
  private final KnowledgeUrlImport imports;
  private final Function<URI, KnowledgeUrlImport.Source> fetch;

  @Autowired
  public KnowledgeGithubTree(KnowledgeUrlImport imports) {
    this(
        imports,
        KnowledgeUrlImport.transport(
            Duration.ofSeconds(5),
            Set.of("application/json", "application/vnd.github+json"),
            1048576));
  }

  KnowledgeGithubTree(KnowledgeUrlImport imports, Function<URI, KnowledgeUrlImport.Source> fetch) {
    this.imports = imports;
    this.fetch = fetch;
  }

  public Result browse(UUID org, HumanIdentity actor, String repository, String commit) {
    var configured =
        imports.repositoryFiles(org, actor).stream()
            .filter(file -> file.repository().equals(repository) && file.commit().equals(commit))
            .findFirst()
            .orElseThrow(KnowledgeDocuments.Missing::new);
    String api = "https://api.github.com/repos/" + configured.repository() + "/git/";
    JsonNode commitObject = read(api + "commits/" + configured.commit());
    String tree = commitObject.path("tree").path("sha").asText();
    if (!configured.commit().equalsIgnoreCase(commitObject.path("sha").asText())
        || !tree.matches("[0-9a-f]{40}")) throw new KnowledgeUrlImport.Unavailable();
    JsonNode treeObject = read(api + "trees/" + tree + "?recursive=1");
    imports.repositoryFiles(org, actor);
    JsonNode entries = treeObject.path("tree");
    if (!tree.equals(treeObject.path("sha").asText())
        || !treeObject.path("truncated").isBoolean()
        || !entries.isArray()) throw new KnowledgeUrlImport.Unavailable();
    var files = new TreeMap<String, File>();
    for (var entry : entries) {
      String path = entry.path("path").asText();
      JsonNode size = entry.path("size");
      if (!"blob".equals(entry.path("type").asText())
          || !REGULAR_FILE_MODES.contains(entry.path("mode").asText())
          || !size.isIntegralNumber()
          || !size.canConvertToInt()
          || size.intValue() < 1
          || size.intValue() > KnowledgeUrlImport.MAX_BYTES
          || path.length() > 1024
          || !path.matches("(?i)(?:[a-z0-9._~@+-]+/)*[a-z0-9._~@+-]+\\.(txt|md|markdown)"))
        continue;
      URI raw =
          URI.create(
              "https://raw.githubusercontent.com/"
                  + configured.repository()
                  + "/"
                  + configured.commit()
                  + "/"
                  + path);
      if (!raw.normalize().equals(raw)) continue;
      files.putIfAbsent(path, new File(path, imports.isAllowed(raw) ? raw.toASCIIString() : null));
    }
    var visible =
        files.values().stream()
            .sorted(
                Comparator.comparing((File file) -> file.url() == null).thenComparing(File::path))
            .limit(DISPLAY_LIMIT)
            .toList();
    return new Result(
        visible, treeObject.path("truncated").asBoolean() || files.size() > DISPLAY_LIMIT);
  }

  private JsonNode read(String endpoint) {
    var response = fetch.apply(URI.create(endpoint));
    try {
      var result = JSON.readTree(response.body());
      if (result != null && result.isObject()) return result;
    } catch (IOException malformed) {
      throw new KnowledgeUrlImport.Unavailable();
    }
    throw new KnowledgeUrlImport.Unavailable();
  }
}
