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

  record Source(String type, byte[] body) {}

  public static final class Unavailable extends RuntimeException {}

  public static final class Disabled extends RuntimeException {}

  private final JdbcTemplate jdbc;
  private final Set<URI> allowed;
  private final Function<URI, Source> fetch;

  @Autowired
  public KnowledgeUrlImport(
      JdbcTemplate jdbc, @Value("${agentos.knowledge.import.allowed-urls:}") String configured) {
    this(jdbc, configured, transport());
  }

  KnowledgeUrlImport(JdbcTemplate jdbc, String configured, Function<URI, Source> fetch) {
    this.jdbc = jdbc;
    this.fetch = fetch;
    this.allowed =
        Arrays.stream(configured.split(",", -1))
            .map(String::strip)
            .filter(value -> !value.isEmpty())
            .map(KnowledgeUrlImport::sourceUri)
            .collect(Collectors.toUnmodifiableSet());
  }

  public KnowledgeDocuments.Input preview(UUID org, HumanIdentity actor, String requestedUrl) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    if (allowed.isEmpty()) throw new Disabled();
    URI uri = sourceUri(requestedUrl);
    if (!allowed.contains(uri))
      throw new IllegalArgumentException("URL is not configured for import");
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

  private static Function<URI, Source> transport() {
    HttpClient http =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(DEADLINE)
            .build();
    return uri -> {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(DEADLINE)
              .header("Accept", "text/plain, text/markdown, text/x-markdown")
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
                    || !TYPES.contains(type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))
                    || info.headers().firstValueAsLong("Content-Length").orElse(0) > MAX_BYTES)
                  throw new Unavailable();
                return new BoundedBody();
              });
      try {
        var response = pending.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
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
      if (received <= MAX_BYTES) {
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
