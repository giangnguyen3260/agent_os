package com.agentos.knowledge.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeUrlImport {
  static final int MAX_BYTES = 96003;
  private static final Duration DEADLINE = Duration.ofSeconds(8);
  private static final Set<String> TYPES = Set.of("text/plain", "text/markdown", "text/x-markdown");

  public record RepositoryFile(String repository, String commit, String path, String url) {}

  record Source(String type, byte[] body) {}

  public static final class Unavailable extends RuntimeException {}

  public static final class Disabled extends RuntimeException {}

  private final JdbcTemplate jdbc;
  private final Set<URI> allowed;
  private final List<RepositoryFile> repositoryFiles;
  private final Function<URI, Source> fetch;

  @Autowired
  public KnowledgeUrlImport(
      JdbcTemplate jdbc,
      @Value("${agentos.knowledge.import.allowed-urls:}") String configured,
      @Value("${agentos.knowledge.import.repository-files:}") String visible) {
    this(jdbc, configured, visible, transport(DEADLINE, TYPES, MAX_BYTES));
  }

  KnowledgeUrlImport(
      JdbcTemplate jdbc, String configured, String visible, Function<URI, Source> fetch) {
    this.jdbc = jdbc;
    this.fetch = fetch;
    this.allowed = configuredUris(configured);
    var catalog = configuredUris(visible);
    if (catalog.size() > 100 || !allowed.containsAll(catalog))
      throw new IllegalArgumentException(
          "Repository catalog must be a subset of allowed URLs with at most 100 files");
    this.repositoryFiles =
        catalog.stream()
            .map(KnowledgeUrlImport::repositoryFile)
            .sorted(
                Comparator.comparing(RepositoryFile::repository)
                    .thenComparing(RepositoryFile::path)
                    .thenComparing(RepositoryFile::commit))
            .toList();
  }

  public List<RepositoryFile> repositoryFiles(UUID org, HumanIdentity actor) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    return repositoryFiles;
  }

  private static Set<URI> configuredUris(String value) {
    return Arrays.stream(value.split(",", -1))
        .map(String::strip)
        .filter(url -> !url.isEmpty())
        .map(KnowledgeUrlImport::sourceUri)
        .collect(Collectors.toUnmodifiableSet());
  }

  private static RepositoryFile repositoryFile(URI uri) {
    String[] parts = uri.getPath().substring(1).split("/", 4);
    if (!"raw.githubusercontent.com".equalsIgnoreCase(uri.getHost())
        || parts.length != 4
        || !parts[0].matches("[A-Za-z0-9][A-Za-z0-9-]{0,38}")
        || !parts[1].matches("[A-Za-z0-9_.-]{1,100}")
        || !parts[2].matches("[0-9a-fA-F]{40}")
        || !parts[3].matches("(?i).+\\.(txt|md|markdown)"))
      throw new IllegalArgumentException(
          "Repository catalog needs a commit-pinned raw GitHub text URL");
    return new RepositoryFile(parts[0] + "/" + parts[1], parts[2], parts[3], uri.toASCIIString());
  }

  public KnowledgeDocuments.Input preview(UUID org, HumanIdentity actor, String requestedUrl) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    URI uri = approvedUri(requestedUrl);
    Source source = fetch.apply(uri);
    // A remote fetch can take several seconds: confirm current access before returning its body.
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    String type = source.type().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!TYPES.contains(type) || source.body().length > MAX_BYTES) throw new Unavailable();
    String content;
    try {
      content =
          StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(source.body())).toString();
    } catch (CharacterCodingException invalid) {
      throw new Unavailable();
    }
    if (content.startsWith("\uFEFF")) content = content.substring(1);
    if (content.isBlank() || content.length() > 32000 || content.indexOf(0) >= 0)
      throw new Unavailable();
    String name = uri.getPath().substring(uri.getPath().lastIndexOf('/') + 1);
    boolean markdown = !type.equals("text/plain") || name.matches("(?i).+\\.(md|markdown)");
    String title = name.replaceFirst("(?i)\\.(txt|md|markdown)$", "");
    if (title.isBlank()) title = name;
    return new KnowledgeDocuments.Input(
        title.substring(0, Math.min(title.length(), 200)),
        markdown ? KnowledgeDocuments.Format.MARKDOWN : KnowledgeDocuments.Format.TEXT,
        content);
  }

  URI approvedUri(String requestedUrl) {
    if (allowed.isEmpty()) throw new Disabled();
    URI uri = sourceUri(requestedUrl);
    if (!allowed.contains(uri))
      throw new IllegalArgumentException("URL is not configured for import");
    return uri;
  }

  private static URI sourceUri(String value) {
    if (value == null || value.length() > 2048)
      throw new IllegalArgumentException("Invalid document URL");
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("Invalid document URL");
    }
    if (!"https".equals(uri.getScheme())
        || uri.getHost() == null
        || !uri.getHost().matches("[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*\\.[a-zA-Z][a-zA-Z0-9-]*")
        || uri.getRawUserInfo() != null
        || uri.getPort() != -1
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || !uri.getRawPath().matches("(?:/[A-Za-z0-9._~@+-]+)+")
        || !uri.normalize().equals(uri)) throw new IllegalArgumentException("Invalid document URL");
    return uri;
  }

  boolean isAllowed(URI uri) {
    return allowed.contains(uri);
  }

  static Function<URI, Source> transport(Duration deadline, Set<String> types, int maxBytes) {
    HttpClient http =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(deadline)
            .build();
    return uri -> {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(deadline)
              .header("Accept", String.join(", ", types))
              .header("Accept-Encoding", "identity")
              .GET()
              .build();
      var pending =
          http.sendAsync(
              request,
              info -> {
                String type = info.headers().firstValue("Content-Type").orElse("");
                String encoding = info.headers().firstValue("Content-Encoding").orElse("identity");
                if (info.statusCode() != 200
                    || !encoding.equalsIgnoreCase("identity")
                    || !types.contains(type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))
                    || info.headers().firstValueAsLong("Content-Length").orElse(0) > maxBytes)
                  throw new Unavailable();
                return new BoundedBody(maxBytes);
              });
      try {
        var response = pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        return new Source(
            response.headers().firstValue("Content-Type").orElse(""), response.body());
      } catch (InterruptedException interrupted) {
        pending.cancel(true);
        Thread.currentThread().interrupt();
        throw new Unavailable();
      } catch (ExecutionException | TimeoutException failed) {
        pending.cancel(true);
        throw new Unavailable();
      }
    };
  }

  static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final HttpResponse.BodySubscriber<byte[]> delegate =
        HttpResponse.BodySubscribers.ofByteArray();
    private Flow.Subscription subscription;
    private long received;
    private final int maxBytes;

    BoundedBody(int maxBytes) {
      this.maxBytes = maxBytes;
    }

    @Override
    public java.util.concurrent.CompletionStage<byte[]> getBody() {
      return delegate.getBody();
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      this.subscription = subscription;
      delegate.onSubscribe(subscription);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      for (var buffer : buffers) received += buffer.remaining();
      if (received <= maxBytes) {
        delegate.onNext(buffers);
      } else {
        subscription.cancel();
        delegate.onError(new Unavailable());
      }
    }

    @Override
    public void onError(Throwable error) {
      delegate.onError(error);
    }

    @Override
    public void onComplete() {
      delegate.onComplete();
    }
  }
}
